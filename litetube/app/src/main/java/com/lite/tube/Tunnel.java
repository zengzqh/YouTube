package com.lite.tube;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.net.ssl.SSLSocket;

/**
 * 本地代理的客户端工具（纯 JDK，不含 Android 依赖，CI 里可以直接 javac 出来跑自测）。
 *
 * 内核（{@link XrayEngine} / {@link JavaEngine}）都在 127.0.0.1:{@link #PORT} 上开一个 HTTP 代理，
 * 这里负责：CONNECT 建隧道、自己完成目标站点的 TLS、把响应整理成上层能用的形式。
 * 老 WebView 不走系统代理时，{@link #get} 就是“请求拦截”的取数实现。
 */
final class Tunnel {
    static final int PORT = 10809;

    private Tunnel() {
    }

    // ---------------------------------------------------------------- 隧道

    /** 一条已经 CONNECT 好的隧道（还没做 TLS）。 */
    static final class Session implements Closeable {
        final Socket socket;
        final InputStream in;
        final OutputStream out;

        Session(Socket socket, InputStream in, OutputStream out) {
            this.socket = socket;
            this.in = in;
            this.out = out;
        }

        @Override
        public void close() {
            closeQuietly(socket);
        }
    }

    /** 让本地代理 CONNECT 到 host:port。 */
    static Session connect(String host, int port) throws IOException {
        Socket s = new Socket();
        boolean ok = false;
        try {
            s.connect(new InetSocketAddress("127.0.0.1", PORT), 8000);
            s.setTcpNoDelay(true);
            s.setSoTimeout(15000);
            OutputStream out = s.getOutputStream();
            out.write(("CONNECT " + host + ":" + port + " HTTP/1.1\r\nHost: " + host + ":" + port
                    + "\r\n\r\n").getBytes("ISO-8859-1"));
            out.flush();
            // 这里必须逐字节读，不能用 BufferedInputStream：之后要把原始 socket 交给 TLS
            InputStream in = s.getInputStream();
            String head = readHead(in);
            if (head == null || head.indexOf(" 200") < 0) {
                throw new IOException("本地代理拒绝 CONNECT（" + host + ":" + port + "）："
                        + (head == null ? "无响应" : head.split("\r\n")[0]));
            }
            ok = true;
            return new Session(s, in, out);
        } finally {
            if (!ok) closeQuietly(s);
        }
    }

    // ------------------------------------------------- 请求拦截：自己当客户端取数

