package com.lite.tube;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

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
                closeQuietly(c);
                return;
            }
            int eol = head.indexOf("\r\n");
            String requestLine = eol < 0 ? head : head.substring(0, eol);
            String[] parts = requestLine.split(" ");
            if (parts.length < 3) {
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
