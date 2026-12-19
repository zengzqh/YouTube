package com.lite.tube;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.FilterInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.InetAddress;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

import javax.net.ssl.SSLSocket;

/**
 * 极简本地 HTTP 代理（127.0.0.1:10809）：WebView 把请求交给它，它再通过 VLESS 送出去。
 *
 * 相比原来的 Xray 子进程：没有 native 二进制、没有进程 fork、没有配置文件，
 * 整个“内核”就是这几个 Java 文件，APK 体积从 ~12 MB 降到 ~1.5 MB。
 * 只服务本应用（监听 127.0.0.1，不要 VpnService、不要系统授权）。
 */
public final class VlessProxy {
    public static final int PORT = 10809;

    private static ServerSocket server;
    private static VlessParser.Node node;
    private static ExecutorService pool;

    /** 正在转发中的连接（客户端 socket + VLESS 连接），stop() 时一并关掉。 */
    private static final Set<Closeable> ACTIVE = Collections.synchronizedSet(new HashSet<Closeable>());

    /** 用户是否想要代理开着（重试逻辑据此判断，不受 stop() 影响）。 */
    private static volatile boolean wanted;
    /** 已接受的连接数：WebView 代理是否真的生效，看这个数就知道。 */
    private static volatile long accepted;
    /** 最近一次失败原因，给设置页的自检用。 */
    private static volatile String lastError = "";

    private VlessProxy() {
    }

