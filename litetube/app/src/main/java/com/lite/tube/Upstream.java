package com.lite.tube;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.Random;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * 上游代理连接（纯 Java 实现，替代 Xray 内核）：
 *   SOCKS5（域名交服务端解析）/ HTTP-CONNECT / Shadowsocks AEAD / VLESS(tcp|ws + none|tls)。
 * 与参考实现 go-shadowsocks2 对齐：HKDF-SHA1("ss-subkey")、2 字节大端长度块、
 * nonce 每次加密后小端自增、每个方向独立 salt。
 */
final class Upstream {
    final Socket sock;
    final InputStream in;
    final OutputStream out;

    Upstream(Socket s, InputStream i, OutputStream o) {
        sock = s;
        in = i;
        out = o;
    }

    static Upstream connect(ProxyNode n, String host, int port, int timeoutMs) throws IOException {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(n.host, n.port), timeoutMs);
            s.setTcpNoDelay(true);
            switch (n.kind) {
                case SOCKS5:
                    return socks5(s, n, host, port);
                case HTTP:
                    return httpConnect(s, n, host, port);
                case SS:
                    return ss(s, n, host, port);
                case VLESS:
                    return vless(s, n, host, port, timeoutMs);
                default:
                    throw new IOException("未知代理类型");
            }
        } catch (IOException e) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
            throw new IOException("上游 " + n.kind + " " + n.host + ":" + n.port
                    + " → " + host + ":" + port + " 失败: " + e, e);
        } catch (RuntimeException e) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
            throw new IOException(e);
        }
    }

    void close() {
        try {
            sock.close();
        } catch (IOException ignored) {
        }
    }

    // ==================== SOCKS5 ====================

    private static Upstream socks5(Socket s, ProxyNode n, String host, int port) throws IOException {
        InputStream in = s.getInputStream();
        OutputStream out = s.getOutputStream();
        s.setSoTimeout(10000); // 握手超时，避免挂死
        boolean auth = n.user != null && !n.user.isEmpty();
        if (auth) out.write(new byte[]{5, 2, 0, 2});
        else out.write(new byte[]{5, 1, 0});
        out.flush();
        byte[] sel = readFully(in, 2);
        if (sel[0] != 5) throw new IOException("SOCKS5 版本错误");
        int method = sel[1] & 0xff;
        if (method == 2) {
            byte[] u = n.user.getBytes("UTF-8");
            byte[] p = (n.pass == null ? "" : n.pass).getBytes("UTF-8");
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            bo.write(1);
            bo.write(u.length);
            bo.write(u, 0, u.length);
            bo.write(p.length);
            bo.write(p, 0, p.length);
            out.write(bo.toByteArray());
            out.flush();
            byte[] r = readFully(in, 2);
            if (r[0] != 1 || r[1] != 0) throw new IOException("SOCKS5 用户名/密码错误");
        } else if (method != 0) {
            throw new IOException("SOCKS5 无可用认证方式 (" + method + ")");
        }
        byte[] hb = host.getBytes("UTF-8");
        ByteArrayOutputStream req = new ByteArrayOutputStream();
        req.write(5);
        req.write(1);
        req.write(0);
        req.write(3); // 域名
        req.write(hb.length);
        req.write(hb, 0, hb.length);
        req.write((port >> 8) & 0xff);
        req.write(port & 0xff);
        out.write(req.toByteArray());
        out.flush();
        byte[] head = readFully(in, 4);
        if ((head[0] & 0xff) != 5) throw new IOException("SOCKS5 应答版本错误");
        if (head[1] != 0) throw new IOException("SOCKS5 连接被拒绝 (" + (head[1] & 0xff) + ")");
        int atyp = head[3] & 0xff;
        if (atyp == 1) readFully(in, 4);
        else if (atyp == 3) readFully(in, (readFully(in, 1)[0] & 0xff));
        else if (atyp == 4) readFully(in, 16);
        readFully(in, 2);
        s.setSoTimeout(0);
        return new Upstream(s, in, out);
    }

    // ==================== HTTP CONNECT ====================

    private static Upstream httpConnect(Socket s, ProxyNode n, String host, int port) throws IOException {
        InputStream in = s.getInputStream();
        OutputStream out = s.getOutputStream();
        s.setSoTimeout(10000);
        StringBuilder sb = new StringBuilder();
        sb.append("CONNECT ").append(host).append(':').append(port).append(" HTTP/1.1\r\n");
        sb.append("Host: ").append(host).append(':').append(port).append("\r\n");
        if (n.user != null && !n.user.isEmpty()) {
            String cred = n.user + ":" + (n.pass == null ? "" : n.pass);
            sb.append("Proxy-Authorization: Basic ").append(B64.encode(cred.getBytes("UTF-8"))).append("\r\n");
        }
        sb.append("Proxy-Connection: keep-alive\r\n\r\n");
        out.write(sb.toString().getBytes("UTF-8"));
        out.flush();
        String status = readLine(in);
        if (status == null || status.indexOf(' ') < 0) throw new IOException("HTTP 代理无应答");
        int code = Integer.parseInt(status.split(" ")[1]);
        if (code < 200 || code >= 300) throw new IOException("HTTP 代理拒绝 (" + code + ")");
        String line;
        while ((line = readLine(in)) != null && !line.isEmpty()) {
            // 跳过应答头
        }
        s.setSoTimeout(0);
        return new Upstream(s, in, out);
    }

    // ==================== Shadowsocks AEAD ====================

    private static Upstream ss(Socket s, ProxyNode n, String host, int port) throws IOException {
        String alg;
        int keyLen;
        if (n.method.equals("aes-128-gcm")) {
            alg = "AES/GCM/NoPadding";
            keyLen = 16;
        } else if (n.method.equals("aes-256-gcm")) {
            alg = "AES/GCM/NoPadding";
            keyLen = 32;
        } else if (n.method.equals("chacha20-ietf-poly1305")) {
            alg = "ChaCha20-Poly1305";
            keyLen = 32;
        } else {
            throw new IOException("不支持的 ss 加密方式 " + n.method);
        }
        byte[] psk = evpBytesToKey(n.password.getBytes("UTF-8"), keyLen);
        int saltLen = keyLen > 16 ? keyLen : 16;
        byte[] salt = randomBytes(saltLen);
        InputStream in = s.getInputStream();
        OutputStream out = s.getOutputStream();
        s.setSoTimeout(10000);
        out.write(salt);
        out.flush();
        byte[] subkey = hkdfSha1(psk, salt, "ss-subkey".getBytes("UTF-8"), keyLen);

        SsWriter w = new SsWriter(out, alg, subkey);
        // 首个分块 = 请求头 (ATYP + 地址 + 端口)
        ByteArrayOutputStream hd = new ByteArrayOutputStream();
        writeAddr(hd, host, port);
        w.write(hd.toByteArray());
        w.flush();

        byte[] rsalt = readFully(in, saltLen);
        byte[] rsub = hkdfSha1(psk, rsalt, "ss-subkey".getBytes("UTF-8"), keyLen);
        SsReader r = new SsReader(in, alg, rsub);
        s.setSoTimeout(0);
        return new Upstream(s, r, w);
    }

    private static final class SsWriter extends OutputStream {
        private final OutputStream o;
        private final String alg;
        private final byte[] key;
        private final byte[] nonce = new byte[12];

        SsWriter(OutputStream o, String alg, byte[] key) {
            this.o = o;
            this.alg = alg;
            this.key = key;
        }

        @Override
        public void write(int b) throws IOException {
            write(new byte[]{(byte) b}, 0, 1);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            while (len > 0) {
                int n = Math.min(len, 0x3FFF);
                byte[] chunk = new byte[n];
                System.arraycopy(b, off, chunk, 0, n);
                byte[] lenBlock = new byte[]{(byte) (n >> 8), (byte) n};
                o.write(seal(lenBlock));
                o.write(seal(chunk));
                off += n;
                len -= n;
            }
        }

        private byte[] seal(byte[] data) throws IOException {
            try {
                Cipher c = Cipher.getInstance(alg);
                c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, alg.startsWith("AES") ? "AES" : "ChaCha20"),
                        paramSpec(alg, nonce));

                byte[] r = c.doFinal(data);
                incNonce(nonce);
                return r;
            } catch (Exception e) {
                throw new IOException("ss 加密失败: " + e);
            }
        }

        @Override
        public void flush() throws IOException {
            o.flush();
        }

        @Override
        public void close() throws IOException {
            o.close();
        }
    }

    private static final class SsReader extends InputStream {
        private final InputStream in;
        private final String alg;
        private final byte[] key;
        private final byte[] nonce = new byte[12];
        private byte[] buf = new byte[0];
        private int pos;

        SsReader(InputStream in, String alg, byte[] key) {
            this.in = in;
            this.alg = alg;
            this.key = key;
        }

        @Override
        public int read() throws IOException {
            byte[] b = new byte[1];
            int n = read(b, 0, 1);
            return n <= 0 ? -1 : b[0] & 0xff;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (pos >= buf.length) {
                if (!fill()) return -1;
            }
            int n = Math.min(len, buf.length - pos);
            System.arraycopy(buf, pos, b, off, n);
            pos += n;
            return n;
        }

        private boolean fill() throws IOException {
            for (; ; ) {
                byte[] lb = open(readFully(in, 2 + 16));
                int size = ((lb[0] & 0xff) << 8 | (lb[1] & 0xff)) & 0x3FFF;
                if (size == 0) continue; // 跳过空块
                buf = open(readFully(in, size + 16));
                pos = 0;
                return true;
            }
        }

        private byte[] open(byte[] ct) throws IOException {
            try {
                Cipher c = Cipher.getInstance(alg);
                c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, alg.startsWith("AES") ? "AES" : "ChaCha20"),
                        paramSpec(alg, nonce));
                byte[] r = c.doFinal(ct);
                incNonce(nonce);
                return r;
            } catch (Exception e) {
                throw new IOException("ss 解密失败: " + e);
            }
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }

    // ==================== VLESS (tcp/ws + none/tls) ====================

    private static Upstream vless(Socket s, ProxyNode n, String host, int port, int timeoutMs) throws IOException {
        String sec = n.q("security", "none");
        String type = n.q("type", "tcp");
        String sni = n.q("sni", n.q("host", n.host));
        Socket cur = s;
        s.setSoTimeout(10000);
        if (sec.equals("tls")) {
            SSLSocket ssl = tlsClient(s, sni, "1".equals(n.q("allowInsecure", "0")));
            ssl.startHandshake();
            cur = ssl;
        }
        InputStream rawIn = cur.getInputStream();
        OutputStream rawOut = cur.getOutputStream();

        // 构造 vless 请求头
        ByteArrayOutputStream hb = new ByteArrayOutputStream();
        hb.write(0); // version
        hb.write(uuidBytes(n.uuid));
        hb.write(0); // addon length
        hb.write(1); // cmd = TCP
        hb.write((port >> 8) & 0xff);
        hb.write(port & 0xff);
        writeAddrBody(hb, host); // vless: port 在前，地址体不再带 port
        byte[] header = hb.toByteArray();

        if (type.equals("ws")) {
            String path = n.q("path", "/");
            String hostHdr = n.q("host", sni);
            wsHandshake(rawIn, rawOut, path, hostHdr);
            // 请求头作为第一条 WS 消息
            wsWriteFrame(rawOut, header, true);
            WsInput win = new WsInput(rawIn, rawOut);
            byte[] resp = win.readAtLeast(2);
            int addon = resp[1] & 0xff;
            if (resp.length < 2 + addon) resp = concat(resp, win.readAtLeast(2 + addon - resp.length));
            win.prepend(resp, 2 + addon);
            s.setSoTimeout(0);
            return new Upstream(cur, win, new WsOutput(rawOut));
        }

        rawOut.write(header);
        rawOut.flush();
        BufferedInput bin = new BufferedInput(rawIn);
        int ver = bin.read();
        if (ver < 0) throw new EOFException("vless 服务端无应答");
        int addon = bin.read();
        if (addon < 0) throw new EOFException("vless 应答截断");
        skipFully(bin, addon);
        s.setSoTimeout(0);
        return new Upstream(cur, bin, rawOut);
    }

    static SSLSocket tlsClient(Socket s, String sni, boolean trustAll) throws IOException {
        try {
            SSLContext ctx = SSLContext.getInstance("TLS");
            if (trustAll) {
                ctx.init(null, new TrustManager[]{new X509TrustManager() {
                    public void checkClientTrusted(X509Certificate[] c, String a) {
                    }

                    public void checkServerTrusted(X509Certificate[] c, String a) {
                    }

                    public X509Certificate[] getAcceptedIssuers() {
                        return new X509Certificate[0];
                    }
                }}, new SecureRandom());
            } else {
                ctx.init(null, null, null);
            }
            return (SSLSocket) ctx.getSocketFactory().createSocket(s, sni, s.getPort(), true);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("TLS 初始化失败: " + e);
        }
    }

    private static void wsHandshake(InputStream in, OutputStream out, String path, String hostHdr)
            throws IOException {
        byte[] key = randomBytes(16);
        StringBuilder sb = new StringBuilder();
        sb.append("GET ").append(path).append(" HTTP/1.1\r\n");
        sb.append("Host: ").append(hostHdr).append("\r\n");
        sb.append("Upgrade: websocket\r\n");
        sb.append("Connection: Upgrade\r\n");
        sb.append("Sec-WebSocket-Key: ").append(B64.encode(key)).append("\r\n");
        sb.append("Sec-WebSocket-Version: 13\r\n\r\n");
        out.write(sb.toString().getBytes("UTF-8"));
        out.flush();
        String status = readLine(in);
        if (status == null || status.indexOf("101") < 0) {
            throw new IOException("WebSocket 升级失败: " + status);
        }
        String line;
        while ((line = readLine(in)) != null && !line.isEmpty()) {
            // 跳过应答头
        }
    }

    // ---------- WebSocket 帧（供客户端与自测 mock 共用） ----------

    static void wsWriteFrame(OutputStream o, byte[] data, boolean mask) throws IOException {
        int len = data.length;
        byte[] frame;
        int headLen = 2 + (len < 126 ? 0 : len < 65536 ? 2 : 8) + (mask ? 4 : 0);
        frame = new byte[headLen + len];
        frame[0] = (byte) 0x82; // FIN + binary
        int i = 1;
        if (len < 126) {
            frame[i++] = (byte) ((mask ? 0x80 : 0) | len);
        } else if (len < 65536) {
            frame[i++] = (byte) ((mask ? 0x80 : 0) | 126);
            frame[i++] = (byte) (len >> 8);
            frame[i++] = (byte) len;
        } else {
            frame[i++] = (byte) ((mask ? 0x80 : 0) | 127);
            for (int k = 0; k < 4; k++) frame[i++] = 0;
            frame[i++] = (byte) (len >> 24);
            frame[i++] = (byte) (len >> 16);
            frame[i++] = (byte) (len >> 8);
            frame[i++] = (byte) len;
        }
        if (mask) {
            byte[] mk = randomBytes(4);
            System.arraycopy(mk, 0, frame, i, 4);
            i += 4;
            for (int k = 0; k < len; k++) frame[i + k] = (byte) (data[k] ^ mk[k & 3]);
        } else {
            System.arraycopy(data, 0, frame, i, len);
        }
        o.write(frame);
        o.flush();
    }

    static final class WsFrame {
        boolean fin;
        int opcode;
        byte[] payload;
    }

    static WsFrame wsReadFrame(InputStream in) throws IOException {
        byte[] h = readFully(in, 2);
        WsFrame f = new WsFrame();
        f.fin = (h[0] & 0x80) != 0;
        f.opcode = h[0] & 0x0f;
        boolean masked = (h[1] & 0x80) != 0;
        long len = h[1] & 0x7f;
        if (len == 126) {
            byte[] e = readFully(in, 2);
            len = ((e[0] & 0xffL) << 8) | (e[1] & 0xffL);
        } else if (len == 127) {
            byte[] e = readFully(in, 8);
            len = 0;
            for (int i = 0; i < 8; i++) len = (len << 8) | (e[i] & 0xffL);
        }
        if (len > 64 * 1024 * 1024) throw new IOException("WS 帧过大");
        byte[] mk = masked ? readFully(in, 4) : null;
        byte[] payload = readFully(in, (int) len);
        if (mk != null) for (int i = 0; i < payload.length; i++) payload[i] ^= mk[i & 3];
        f.payload = payload;
        return f;
    }

    /** 读取一条完整的 WS 数据消息（处理分片；自动回复 ping）。 */
    static byte[] wsReadMessage(InputStream in, OutputStream pongTo) throws IOException {
        ByteArrayOutputStream msg = new ByteArrayOutputStream();
        boolean started = false;
        for (; ; ) {
            WsFrame f = wsReadFrame(in);
            if (f.opcode == 8) throw new EOFException("WS 关闭");
            if (f.opcode == 9) { // ping → pong（客户端帧需掩码）
                if (pongTo != null) {
                    byte[] payload = f.payload;
                    byte[] mk = randomBytes(4);
                    int plen = payload.length;
                    ByteArrayOutputStream fo = new ByteArrayOutputStream();
                    fo.write(0x8a); // FIN + pong
                    if (plen < 126) {
                        fo.write(0x80 | plen);
                    } else {
                        fo.write(0x80 | 126);
                        fo.write((plen >> 8) & 0xff);
                        fo.write(plen & 0xff);
                    }
                    fo.write(mk, 0, 4);
                    for (int i = 0; i < plen; i++) fo.write(payload[i] ^ mk[i & 3]);
                    synchronized (pongTo) {
                        pongTo.write(fo.toByteArray());
                        pongTo.flush();
                    }
                }
                continue;
            }
            if (f.opcode == 10) continue;
            if (f.opcode == 1 || f.opcode == 2) {
                msg.write(f.payload, 0, f.payload.length);
                started = true;
                if (f.fin) return msg.toByteArray();
            } else if (f.opcode == 0) {
                if (!started) throw new IOException("WS 分片序列错误");
                msg.write(f.payload, 0, f.payload.length);
                if (f.fin) return msg.toByteArray();
            } else {
                throw new IOException("未知 WS opcode " + f.opcode);
            }
        }
    }

    /** WebSocket 输入流：按消息投递字节流（vless 应答头在此消费）。 */
    static final class WsInput extends InputStream {
        private final InputStream in;
        private final OutputStream pongTo;
        private byte[] buf = new byte[0];
        private int pos;
        private boolean eof;

        WsInput(InputStream in, OutputStream pongTo) {
            this.in = in;
            this.pongTo = pongTo;
        }

        /** 把已有字节放回缓冲头部。 */
        void prepend(byte[] data, int off) {
            byte[] nb = new byte[data.length - off];
            System.arraycopy(data, off, nb, 0, nb.length);
            byte[] merged = new byte[nb.length + (buf.length - pos)];
            System.arraycopy(nb, 0, merged, 0, nb.length);
            System.arraycopy(buf, pos, merged, nb.length, buf.length - pos);
            buf = merged;
            pos = 0;
        }

        /** 至少读取 n 字节（用于解析应答头）。 */
        byte[] readAtLeast(int n) throws IOException {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            while (bo.size() < n) {
                int b = read();
                if (b < 0) throw new EOFException("WS 提前结束");
                bo.write(b);
            }
            return bo.toByteArray();
        }

        @Override
        public int read() throws IOException {
            byte[] b = new byte[1];
            return read(b, 0, 1) <= 0 ? -1 : b[0] & 0xff;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (pos >= buf.length) {
                if (eof) return -1;
                try {
                    buf = wsReadMessage(in, pongTo);
                } catch (EOFException e) {
                    eof = true;
                    return -1;
                }
                pos = 0;
                if (buf.length == 0) return read(b, off, len);
            }
            int n = Math.min(len, buf.length - pos);
            System.arraycopy(buf, pos, b, off, n);
            pos += n;
            return n;
        }
    }

    /** WebSocket 输出流：每次 write 一条掩码帧。 */
    static final class WsOutput extends OutputStream {
        private final OutputStream o;

        WsOutput(OutputStream o) {
            this.o = o;
        }

        @Override
        public void write(int b) throws IOException {
            write(new byte[]{(byte) b}, 0, 1);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            byte[] part = new byte[len];
            System.arraycopy(b, off, part, 0, len);
            synchronized (o) {
                wsWriteFrame(o, part, true);
            }
        }

        @Override
        public void flush() throws IOException {
            synchronized (o) {
                o.flush();
            }
        }

        @Override
        public void close() throws IOException {
            o.close();
        }
    }

    // ==================== 通用工具 ====================

    /** 带内部缓冲的输入流（保留已读未用字节）。 */
    static final class BufferedInput extends InputStream {
        private final InputStream in;
        private final byte[] buf = new byte[8192];
        private int pos, end;

        BufferedInput(InputStream in) {
            this.in = in;
        }

        @Override
        public int read() throws IOException {
            if (pos >= end && !fill()) return -1;
            return buf[pos++] & 0xff;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (pos >= end && !fill()) return -1;
            int n = Math.min(len, end - pos);
            System.arraycopy(buf, pos, b, off, n);
            pos += n;
            return n;
        }

        private boolean fill() throws IOException {
            end = in.read(buf);
            pos = 0;
            return end > 0;
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }

    /** 读一行（\r\n 或 \n 结束）；EOF 且无内容返回 null。 */
    static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') bo.write(b);
            if (bo.size() > 32768) throw new IOException("行过长");
        }
        if (b == -1 && bo.size() == 0) return null;
        return new String(bo.toByteArray(), "UTF-8");
    }

    static byte[] readFully(InputStream in, int n) throws IOException {
        byte[] b = new byte[n];
        int o = 0;
        while (o < n) {
            int r = in.read(b, o, n - o);
            if (r < 0) throw new EOFException("连接被关闭");
            o += r;
        }
        return b;
    }

    static void skipFully(InputStream in, int n) throws IOException {
        while (n > 0) {
            long s = in.skip(n);
            if (s <= 0) {
                if (in.read() < 0) throw new EOFException("连接被关闭");
                n--;
            } else {
                n -= s;
            }
        }
    }

    static byte[] randomBytes(int n) {
        byte[] b = new byte[n];
        new SecureRandom().nextBytes(b);
        return b;
    }

    /** OpenSSL EVP_BytesToKey(count=1, md5)。 */
    static byte[] evpBytesToKey(byte[] password, int keyLen) {
        try {
            MessageDigest md5 = MessageDigest.getInstance("MD5");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] d = new byte[0];
            while (out.size() < keyLen) {
                md5.reset();
                md5.update(d);
                md5.update(password);
                d = md5.digest();
                out.write(d, 0, d.length);
            }
            byte[] ms = out.toByteArray();
            byte[] key = new byte[keyLen];
            System.arraycopy(ms, 0, key, 0, keyLen);
            return key;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /** RFC5869 HKDF-SHA1。 */
    static byte[] hkdfSha1(byte[] ikm, byte[] salt, byte[] info, int len) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(salt, "HmacSHA1"));
            byte[] prk = mac.doFinal(ikm);
            byte[] t = new byte[0];
            byte[] okm = new byte[len];
            int pos = 0;
            byte i = 1;
            while (pos < len) {
                mac.init(new SecretKeySpec(prk, "HmacSHA1"));
                mac.update(t);
                mac.update(info);
                mac.update(i++);
                t = mac.doFinal();
                int n = Math.min(t.length, len - pos);
                System.arraycopy(t, 0, okm, pos, n);
                pos += n;
            }
            return okm;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /** AES-GCM 用 GCMParameterSpec；ChaCha20-Poly1305 要求 IvParameterSpec。 */
    static java.security.spec.AlgorithmParameterSpec paramSpec(String alg, byte[] nonce) {
        return alg.startsWith("AES") ? new GCMParameterSpec(128, nonce)
                : new javax.crypto.spec.IvParameterSpec(nonce);
    }

    /** nonce 小端自增（与 go-shadowsocks2 increment 一致）。 */
    static void incNonce(byte[] b) {
        for (int i = 0; i < b.length; i++) {
            b[i]++;
            if (b[i] != 0) break;
        }
    }

    /** UUID 字符串 →16 字节（文本十六进制顺序）。 */
    static byte[] uuidBytes(String u) {
        String h = u.replace("-", "");
        if (h.length() != 32) throw new IllegalArgumentException("UUID 格式错误");
        byte[] b = new byte[16];
        for (int i = 0; i < 16; i++) {
            b[i] = (byte) Integer.parseInt(h.substring(i * 2, i * 2 + 2), 16);
        }
        return b;
    }

    /** ATYP + 地址（IPv4/域名/IPv6）。 */
    private static void writeAddrBody(ByteArrayOutputStream o, String host) throws IOException {
        byte[] ip = ipv4(host);
        if (ip != null) {
            o.write(1);
            o.write(ip, 0, 4);
        } else if (host.indexOf(':') >= 0) {
            byte[] raw = InetAddress.getByName(host).getAddress();
            if (raw.length == 16) {
                o.write(4);
                o.write(raw, 0, 16);
            } else {
                writeDomain(o, host);
            }
        } else {
            writeDomain(o, host);
        }
    }

    /** ATYP + 地址 + 端口（Shadowsocks 请求头用）。 */
    private static void writeAddr(ByteArrayOutputStream o, String host, int port) throws IOException {
        writeAddrBody(o, host);
        o.write((port >> 8) & 0xff);
        o.write(port & 0xff);
    }

    private static void writeDomain(ByteArrayOutputStream o, String host) throws IOException {
        byte[] d = host.getBytes("UTF-8");
        if (d.length > 255) throw new IOException("域名过长");
        o.write(2);
        o.write(d.length);
        o.write(d, 0, d.length);
    }

    private static byte[] ipv4(String host) {
        String[] p = host.split("\\.");
        if (p.length != 4) return null;
        byte[] b = new byte[4];
        try {
            for (int i = 0; i < 4; i++) {
                int v = Integer.parseInt(p[i]);
                if (v < 0 || v > 255 || (p[i].length() > 1 && p[i].charAt(0) == '0')) return null;
                b[i] = (byte) v;
            }
            return b;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] r = new byte[a.length + b.length];
        System.arraycopy(a, 0, r, 0, a.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
    }
}