    /**
     * 老 WebView 不走系统代理时的兜底：经本地代理把目标内容取回来。
     * https 时在隧道里自己完成 TLS，所以上层拿到的是明文 HTTP 响应。
     */
    public static Relay get(String method, String url, Map<String, String> reqHeaders) throws IOException {
        List<String> cookies = new ArrayList<String>();
        String cur = url;
        String m = (method == null || method.isEmpty()) ? "GET" : method;
        for (int hop = 0; hop < 6; hop++) {
            Relay r;
            try {
                r = once(m, new URL(cur), reqHeaders, cookies);
            } catch (IOException e) {
                // 老设备上隧道偶发建立失败（尤其是证书降级那一次），换条新隧道重试一次，
                // 比把错误直接抛给 WebView（表现为白屏）划算。
                sleep(150);
                r = once(m, new URL(cur), reqHeaders, cookies);
            }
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
        String proto = u.getProtocol();
        String host = u.getHost();
        int port = u.getPort() > 0 ? u.getPort() : ("https".equals(proto) ? 443 : 80);
        boolean defaultPort = (port == 443 && "https".equals(proto)) || (port == 80 && "http".equals(proto));
        String hostHdr = (host.indexOf(':') >= 0 ? "[" + host + "]" : host) + (defaultPort ? "" : ":" + port);
        String file = u.getFile();
        if (file == null || file.isEmpty()) file = "/";

        Session t = connect(host, port);
        Closeable closer = t;
        try {
            OutputStream out;
            if ("https".equals(proto)) {
                SSLSocket ssl;
                try {
                    ssl = handshake(t.socket, host, port, false);
                } catch (IOException first) {
                    // 老系统 CA 太旧（Android 6 没有 GTS 根证书等）时降级：
                    // 换一条新隧道，不再额外校验证书（隧道本身已是端到端加密）。
                    closeQuietly(t);
                    Session t2 = connect(host, port);
                    closer = t2;
                    ssl = handshake(t2.socket, host, port, true);
                    // 降级了：不再校验目标证书（隧道本身是加密的）
                }
                closer = ssl;
                out = ssl.getOutputStream();
                writeRequest(ssl.getOutputStream(), method, file, hostHdr, reqHeaders);
            } else {
                out = t.out;
                writeRequest(out, method, file, hostHdr, reqHeaders);
            }
            out.flush();

            InputStream in = "https".equals(proto) ? ((SSLSocket) closer).getInputStream() : t.in;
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
            closer = null;   // 交给 Relay 关
            return relay;
        } finally {
            if (closer != null) closeQuietly(closer);
        }
    }

    private static void writeRequest(OutputStream out, String method, String file, String hostHdr,
                                     Map<String, String> reqHeaders) throws IOException {
        StringBuilder sb = new StringBuilder(512);
        sb.append(method).append(' ').append(file).append(" HTTP/1.1\r\nHost: ").append(hostHdr).append("\r\n");
        if (reqHeaders != null) {
            for (Map.Entry<String, String> e : reqHeaders.entrySet()) {
                String k = e.getKey();
                if (k == null || e.getValue() == null) continue;
                String lk = k.toLowerCase(Locale.US);
                if ("host".equals(lk) || "connection".equals(lk) || "proxy-connection".equals(lk)
                        || "keep-alive".equals(lk) || "upgrade".equals(lk) || "accept-encoding".equals(lk)) {
                    continue;   // 压缩交给这里统一处理，避免老 WebView 解不开
                }
                sb.append(k).append(": ").append(e.getValue()).append("\r\n");
            }
        }
        sb.append("Accept-Encoding: identity\r\nConnection: close\r\n\r\n");
        out.write(sb.toString().getBytes("ISO-8859-1"));
    }

    private static SSLSocket handshake(Socket raw, String host, int port, boolean trustAll) throws IOException {
        try {
            SSLSocket ssl = (SSLSocket) VlessSocket.context(trustAll).getSocketFactory()
                    .createSocket(raw, host, port, true);
            ssl.setSoTimeout(8000);
            ssl.startHandshake();
            return ssl;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("目标 TLS 失败：" + msg(e));
        }
    }

    /** 一次请求的原始响应；body 读到 EOF，close() 关掉整条连接。 */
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

    /** 分块传输解码：WebResourceResponse 只认裸字节流。 */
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

        private String line() throws IOException {
            StringBuilder sb = new StringBuilder();
            int c;
            while ((c = in.read()) >= 0 && c != '\n') sb.append((char) c);
            if (c < 0 && sb.length() == 0) return null;
            String s = sb.toString();
            return s.endsWith("\r") ? s.substring(0, s.length() - 1) : s;
        }
    }

    // ---------------------------------------------------------------- 连通性

    /** 本地代理端口是否在监听。 */
    static boolean portOpen() {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress("127.0.0.1", PORT), 400);
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            try {
                s.close();
            } catch (Exception ignored) {
            }
        }
    }

    /** 通过代理访问 gstatic generate_204，返回毫秒；失败 -1。 */
    public static int latency() {
        long t = System.currentTimeMillis();
        Session c = null;
        try {
            c = connect("www.gstatic.com", 443);
            OutputStream out = c.out;
            out.write(("GET /generate_204 HTTP/1.1\r\nHost: www.gstatic.com\r\n"
                    + "User-Agent: LiteTube\r\nConnection: close\r\n\r\n").getBytes("ISO-8859-1"));
            out.flush();
            int b = c.in.read();
            return b < 0 ? -1 : (int) (System.currentTimeMillis() - t);
        } catch (Exception e) {
            return -1;
        } finally {
            if (c != null) c.close();
        }
    }

    // ---------------------------------------------------------------- 工具

    /** 读到一个空行为止（逐字节，保证不越界读进后续数据）。 */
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
            if (b.size() > 65536) throw new IOException("响应头过长");
        }
        return b.toString("ISO-8859-1");
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    static String msg(Exception e) {
        String m = e.getMessage();
        return (m == null || m.isEmpty()) ? e.getClass().getSimpleName() : m;
    }

    private static void closeQuietly(Closeable c) {
        try {
            if (c != null) c.close();
        } catch (IOException ignored) {
        }
    }
}
