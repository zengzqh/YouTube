package com.lite.tube;

import java.io.ByteArrayInputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.KeyStore;
import java.security.SecureRandom;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;

/** 自测用 mock 上游服务（纯 Java、独立实现，不依赖 Android / 真实节点）。 */
final class Mocks {

    private Mocks() {
    }

    static Thread bg(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        t.start();
        return t;
    }

    static void close(Socket s) {
        if (s == null) return;
        try {
            s.close();
        } catch (IOException ignored) {
        }
    }

    static void close(ServerSocket s) {
        if (s == null) return;
        try {
            s.close();
        } catch (IOException ignored) {
        }
    }

    static void copy(InputStream in, OutputStream out) {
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

    /** 双向管道：先结束的一方关闭两个 socket。 */
    static void pipe(final Socket a, final Socket b) throws IOException {
        bg(new Runnable() {
            public void run() {
                try {
                    copy(a.getInputStream(), b.getOutputStream());
                } catch (IOException ignored) {
                }
                close(a);
                close(b);
            }
        }, "mock-pipe");
        copy(b.getInputStream(), a.getOutputStream());
        close(a);
        close(b);
    }

    // ==================== Echo ====================

    static final class Echo {
        final ServerSocket ss;

        Echo() throws IOException {
            ss = new ServerSocket(0);
            bg(new Runnable() {
                public void run() {
                    for (; ; ) {
                        final Socket s;
                        try {
                            s = ss.accept();
                        } catch (IOException e) {
                            return;
                        }
                        bg(new Runnable() {
                            public void run() {
                                try {
                                    System.out.println("[mock-echo] accepted");
                                    copy(s.getInputStream(), s.getOutputStream());
                                } catch (IOException ignored) {
                                } finally {
                                    close(s);
                                }
                            }
                        }, "echo-conn");
                    }
                }
            }, "echo-accept");
        }

        int port() {
            return ss.getLocalPort();
        }

        void stop() {
            close(ss);
        }
    }

    // ==================== HTTP 源站（回 "OK-origin"） ====================

    static final class Origin {
        final ServerSocket ss;

        Origin() throws IOException {
            ss = new ServerSocket(0);
            bg(new Runnable() {
                public void run() {
                    for (; ; ) {
                        final Socket s;
                        try {
                            s = ss.accept();
                        } catch (IOException e) {
                            return;
                        }
                        bg(new Runnable() {
                            public void run() {
                                try {
                                    InputStream in = s.getInputStream();
                                    String line;
                                    while ((line = Upstream.readLine(in)) != null && !line.isEmpty()) {
                                        // 丢弃请求头
                                    }
                                    byte[] body = "OK-origin".getBytes("UTF-8");
                                    String resp = "HTTP/1.1 200 OK\r\nContent-Length: " + body.length
                                            + "\r\nConnection: close\r\n\r\n";
                                    OutputStream o = s.getOutputStream();
                                    o.write(resp.getBytes("UTF-8"));
                                    o.write(body);
                                    o.flush();
                                } catch (IOException ignored) {
                                } finally {
                                    close(s);
                                }
                            }
                        }, "origin-conn");
                    }
                }
            }, "origin-accept");
        }

        int port() {
            return ss.getLocalPort();
        }

        void stop() {
            close(ss);
        }
    }

    // ==================== SOCKS5 ====================

    static final class Socks5 {
        final ServerSocket ss;
        private final boolean needAuth;
        private final String user, pass;

        Socks5(boolean needAuth, String user, String pass) throws IOException {
            this.needAuth = needAuth;
            this.user = user;
            this.pass = pass;
            ss = new ServerSocket(0);
            bg(new Runnable() {
                public void run() {
                    for (; ; ) {
                        final Socket s;
                        try {
                            s = ss.accept();
                        } catch (IOException e) {
                            return;
                        }
                        bg(new Runnable() {
                            public void run() {
                                try {
                                    System.out.println("[mock-conn] accepted");
                                    serve(s);
                                } catch (IOException e) {
                                    e.printStackTrace(System.out);
                                } finally {
                                    close(s);
                                }
                            }
                        }, "socks5-conn");
                    }
                }
            }, "socks5-accept");
        }

        private void serve(Socket s) throws IOException {
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();
            byte[] g = Upstream.readFully(in, 2);
            if ((g[0] & 0xff) != 5) throw new IOException("bad ver");
            int nm = g[1] & 0xff;
            byte[] meth = Upstream.readFully(in, nm);
            boolean o0 = false, o2 = false;
            for (byte m : meth) {
                if (m == 0) o0 = true;
                if (m == 2) o2 = true;
            }
            if (needAuth) {
                if (!o2) throw new IOException("no auth method offered");
                out.write(new byte[]{5, 2});
                out.flush();
                byte[] h = Upstream.readFully(in, 2);
                byte[] u = Upstream.readFully(in, h[1] & 0xff);
                byte[] plen = Upstream.readFully(in, 1);
                byte[] p = Upstream.readFully(in, plen[0] & 0xff);
                if (!user.equals(new String(u, "UTF-8")) || !pass.equals(new String(p, "UTF-8"))) {
                    out.write(new byte[]{1, 1});
                    out.flush();
                    throw new IOException("bad creds");
                }
                out.write(new byte[]{1, 0});
                out.flush();
            } else {
                if (!o0) throw new IOException("no method");
                out.write(new byte[]{5, 0});
                out.flush();
            }
            byte[] req = Upstream.readFully(in, 4);
            if ((req[0] & 0xff) != 5 || req[1] != 1) throw new IOException("bad req");
            String host;
            int port;
            int atyp = req[3] & 0xff;
            if (atyp == 1) {
                host = InetAddress.getByAddress(Upstream.readFully(in, 4)).getHostAddress();
            } else if (atyp == 3) {
                int l = Upstream.readFully(in, 1)[0] & 0xff;
                host = new String(Upstream.readFully(in, l), "UTF-8");
            } else if (atyp == 4) {
                host = InetAddress.getByAddress(Upstream.readFully(in, 16)).getHostAddress();
            } else {
                throw new IOException("bad atyp");
            }
            byte[] pb = Upstream.readFully(in, 2);
            port = ((pb[0] & 0xff) << 8) | (pb[1] & 0xff);
            Socket t = new Socket();
            t.connect(new InetSocketAddress(host, port), 5000);
            out.write(new byte[]{5, 0, 0, 1, 0, 0, 0, 0, 0, 0}); // 4头 + 4bind-ip + 2bind-port
            out.flush();
            pipe(s, t);
        }

        int port() {
            return ss.getLocalPort();
        }

        void stop() {
            close(ss);
        }
    }

    // ==================== HTTP CONNECT ====================

    static final class HttpProxy {
        final ServerSocket ss;

        HttpProxy() throws IOException {
            ss = new ServerSocket(0);
            bg(new Runnable() {
                public void run() {
                    for (; ; ) {
                        final Socket s;
                        try {
                            s = ss.accept();
                        } catch (IOException e) {
                            return;
                        }
                        bg(new Runnable() {
                            public void run() {
                                try {
                                    System.out.println("[mock-conn] accepted");
                                    serve(s);
                                } catch (IOException e) {
                                    e.printStackTrace(System.out);
                                } finally {
                                    close(s);
                                }
                            }
                        }, "httpproxy-conn");
                    }
                }
            }, "httpproxy-accept");
        }

        private void serve(Socket s) throws IOException {
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();
            String line = Upstream.readLine(in);
            if (line == null || !line.startsWith("CONNECT ")) throw new IOException("expect CONNECT");
            String[] p = line.split(" ");
            String[] hp = p[1].split(":");
            String host = hp[0];
            int port = Integer.parseInt(hp[1]);
            String l;
            while ((l = Upstream.readLine(in)) != null && !l.isEmpty()) {
                // 跳过头
            }
            Socket t = new Socket();
            t.connect(new InetSocketAddress(host, port), 5000);
            out.write("HTTP/1.1 200 Connection Established\r\n\r\n".getBytes("UTF-8"));
            out.flush();
            pipe(s, t);
        }

        int port() {
            return ss.getLocalPort();
        }

        void stop() {
            close(ss);
        }
    }

    // ==================== Shadowsocks AEAD ====================

    static final class Ss {
        final ServerSocket ss;
        private final String method;
        private final String password;

        Ss(String method, String password) throws IOException {
            this.method = method;
            this.password = password;
            ss = new ServerSocket(0);
            bg(new Runnable() {
                public void run() {
                    for (; ; ) {
                        final Socket s;
                        try {
                            s = ss.accept();
                        } catch (IOException e) {
                            return;
                        }
                        bg(new Runnable() {
                            public void run() {
                                try {
                                    System.out.println("[mock-conn] accepted");
                                    serve(s);
                                } catch (IOException e) {
                                    e.printStackTrace(System.out);
                                } finally {
                                    close(s);
                                }
                            }
                        }, "ss-conn");
                    }
                }
            }, "ss-accept");
        }

        private void serve(Socket s) throws IOException {
            int keyLen = method.equals("aes-128-gcm") ? 16 : 32;
            String alg = method.contains("chacha") ? "ChaCha20-Poly1305" : "AES/GCM/NoPadding";
            int saltLen = keyLen > 16 ? keyLen : 16;
            byte[] psk = Upstream.evpBytesToKey(password.getBytes("UTF-8"), keyLen);
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();
            byte[] salt = Upstream.readFully(in, saltLen);
            byte[] sub = Upstream.hkdfSha1(psk, salt, "ss-subkey".getBytes("UTF-8"), keyLen);
            ChunkReader cr = new ChunkReader(in, alg, sub);
            byte[] hdr = cr.next();
            // 解析 ATYP + 地址 + 端口
            InputStream hs = new ByteArrayInputStream(hdr);
            int atyp = hs.read();
            String host;
            if (atyp == 1) {
                host = InetAddress.getByAddress(Upstream.readFully(hs, 4)).getHostAddress();
            } else if (atyp == 3) {
                int l = Upstream.readFully(hs, 1)[0] & 0xff;
                host = new String(Upstream.readFully(hs, l), "UTF-8");
            } else {
                host = InetAddress.getByAddress(Upstream.readFully(hs, 16)).getHostAddress();
            }
            byte[] pb = Upstream.readFully(hs, 2);
            int port = ((pb[0] & 0xff) << 8) | (pb[1] & 0xff);
            Socket t = new Socket();
            t.connect(new InetSocketAddress(host, port), 5000);
            // 回程独立 salt
            byte[] osalt = new byte[saltLen];
            new SecureRandom().nextBytes(osalt);
            out.write(osalt);
            out.flush();
            byte[] osub = Upstream.hkdfSha1(psk, osalt, "ss-subkey".getBytes("UTF-8"), keyLen);
            final ChunkWriter cw = new ChunkWriter(out, alg, osub);
            final Socket ft = t;
            bg(new Runnable() {
                public void run() {
                    try {
                        copy(ft.getInputStream(), new OutputStream() {
                            @Override
                            public void write(int b) throws IOException {
                                cw.write(new byte[]{(byte) b}, 0, 1);
                            }

                            @Override
                            public void write(byte[] b, int off, int len) throws IOException {
                                cw.write(b, off, len);
                            }
                        });
                    } catch (IOException ignored) {
                    }
                    close(ft);
                    close(s);
                }
            }, "ss-up");
            try {
                byte[] chunk;
                while ((chunk = cr.next()) != null) {
                    t.getOutputStream().write(chunk);
                    t.getOutputStream().flush();
                }
            } catch (IOException ignored) {
            }
            close(t);
            close(s);
        }

        /** 独立的 AEAD 分块读取实现。 */
        static final class ChunkReader {
            private final InputStream in;
            private final String alg;
            private final byte[] key;
            private final byte[] nonce = new byte[12];

            ChunkReader(InputStream in, String alg, byte[] key) {
                this.in = in;
                this.alg = alg;
                this.key = key;
            }

            byte[] next() throws IOException {
                byte[] ct;
                try {
                    ct = Upstream.readFully(in, 2 + 16);
                } catch (IOException e) {
                    return null; // 干净结束
                }
                byte[] lb = open(ct); // 解密错误正常抛出
                int size = ((lb[0] & 0xff) << 8 | (lb[1] & 0xff)) & 0x3FFF;
                if (size == 0) return next();
                return open(Upstream.readFully(in, size + 16));
            }

            private byte[] open(byte[] ct) throws IOException {
                try {
                    Cipher c = Cipher.getInstance(alg);
                    c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, keyAlg(alg)),
                            paramSpec(alg, nonce));
                    byte[] r = c.doFinal(ct);
                    Upstream.incNonce(nonce);
                    return r;
                } catch (Exception e) {
                    throw new IOException("mock ss open: " + e);
                }
            }
        }