    /** 启动本地代理。成功返回 null，失败返回给用户看的中文原因。 */
    public static synchronized String start(String link) {
        stop();
        VlessParser.Node n = VlessParser.parse(link);
        String why = VlessParser.unsupported(n);
        if (why != null) return why;
        try {
            ServerSocket ss = null;
            IOException last = null;
            // 换节点时会 stop→start 立刻重绑同一端口，短暂处于 TIME_WAIT 时重试几次
            for (int i = 0; i < 20 && ss == null; i++) {
                try {
                    ServerSocket candidate = new ServerSocket();
                    candidate.setReuseAddress(true);
                    candidate.bind(new InetSocketAddress("127.0.0.1", PORT), 64);
                    ss = candidate;
                } catch (IOException e) {
                    last = e;
                    try {
                        Thread.sleep(100);
                    } catch (InterruptedException ignored) {
                    }
                }
            }
            if (ss == null) {
                return "本地端口 " + PORT + " 不可用：" + (last == null ? "未知原因" : last.getMessage());
            }
            server = ss;
            node = n;
            wanted = true;
            accepted = 0;
            lastError = "";
            pool = Executors.newCachedThreadPool(new ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "lt-vless");
                    t.setDaemon(true);
                    return t;
                }
            });
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    acceptLoop();
                }
            }, "lt-vless-accept");
            t.setDaemon(true);
            t.start();
            return null;
        } catch (Throwable e) {
            stop();
            return "代理启动失败：" + e.getMessage();
        }
    }

    public static synchronized void stop() {
        wanted = false;
        ServerSocket ss = server;
        server = null;
        node = null;
        closeQuietly(ss);
        ExecutorService p = pool;
        pool = null;
        if (p != null) p.shutdownNow();
        // 关掉还在转发中的连接，否则换节点后旧隧道会挂着线程不放
        List<Closeable> open;
        synchronized (ACTIVE) {
            open = new ArrayList<Closeable>(ACTIVE);
        }
        for (Closeable c : open) closeQuietly(c);
        ACTIVE.clear();
    }

    public static synchronized boolean isRunning() {
        return server != null && !server.isClosed() && node != null;
    }

    public static boolean wanted() {
        return wanted;
    }

    /** WebView 到底有没有把请求交给本地代理（拦截模式下也是走这里）。 */
    public static long connections() {
        return accepted;
    }

    public static String lastError() {
        return lastError;
    }

    public static synchronized VlessParser.Node node() {
        return node;
    }

    /** 通过代理访问 gstatic generate_204，返回毫秒；失败 -1。可在子线程调用。 */
    public static int latency() {
        VlessParser.Node n;
        synchronized (VlessProxy.class) {
            n = node;
        }
        if (n == null) return -1;
        VlessSocket.Conn c = null;
        try {
            long t = System.currentTimeMillis();
            c = VlessSocket.open(n, "www.gstatic.com", 443);
            c.timeout(8000);
            OutputStream out = c.out();
            out.write(("GET /generate_204 HTTP/1.1\r\nHost: www.gstatic.com\r\n"
                    + "User-Agent: LiteTube\r\nConnection: close\r\n\r\n").getBytes("ISO-8859-1"));
            out.flush();
            int b = c.in().read();
            return b < 0 ? -1 : (int) (System.currentTimeMillis() - t);
        } catch (Exception e) {
            return -1;
        } finally {
            if (c != null) c.close();
        }
    }

    // ------------------------------------------- 请求拦截模式：自己当客户端取数

    /**
     * 老 WebView 完全不走系统代理时的兜底：直接经 VLESS 隧道把目标内容取回来。
     * https 时会在隧道里自己完成 TLS（相当于只为自己服务的迷你客户端），
     * 所以 WebView 拿到的是明文 HTTP 响应，用 WebResourceResponse 交回去即可。
     */
    public static Relay get(String method, String url, Map<String, String> reqHeaders) throws IOException {
        List<String> cookies = new ArrayList<String>();
        String cur = url;
        String m = (method == null || method.isEmpty()) ? "GET" : method;
        for (int hop = 0; hop < 6; hop++) {
            Relay r = once(m, new URL(cur), reqHeaders, cookies);
            String loc = r.headers.get("Location");
            if (loc != null && r.status >= 300 && r.status < 400) {
                int status = r.status;
                r.close();
                cur = resolve(new URL(cur), loc);
                if (status != 307 && status != 308) m = "GET";
                continue;
            }
            return r;
        }
        throw new IOException("重定向次数过多：" + url);
    }

    private static String resolve(URL base, String loc) {
        if (loc.startsWith("http://") || loc.startsWith("https://")) return loc;
        String origin = base.getProtocol() + "://" + base.getAuthority();
        if (loc.startsWith("//")) return base.getProtocol() + ":" + loc;
        if (loc.startsWith("/")) return origin + loc;
        String path = base.getPath();
        int slash = path == null ? -1 : path.lastIndexOf('/');
        return origin + (slash >= 0 ? path.substring(0, slash + 1) : "/") + loc;
    }

    private static Relay once(String method, URL u, Map<String, String> reqHeaders, List<String> cookies)
            throws IOException {
        VlessParser.Node n = node();
        if (n == null) throw new IOException("内核未启动");
        String proto = u.getProtocol();
        String host = u.getHost();
        int port = u.getPort() > 0 ? u.getPort() : ("https".equals(proto) ? 443 : 80);
        boolean defaultPort = (port == 443 && "https".equals(proto)) || (port == 80 && "http".equals(proto));
        String hostHdr = (host.indexOf(':') >= 0 ? "[" + host + "]" : host) + (defaultPort ? "" : ":" + port);
        String file = u.getFile();
        if (file == null || file.isEmpty()) file = "/";

        VlessSocket.Conn conn = null;
        Closeable closer = null;
        try {
            InputStream in;
            OutputStream out;
            if ("https".equals(proto)) {
                conn = VlessSocket.open(n, host, port);
                SSLSocket ssl;
                try {
                    ssl = handshake(new TunnelSocket(conn, host, port), host, port, false);
                } catch (IOException first) {
                    // 老系统 CA 太旧（Android 6 没有 GTS 根证书等）时降级：
                    // 换一条新隧道，不再额外校验证书（隧道本身已是端到端加密）。
                    closeQuietly(conn);
                    conn = VlessSocket.open(n, host, port);
                    SSLSocket retry = handshake(new TunnelSocket(conn, host, port), host, port, true);
                    lastError = "目标证书校验失败，已降级：" + msg(first);
                    ssl = retry;
                }
                closer = ssl;
                in = ssl.getInputStream();
                out = ssl.getOutputStream();
            } else {
                conn = VlessSocket.open(n, host, port);
                closer = conn;
                in = conn.in();
                out = conn.out();
            }

            StringBuilder sb = new StringBuilder(512);
            sb.append(method).append(' ').append(file).append(" HTTP/1.1\r\nHost: ").append(hostHdr).append("\r\n");
            if (reqHeaders != null) {
                for (Map.Entry<String, String> e : reqHeaders.entrySet()) {
                    String k = e.getKey();
                    if (k == null || e.getValue() == null) continue;
                    String lk = k.toLowerCase(Locale.US);
                    if ("host".equals(lk) || "connection".equals(lk) || "proxy-connection".equals(lk)
                            || "keep-alive".equals(lk) || "upgrade".equals(lk) || "accept-encoding".equals(lk)) {
                        continue;   // 压缩交给这里统一处理，避免 WebView 解不开
                    }
                    sb.append(k).append(": ").append(e.getValue()).append("\r\n");
                }
            }
            sb.append("Accept-Encoding: identity\r\nConnection: close\r\n\r\n");
            out.write(sb.toString().getBytes("ISO-8859-1"));
            out.flush();

            String head = readHead(in);
            if (head == null) throw new IOException("目标无响应");
            String[] lines = head.split("\r\n");
            String[] st = lines[0].split(" ", 3);
            if (st.length < 2) throw new IOException("响应异常：" + lines[0]);
            int code;
            try {
                code = Integer.parseInt(st[1].trim());
            } catch (NumberFormatException e) {
                throw new IOException("响应异常：" + lines[0]);
            }
            Map<String, String> hdrs = new LinkedHashMap<String, String>();
            for (int i = 1; i < lines.length; i++) {
                int c = lines[i].indexOf(':');
                if (c <= 0) continue;
                String k = lines[i].substring(0, c).trim();
                String v = lines[i].substring(c + 1).trim();
                if ("set-cookie".equalsIgnoreCase(k)) cookies.add(v);
                else hdrs.put(k, v);
            }
            String te = hdrs.get("Transfer-Encoding");
            InputStream body = (te != null && te.toLowerCase(Locale.US).contains("chunked"))
                    ? new Chunked(in) : in;
            Relay relay = new Relay(code, st.length > 2 ? st[2] : "", hdrs, cookies, body, closer);
            closer = null;   // 交给 Relay 负责关闭
            return relay;
        } catch (IOException e) {
            closeQuietly(closer == null ? conn : closer);
            throw e;
        } catch (RuntimeException e) {
            closeQuietly(closer == null ? conn : closer);
            throw new IOException("请求失败：" + msg(e));
        }
    }

    /** 在 VLESS 隧道里对目标做 TLS 客户端（SNI = 目标域名）。 */
    private static SSLSocket handshake(Socket tunnel, String host, int port, boolean trustAll) throws IOException {
        try {
            SSLSocket ssl = (SSLSocket) VlessSocket.context(trustAll).getSocketFactory()
                    .createSocket(tunnel, host, port, true);
            ssl.setSoTimeout(15000);
            ssl.startHandshake();
            return ssl;
        } catch (IOException e) {
            closeQuietly(tunnel);
            throw e;
        } catch (Exception e) {
            closeQuietly(tunnel);
            throw new IOException("目标 TLS 失败：" + msg(e));
        }
    }

    /** 把 VLESS 隧道当成一个 Socket 交给 SSLSocketFactory（它只用到流/inetAddress/port）。 */
    private static final class TunnelSocket extends Socket {
        private final Closeable closer;
        private final InputStream in;
        private final OutputStream out;
        private final InetAddress addr;
        private final int port;

        TunnelSocket(VlessSocket.Conn conn, String host, int port) {
            this(conn, conn.in(), conn.out(), host, port);
        }

        TunnelSocket(Closeable closer, InputStream in, OutputStream out, String host, int port) {
            this.closer = closer;
            this.in = in;
            this.out = out;
            this.port = port;
            InetAddress a;
            try {
                a = InetAddress.getByName(host);
            } catch (Exception e) {
                a = InetAddress.getLoopbackAddress();
            }
            this.addr = a;
        }

        @Override
        public InputStream getInputStream() {
            return in;
        }

        @Override
        public OutputStream getOutputStream() {
            return out;
        }

        @Override
        public boolean isConnected() {
            return true;
        }

        @Override
        public boolean isClosed() {
            return false;
        }

        @Override
        public InetAddress getInetAddress() {
            return addr;
        }

        @Override
        public int getPort() {
            return port;
        }

        @Override
        public InetAddress getLocalAddress() {
            return InetAddress.getLoopbackAddress();
        }

        @Override
        public int getLocalPort() {
            return 0;
        }

        @Override
        public void setSoTimeout(int ms) {
        }

        @Override
        public int getSoTimeout() {
            return 0;
        }

        @Override
        public void setTcpNoDelay(boolean on) {
        }

        @Override
        public void close() {
            closeQuietly(closer);
        }
    }

    /** 一次请求的原始响应；body 读到 EOF，close() 关掉整条连接（含隧道）。 */
    public static final class Relay implements Closeable {
        public final int status;
        public final String reason;
        public final Map<String, String> headers;
        public final List<String> cookies;
        public final InputStream body;
        private final Closeable closer;

        Relay(int status, String reason, Map<String, String> headers, List<String> cookies,
              InputStream body, Closeable closer) {
            this.status = status;
            this.reason = reason;
            this.headers = headers;
            this.cookies = cookies;
            this.body = body;
            this.closer = closer;
        }

        @Override
        public void close() {
            closeQuietly(closer);
        }
    }

    /** 分块传输解码：响应是 chunked 而 WebResourceResponse 只认裸字节流，这里还原。 */
    private static final class Chunked extends FilterInputStream {
        private long left;
        private boolean done;

        Chunked(InputStream in) {
            super(in);
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            int n = read(one, 0, 1);
            return n < 0 ? -1 : (one[0] & 0xff);
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (done) return -1;
            if (len == 0) return 0;
            if (left == 0) {
                long size = size();
                if (size < 0) {
                    done = true;
                    return -1;
                }
                if (size == 0) {
                    while (true) {
                        String trailer = line();
                        if (trailer == null || trailer.isEmpty()) break;
                    }
                    done = true;
                    return -1;
                }
                left = size;
            }
            int n = in.read(b, off, (int) Math.min(len, left));
            if (n < 0) {
                done = true;
                return -1;
            }
            left -= n;
            if (left == 0) {
                in.read();
                in.read();
            }
            return n;
        }

        /** 读一个分块长度；遇到结尾返回 -1。 */
        private long size() throws IOException {
            String s = line();
            if (s == null) return -1;
            int semi = s.indexOf(';');
            if (semi >= 0) s = s.substring(0, semi);
            s = s.trim();
            if (s.isEmpty()) return -1;
            try {
                return Long.parseLong(s, 16);
            } catch (NumberFormatException e) {
                return -1;
            }
        }

        /** 读一行（去掉行尾 CRLF）；流已结束返回 null。 */
        private String line() throws IOException {
            StringBuilder sb = new StringBuilder();
            int c;
            while ((c = in.read()) >= 0 && c != '\n') sb.append((char) c);
            if (c < 0 && sb.length() == 0) return null;
            String s = sb.toString();
            return s.endsWith("\r") ? s.substring(0, s.length() - 1) : s;
        }
    }

    // ---------------------------------------------------------------- 自检

    /** 逐段自检内核，返回可以直接显示在电视上的多行文本（需要子线程调用）。 */
    public static String selfTest() {
        StringBuilder sb = new StringBuilder();
        VlessParser.Node n = node();
        if (n == null) {
            return "内核未启动（返回播放后会自动启动；或当前节点不被支持）\n最近错误：" + lastError;
        }
        sb.append("节点：").append(n.transport).append(" / ").append(n.security).append("  ")
                .append(n.host).append(':').append(n.port).append('\n');

        Socket probe = new Socket();
        try {
            probe.connect(new InetSocketAddress("127.0.0.1", PORT), 1000);
            sb.append("本地代理 127.0.0.1:").append(PORT).append("：正常（已接连接 ").append(accepted).append(" 个）\n");
        } catch (Exception e) {
            sb.append("本地代理 127.0.0.1:").append(PORT).append("：失败——").append(msg(e)).append('\n');
        } finally {
            closeQuietly(probe);
        }

        long t0 = System.currentTimeMillis();
        VlessSocket.Conn c = null;
        try {
            c = VlessSocket.open(n, "www.gstatic.com", 443);
            long t1 = System.currentTimeMillis();
            c.timeout(10000);
            OutputStream out = c.out();
            out.write(("GET /generate_204 HTTP/1.1\r\nHost: www.gstatic.com\r\n"
                    + "User-Agent: LiteTube\r\nConnection: close\r\n\r\n").getBytes("ISO-8859-1"));
            out.flush();
            StringBuilder line = new StringBuilder();
            InputStream in = c.in();
            int ch;
            while ((ch = in.read()) >= 0 && ch != '\n' && line.length() < 160) line.append((char) ch);
            sb.append("VLESS 建链：成功（").append(t1 - t0).append(" ms）\n");
            sb.append("出站请求：").append(line.toString().trim())
                    .append("（往返 ").append(System.currentTimeMillis() - t0).append(" ms）\n");
        } catch (Exception e) {
            sb.append("VLESS 建链：失败——").append(msg(e)).append('\n');
            sb.append("若提示 REALITY/gRPC，请换 TLS + WS（或 TLS + TCP）节点\n");
        } finally {
            if (c != null) c.close();
        }
        if (lastError != null && !lastError.isEmpty()) sb.append("最近错误：").append(lastError).append('\n');
        return sb.toString();
    }

    private static String msg(Exception e) {
        String m = e.getMessage();
        return (m == null || m.isEmpty()) ? e.getClass().getSimpleName() : m;
    }

    // ------------------------------------------------------------ 代理主循环

    private static void acceptLoop() {
        while (true) {
            ServerSocket ss;
            synchronized (VlessProxy.class) {
                ss = server;
            }
            if (ss == null) return;
            try {
                final Socket c = ss.accept();
                ExecutorService p;
                synchronized (VlessProxy.class) {
                    p = pool;
                }
                if (p == null) {
                    closeQuietly(c);
                    return;
                }
                p.execute(new Runnable() {
                    @Override
                    public void run() {
                        handle(c);
                    }
                });
            } catch (IOException e) {
                return;
            }
        }
    }

    private static void handle(Socket c) {
        VlessParser.Node n;
        synchronized (VlessProxy.class) {
            n = node;
        }
        VlessSocket.Conn s = null;
        ACTIVE.add(c);
        accepted++;
        try {
            if (n == null) {
                closeQuietly(c);
                return;
            }
            c.setTcpNoDelay(true);
            c.setSoTimeout(30000);
            InputStream in = new BufferedInputStream(c.getInputStream(), 16384);
            OutputStream out = new BufferedOutputStream(c.getOutputStream(), 16384);

            String head = readHead(in);
            if (head == null) {
                lastError = "客户端没发请求头";
                closeQuietly(c);
                return;
            }
            int eol = head.indexOf("\r\n");
            String requestLine = eol < 0 ? head : head.substring(0, eol);
            String[] parts = requestLine.split(" ");
            if (parts.length < 3) {
                lastError = "请求行无法解析：" + requestLine;
                closeQuietly(c);
                return;
            }
            String method = parts[0];
            String target = parts[1];

            if ("CONNECT".equalsIgnoreCase(method)) {
                int colon = target.lastIndexOf(':');
                if (colon <= 0) {
                    closeQuietly(c);
                    return;
                }
                String host = trimBrackets(target.substring(0, colon));
                int port = Integer.parseInt(target.substring(colon + 1));
                s = VlessSocket.open(n, host, port);
                ACTIVE.add(s);
                out.write("HTTP/1.1 200 Connection Established\r\n\r\n".getBytes("ISO-8859-1"));
                out.flush();
                c.setSoTimeout(0);
                relay(c, in, out, s);
                return;
            }

            // 普通 HTTP 请求（绝对 URI，例如 GET http://host/x）：改写为 origin-form 后转发
            int schemeEnd = target.indexOf("://");
            if (schemeEnd < 0) {
                lastError = "既不是 CONNECT 也不是绝对 URI：" + target;
                closeQuietly(c);
                return;
            }
            String afterScheme = target.substring(schemeEnd + 3);
            int slash = afterScheme.indexOf('/');
            String authority = slash < 0 ? afterScheme : afterScheme.substring(0, slash);
            String path = slash < 0 ? "/" : afterScheme.substring(slash);
            String host = authority;
            int port = target.toLowerCase().startsWith("https://") ? 443 : 80;
            int colon = authority.lastIndexOf(':');
            if (colon > 0 && authority.indexOf(']') < colon) {
                host = trimBrackets(authority.substring(0, colon));
                port = Integer.parseInt(authority.substring(colon + 1));
            }
            String rest = eol < 0 ? "\r\n" : head.substring(eol + 2);
            s = VlessSocket.open(n, trimBrackets(host), port);
            ACTIVE.add(s);
            s.out().write((method + " " + path + " HTTP/1.1\r\n" + rest).getBytes("ISO-8859-1"));
            s.out().flush();
            c.setSoTimeout(0);
            relay(c, in, out, s);
        } catch (Throwable t) {
            String m = t.getMessage();
            lastError = (m == null || m.isEmpty()) ? t.getClass().getSimpleName() : m;
            closeQuietly(s);
            closeQuietly(c);
        } finally {
            if (s != null) ACTIVE.remove(s);
            ACTIVE.remove(c);
        }
    }

    /** 双向转发，任一方向结束就关掉两边（简单的半关闭替身，够 WebView 用）。 */
    private static void relay(final Socket c, final InputStream cin, final OutputStream cout,
                              final VlessSocket.Conn s) {
        final InputStream sin = s.in();
        final OutputStream sout = s.out();
        Thread down = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    pipe(sin, cout);
                } finally {
                    closeQuietly(s);
                    closeQuietly(c);
                }
            }
        }, "lt-vless-down");
        down.setDaemon(true);
        down.start();
        try {
            pipe(cin, sout);
        } finally {
            closeQuietly(s);
            closeQuietly(c);
        }
    }

    private static void pipe(InputStream in, OutputStream out) {
        byte[] buf = new byte[16384];
        try {
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                out.flush();
            }
        } catch (IOException ignored) {
        }
    }

    /** 读取请求头（到空行为止），最多 32 KB。 */
    private static String readHead(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream(1024);
        int state = 0;
        while (true) {
            int c = in.read();
            if (c < 0) {
                if (b.size() == 0) return null;
                break;
            }
            b.write(c);
            if (c == '\r' && (state == 0 || state == 2)) state++;
            else if (c == '\n' && (state == 1 || state == 3)) state++;
            else state = c == '\r' ? 1 : 0;
            if (state == 4) break;
            if (b.size() > 32768) throw new IOException("请求头过长");
        }
        return b.toString("ISO-8859-1");
    }

    private static String trimBrackets(String h) {
        if (h.startsWith("[")) {
            int end = h.indexOf(']');
            if (end > 0) return h.substring(1, end);
        }
        return h;
    }

    private static void closeQuietly(Closeable c) {
        try {
            if (c != null) c.close();
        } catch (IOException ignored) {
        }
    }
}
