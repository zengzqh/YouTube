package com.lite.tube;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * 本地 HTTP 代理（纯 Java，监听127.0.0.1:10809）。
 * WebView 通过系统代理把流量打进来；这里解析 CONNECT / 绝对 URI 请求，
 * 经 {@link Upstream} 走用户配置的节点转发。替代原 Xray 内核 + libxray.so。
 */
final class LocalHttpProxy {
    static final int DEFAULT_PORT = 10809;

    private final ProxyNode node;
    private final int wantPort;
    private final Set<Socket> live = Collections.newSetFromMap(new ConcurrentHashMap<Socket, Boolean>());
    private final ExecutorService pool;
    private volatile ServerSocket ss;
    private volatile Thread acceptThread;

    LocalHttpProxy(ProxyNode node) {
        this(node, DEFAULT_PORT);
    }

    LocalHttpProxy(ProxyNode node, int port) {
        this.node = node;
        this.wantPort = port;
        this.pool = Executors.newCachedThreadPool(new ThreadFactory() {
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "lite-proxy-worker");
                t.setDaemon(true);
                return t;
            }
        });
    }

    void start() throws IOException {
        ServerSocket s = new ServerSocket();
        s.setReuseAddress(true);
        s.bind(new InetSocketAddress("127.0.0.1", wantPort));
        ss = s;
        Thread t = new Thread(new Runnable() {
            public void run() {
                while (ss != null && !ss.isClosed()) {
                    Socket c;
                    try {
                        c = ss.accept();
                    } catch (IOException e) {
                        break;
                    }
                    live.add(c);
                    pool.execute(new Runnable() {
                        public void run() {
                            serve(c);
                        }
                    });
                }
            }
        }, "lite-proxy-accept");
        t.setDaemon(true);
        t.start();
        acceptThread = t;
    }

    int port() {
        ServerSocket s = ss;
        return s == null ? wantPort : s.getLocalPort();
    }

    boolean alive() {
        ServerSocket s = ss;
        return s != null && !s.isClosed();
    }

    void stop() {
        ServerSocket s = ss;
        ss = null;
        if (s != null) try {
            s.close();
        } catch (IOException ignored) {
        }
        for (Socket sk : live) {
            try {
                sk.close();
            } catch (IOException ignored) {
            }
        }
        live.clear();
        pool.shutdownNow();
    }

    // ==================== 单连接处理 ====================

    private void serve(Socket c) {
        Upstream u = null;
        try {
            c.setSoTimeout(10000); // 读请求头阶段
            Upstream.BufferedInput ci = new Upstream.BufferedInput(c.getInputStream());
            OutputStream co = c.getOutputStream();

            String line = Upstream.readLine(ci);
            if (line == null || line.isEmpty()) return;
            String[] p = line.split(" ", 3);
            if (p.length < 3) {
                sendErr(co, 400, "Bad Request");
                return;
            }
            String method = p[0], target = p[1], version = p[2];
            List<String> headers = new ArrayList<String>();
            String hl;
            while ((hl = Upstream.readLine(ci)) != null && !hl.isEmpty()) {
                if (headers.size() > 200) {
                    sendErr(co, 400, "Bad Request");
                    return;
                }
                headers.add(hl);
            }
            c.setSoTimeout(0);

            if ("CONNECT".equals(method)) {
                String[] hp = splitHostPort(target);
                u = Upstream.connect(node, hp[0], Integer.parseInt(hp[1]), 8000);
                live.add(u.sock);
                co.write("HTTP/1.1 200 Connection Established\r\n\r\n".getBytes("UTF-8"));
                co.flush();
            } else {
                if (!target.startsWith("http://") && !target.startsWith("https://")) {
                    sendErr(co, 400, "Bad Request");
                    return;
                }
                boolean tls = target.startsWith("https://");
                String rest = target.substring(target.indexOf("://") + 3);
                int slash = rest.indexOf('/');
                String hpPart = slash >= 0 ? rest.substring(0, slash) : rest;
                String path = slash >= 0 ? rest.substring(slash) : "/";
                String[] hp = splitHostPort(hpPart);
                String oh = hp[0];
                int op = Integer.parseInt(hp[1]);
                u = Upstream.connect(node, oh, op, 8000);
                live.add(u.sock);
                OutputStream uo = u.out;
                if (tls) {
                    // 客户端用绝对 https URI（少见）：在隧道内再套一层 TLS 到源站
                    javax.net.ssl.SSLSocket os = Upstream.tlsClient(u.sock, oh, false);
                    os.startHandshake();
                    uo = os.getOutputStream();
                    u = new Upstream(os, os.getInputStream(), uo);
                    live.add(os);
                }
                StringBuilder fw = new StringBuilder();
                fw.append(method).append(' ').append(path).append(' ').append(version).append("\r\n");
                for (String h : headers) {
                    String lk = h.toLowerCase();
                    if (lk.startsWith("proxy-connection:") || lk.startsWith("connection:")
                            || lk.startsWith("proxy-authorization:")) continue;
                    fw.append(h).append("\r\n");
                }
                fw.append("Connection: close\r\n\r\n");
                uo.write(fw.toString().getBytes("UTF-8"));
                uo.flush();
            }

            final InputStream fci = ci;
            final OutputStream fuo = u.out;
            final InputStream fui = u.in;
            final Socket fc = c;
            final Socket fUs = u.sock;
            pool.execute(new Runnable() {
                public void run() {
                    copy(fci, fuo);
                    closeQuietly(fc);
                    closeQuietly(fUs);
                }
            });
            copy(fui, co);
        } catch (Throwable t) {
            System.err.println("[proxy] 节点=" + node.kind + " " + node.host + ":" + node.port);
            t.printStackTrace(System.err);
            try {
                // 尚未给客户端回过结果时给出502
                OutputStream co = c.getOutputStream();
                sendErr(co, 502, "Bad Gateway");
            } catch (Throwable ignored) {
            }
        } finally {
            closeQuietly(c);
            if (u != null) closeQuietly(u.sock);
            live.remove(c);
            if (u != null) live.remove(u.sock);
        }
    }

    private static void copy(InputStream in, OutputStream out) {
        byte[] buf = new byte[8192];
        try {
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                out.flush();
            }
        } catch (IOException ignored) {
        }
    }

    private static void closeQuietly(Socket s) {
        if (s == null) return;
        try {
            s.close();
        } catch (IOException ignored) {
        }
    }

    /** host:port 或 [v6]:port → {host, port}。 */
    private static String[] splitHostPort(String t) throws IOException {
        if (t.startsWith("[")) {
            int rb = t.indexOf(']');
            if (rb < 0 || rb + 2 >= t.length() || t.charAt(rb + 1) != ':') throw new IOException("目标格式错误");
            return new String[]{t.substring(1, rb), t.substring(rb + 2)};
        }
        int c = t.lastIndexOf(':');
        if (c < 0) throw new IOException("目标缺少端口");
        return new String[]{t.substring(0, c), t.substring(c + 1)};
    }

    private static void sendErr(OutputStream o, int code, String msg) {
        try {
            byte[] body = (code + " " + msg).getBytes("UTF-8");
            String head = "HTTP/1.1 " + code + " " + msg + "\r\nContent-Type: text/plain; charset=utf-8\r\n"
                    + "Content-Length: " + body.length + "\r\nConnection: close\r\n\r\n";
            o.write(head.getBytes("UTF-8"));
            o.write(body);
            o.flush();
        } catch (IOException ignored) {
        }
    }
}