        /** 独立的 AEAD 分块写入实现。 */
        static final class ChunkWriter {
            private final OutputStream out;
            private final String alg;
            private final byte[] key;
            private final byte[] nonce = new byte[12];

            ChunkWriter(OutputStream out, String alg, byte[] key) {
                this.out = out;
                this.alg = alg;
                this.key = key;
            }

            void write(byte[] b, int off, int len) throws IOException {
                while (len > 0) {
                    int n = Math.min(len, 0x3FFF);
                    byte[] chunk = new byte[n];
                    System.arraycopy(b, off, chunk, 0, n);
                    byte[] lenBlock = new byte[]{(byte) (n >> 8), (byte) n};
                    out.write(seal(lenBlock));
                    out.write(seal(chunk));
                    off += n;
                    len -= n;
                }
                out.flush();
            }

            private byte[] seal(byte[] data) throws IOException {
                try {
                    Cipher c = Cipher.getInstance(alg);
                    c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, keyAlg(alg)),
                            paramSpec(alg, nonce));
                    byte[] r = c.doFinal(data);
                    Upstream.incNonce(nonce);
                    return r;
                } catch (Exception e) {
                    throw new IOException("mock ss seal: " + e);
                }
            }
        }

        static String keyAlg(String alg) {
            return alg.startsWith("AES") ? "AES" : "ChaCha20";
        }

        /** AES-GCM 用 GCMParameterSpec，ChaCha20-Poly1305 用 IvParameterSpec。 */
        static java.security.spec.AlgorithmParameterSpec paramSpec(String alg, byte[] nonce) {
            return alg.startsWith("AES") ? new GCMParameterSpec(128, nonce)
                    : new javax.crypto.spec.IvParameterSpec(nonce);
        }

        int port() {
            return ss.getLocalPort();
        }

        void stop() {
            close(ss);
        }
    }

    // ==================== VLESS (tcp|ws × plain|tls) ====================

    static final class Vless {
        final ServerSocket ss;
        private final boolean tls;
        private final boolean ws;

        Vless(boolean tls, boolean ws) throws IOException {
            this.tls = tls;
            this.ws = ws;
            if (tls) {
                String path = System.getenv("SELFTEST_KS");
                if (path == null) throw new IOException("SELFTEST_KS 未设置");
                try {
                    KeyStore kst = KeyStore.getInstance("PKCS12");
                    kst.load(new FileInputStream(path), "testpass".toCharArray());
                    KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
                    kmf.init(kst, "testpass".toCharArray());
                    SSLContext ctx = SSLContext.getInstance("TLS");
                    ctx.init(kmf.getKeyManagers(), null, new SecureRandom());
                    ss = (SSLServerSocket) ctx.getServerSocketFactory().createServerSocket(0);
                } catch (IOException e) {
                    throw e;
                } catch (Exception e) {
                    throw new IOException("mock TLS 初始化失败: " + e);
                }
            } else {
                ss = new ServerSocket(0);
            }
            bg(new Runnable() {
                public void run() {
                    for (; ; ) {
                        final Socket s;
                        try {
                            s = ss.accept();
                        } catch (IOException e) {
                            return;
                        }
                        bg(new Runnable() {
                            public void run() {
                                try {
                                    System.out.println("[mock-conn] accepted");
                                    serve(s);
                                } catch (IOException e) {
                                    e.printStackTrace(System.out);
                                } finally {
                                    close(s);
                                }
                            }
                        }, "vless-conn");
                    }
                }
            }, "vless-accept");
        }

        private static final class Tgt {
            String host;
            int port;
        }

        private static Tgt parseHeader(InputStream hs) throws IOException {
            Tgt t = new Tgt();
            int ver = hs.read();
            if (ver != 0) throw new IOException("bad vless ver " + ver);
            Upstream.skipFully(hs, 16); // uuid
            int addon = hs.read();
            if (addon < 0) throw new IOException("truncated");
            Upstream.skipFully(hs, addon);
            int cmd = hs.read();
            if (cmd != 1) throw new IOException("bad cmd " + cmd);
            byte[] pb = Upstream.readFully(hs, 2);
            t.port = ((pb[0] & 0xff) << 8) | (pb[1] & 0xff);
            int atyp = hs.read();
            if (atyp == 1) {
                t.host = InetAddress.getByAddress(Upstream.readFully(hs, 4)).getHostAddress();
            } else if (atyp == 3) {
                int l = Upstream.readFully(hs, 1)[0] & 0xff;
                t.host = new String(Upstream.readFully(hs, l), "UTF-8");
            } else if (atyp == 4) {
                t.host = InetAddress.getByAddress(Upstream.readFully(hs, 16)).getHostAddress();
            } else {
                throw new IOException("bad atyp " + atyp);
            }
            return t;
        }

        private void serve(final Socket s) throws IOException {
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();
            Tgt target;
            if (ws) {
                String line;
                boolean upgrade = false;
                while ((line = Upstream.readLine(in)) != null && !line.isEmpty()) {
                    if (line.startsWith("GET ") && line.contains("HTTP/1.1")) upgrade = true;
                }
                if (!upgrade) throw new IOException("expect ws upgrade");
                out.write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\n"
                        .getBytes("UTF-8"));
                out.write("Connection: Upgrade\r\n\r\n".getBytes("UTF-8"));
                out.flush();
                byte[] firstMsg = Upstream.wsReadMessage(in, null);
                target = parseHeader(new ByteArrayInputStream(firstMsg));
                Upstream.wsWriteFrame(out, new byte[]{0, 0}, false);
            } else {
                Upstream.BufferedInput bi = new Upstream.BufferedInput(in);
                target = parseHeader(bi);
                out.write(new byte[]{0, 0});
                out.flush();
                in = bi;
            }
            final Socket t = new Socket();
            t.connect(new InetSocketAddress(target.host, target.port), 5000);
            if (!ws) {
                // tcp：必须继续从带缓冲的 in 读（头之后可能已有客户端数据）
                final InputStream fin2 = in;
                final OutputStream fout2 = out;
                bg(new Runnable() {
                    public void run() {
                        try {
                            copy(t.getInputStream(), fout2);
                        } catch (IOException ignored) {
                        }
                        close(t);
                        close(s);
                    }
                }, "vless-up");
                copy(fin2, t.getOutputStream());
                close(t);
                close(s);
                return;
            }
            if (ws) {
                final InputStream fin = in;
                final OutputStream fout = out;
                bg(new Runnable() {
                    public void run() {
                        byte[] buf = new byte[8192];
                        try {
                            int n;
                            while ((n = t.getInputStream().read(buf)) > 0) {
                                byte[] part = new byte[n];
                                System.arraycopy(buf, 0, part, 0, n);
                                Upstream.wsWriteFrame(fout, part, false);
                            }
                        } catch (IOException ignored) {
                        } finally {
                            close(t);
                            close(s);
                        }
                    }
                }, "vless-ws-up");
                try {
                    for (; ; ) {
                        byte[] msg = Upstream.wsReadMessage(fin, null);
                        t.getOutputStream().write(msg);
                        t.getOutputStream().flush();
                    }
                } catch (IOException ignored) {
                }
                close(t);
                close(s);
            } else {
                pipe(s, t);
            }
        }

        int port() {
            return ss.getLocalPort();
        }

        void stop() {
            close(ss);
        }
    }
}
