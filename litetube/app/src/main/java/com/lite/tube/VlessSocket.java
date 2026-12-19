package com.lite.tube;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.EOFException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PushbackInputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * 纯 Java 的 VLESS 客户端（替代 Xray-core，零原生依赖，约 10 KB 代码）。
 *
 * 一条连接 = TCP →（可选 TLS）→（可选 WebSocket）→ 写 VLESS 请求头 → 透明字节流。
 * 支持：传输 tcp（含 headerType=http 伪装）/ ws；安全层 none / tls。
 */
final class VlessSocket {
    private static final int TIMEOUT = 12000;
    private static final byte[] EMPTY = new byte[0];
    private static final char[] B64 =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();

    /** 一条已经握手完成、可以直接收发目标流量的连接。 */
    static final class Conn implements Closeable {
        final Socket socket;
        private final InputStream in;
        private final OutputStream out;

        Conn(Socket socket, InputStream in, OutputStream out) {
            this.socket = socket;
            this.in = in;
            this.out = out;
        }

        InputStream in() {
            return in;
        }

        OutputStream out() {
            return out;
        }

        void timeout(int ms) {
            try {
                socket.setSoTimeout(ms);
            } catch (IOException ignored) {
            }
        }

        @Override
        public void close() {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    private VlessSocket() {
    }

    /**
     * 新建一条到 dstHost:dstPort 的 VLESS 连接（由服务器侧发起真正的 TCP）。
     *
     * @param n      已解析的节点
     * @param dstHost 目标主机（域名会原样交给服务器解析，避免本地 DNS 污染）
     */
    static Conn open(VlessParser.Node n, String dstHost, int dstPort) throws IOException {
        Socket raw = new Socket();
        boolean ok = false;
        try {
            raw.setTcpNoDelay(true);
            raw.setKeepAlive(true);
            raw.connect(new InetSocketAddress(n.host, n.port), TIMEOUT);
            raw.setSoTimeout(TIMEOUT);

            Socket net = n.tls() ? tls(raw, n) : raw;

            InputStream in;
            OutputStream out;
            if ("ws".equals(n.transport)) {
                Ws ws = new Ws(net, n);
                ws.handshake();
                in = ws.new In();
                out = ws.new Out();
            } else {
                in = net.getInputStream();
                out = net.getOutputStream();
            }

            if (n.httpHeader()) out.write(obfsRequest(n));
            out.write(request(n, dstHost, dstPort));
            out.flush();

            raw.setSoTimeout(0);
            Conn c = new Conn(raw, new Reply(in, n.httpHeader()), out);
            ok = true;
            return c;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("连接 VLESS 服务器失败：" + msg(e));
        } finally {
            if (!ok) closeQuietly(raw);
        }
    }

    // ---------------------------------------------------------------- TLS

    /** 建一个 TLS 上下文；trustAll=true 时不做证书校验。 */
    static SSLContext context(boolean trustAll) throws IOException {
        try {
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, trustAll ? new TrustManager[]{TRUST_ALL} : null, new SecureRandom());
            return ctx;
        } catch (Exception e) {
            throw new IOException("TLS 初始化失败：" + msg(e));
        }
    }

    private static Socket tls(Socket raw, VlessParser.Node n) throws IOException {
        String sni = n.serverName();
        try {
            SSLContext ctx = context(n.allowInsecure);
            SSLSocket s = (SSLSocket) ctx.getSocketFactory().createSocket(raw, sni, n.port, true);
            s.setSoTimeout(TIMEOUT);
            s.startHandshake();
            return s;
        } catch (IOException e) {
            throw new IOException("TLS 握手失败（" + sni + "）：" + msg(e));
        } catch (Exception e) {
            throw new IOException("TLS 初始化失败：" + msg(e));
        }
    }

    private static final X509TrustManager TRUST_ALL = new X509TrustManager() {
        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    };

    // -------------------------------------------------------- VLESS 协议头

    /**
     * 请求头：版本(1) + UUID(16) + 附加长度(1) + 命令(1) + 端口(2) + 地址类型(1) + 地址。
     */
    private static byte[] request(VlessParser.Node n, String host, int port) throws IOException {
        byte[] addr;
        int atyp;
        if (isIPv4(host)) {
            addr = ipv4(host);
            atyp = 1;
        } else if (host.indexOf(':') >= 0) {
            String h = host.startsWith("[") ? host.substring(1, host.indexOf(']')) : host;
            addr = InetAddress.getByName(h).getAddress();
            atyp = 3;
        } else {
            addr = host.getBytes("UTF-8");
            atyp = 2;
        }
        if (addr.length > 255) throw new IOException("目标域名过长");

        ByteArrayOutputStream b = new ByteArrayOutputStream(24 + addr.length);
        b.write(0);                     // 版本
        b.write(n.uuidBytes());         // UUID
        b.write(0);                     // 附加信息长度
        b.write(1);                     // 命令：TCP
        b.write((port >>> 8) & 0xff);   // 端口
        b.write(port & 0xff);
        b.write(atyp);                  // 地址类型
        b.write(addr);
        return b.toByteArray();
    }

    /** TCP + HTTP 伪装用的假请求头。 */
    private static byte[] obfsRequest(VlessParser.Node n) throws IOException {
        String path = n.path.isEmpty() ? "/" : n.path;
        return ("GET " + path + " HTTP/1.1\r\n"
                + "Host: " + n.wsHostHdr() + "\r\n"
                + "User-Agent: Mozilla/5.0 (Windows NT 10.0; Win64; x64)\r\n"
                + "Accept: text/html,application/xhtml+xml,*/*\r\n"
                + "Accept-Language: zh-CN,zh;q=0.9\r\n"
                + "Accept-Encoding: gzip, deflate\r\n"
                + "Connection: keep-alive\r\n"
                + "Pragma: no-cache\r\n"
                + "\r\n").getBytes("UTF-8");
    }

    private static boolean isIPv4(String s) {
        String[] p = s.split("\\.");
        if (p.length != 4) return false;
        for (String x : p) {
            try {
                int v = Integer.parseInt(x);
                if (v < 0 || v > 255) return false;
            } catch (NumberFormatException e) {
                return false;
            }
        }
        return true;
    }

    private static byte[] ipv4(String s) {
        String[] p = s.split("\\.");
        byte[] b = new byte[4];
        for (int i = 0; i < 4; i++) b[i] = (byte) Integer.parseInt(p[i]);
        return b;
    }

    /** 剥掉服务器返回的 VLESS 响应头（以及 TCP+HTTP 伪装时的假响应头）。 */
    private static final class Reply extends FilterInputStream {
        private final PushbackInputStream in;
        private final boolean obfs;
        private boolean ready;

        Reply(InputStream raw, boolean obfs) {
            super(new PushbackInputStream(raw, 16));
            this.in = (PushbackInputStream) super.in;
            this.obfs = obfs;
        }

        @Override
        public int read() throws IOException {
            prepare();
            return in.read();
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            prepare();
            return in.read(b, off, len);
        }

        @Override
        public int available() throws IOException {
            return ready ? in.available() : 0;
        }

        private void prepare() throws IOException {
            if (ready) return;
            ready = true;
            if (obfs) skipHttp();
            if (in.read() < 0) throw new EOFException("VLESS 响应头缺失");
            int addon = in.read();
            if (addon < 0) throw new EOFException("VLESS 响应头缺失");
            for (int i = 0; i < addon; i++) {
                if (in.read() < 0) throw new EOFException("VLESS 响应头缺失");
            }
        }

        /** 丢弃伪装用的 HTTP 响应头（如果对端确实发了）。 */
        private void skipHttp() throws IOException {
            byte[] pre = new byte[5];
            int n = 0;
            while (n < 5) {
                int r = in.read(pre, n, 5 - n);
                if (r < 0) break;
                n += r;
            }
            boolean isHttp = n == 5 && pre[0] == 'H' && pre[1] == 'T' && pre[2] == 'T' && pre[3] == 'P' && pre[4] == '/';
            if (!isHttp) {
                if (n > 0) in.unread(pre, 0, n);
                return;
            }
            int state = 0;
            while (state < 4) {
                int c = in.read();
                if (c < 0) return;
                if (c == '\r' && (state == 0 || state == 2)) state++;
                else if (c == '\n' && (state == 1 || state == 3)) state++;
                else state = c == '\r' ? 1 : 0;
            }
        }
    }

    // ------------------------------------------------------------ WebSocket

    /** 极简 WebSocket 客户端：只做 Upgrader 握手 + 二进制帧收发。 */
    static final class Ws {
        private final InputStream in;
        private final OutputStream out;
        private final VlessParser.Node n;
        private final SecureRandom rnd = new SecureRandom();

        Ws(Socket s, VlessParser.Node n) throws IOException {
            this.in = new BufferedInputStream(s.getInputStream(), 16384);
            this.out = new BufferedOutputStream(s.getOutputStream(), 16384);
            this.n = n;
        }

        void handshake() throws IOException {
            String req = "GET " + path() + " HTTP/1.1\r\n"
                    + "Host: " + n.wsHostHdr() + "\r\n"
                    + "User-Agent: Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36\r\n"
                    + "Upgrade: websocket\r\n"
                    + "Connection: Upgrade\r\n"
                    + "Sec-WebSocket-Key: " + base64(random16()) + "\r\n"
                    + "Sec-WebSocket-Version: 13\r\n"
                    + "\r\n";
            out.write(req.getBytes("UTF-8"));
            out.flush();

            StringBuilder sb = new StringBuilder();
            int state = 0;
            while (state < 4) {
                int c = in.read();
                if (c < 0) throw new IOException("WebSocket 握手无响应");
                sb.append((char) c);
                if (c == '\r' && (state == 0 || state == 2)) state++;
                else if (c == '\n' && (state == 1 || state == 3)) state++;
                else state = c == '\r' ? 1 : 0;
                if (sb.length() > 16384) throw new IOException("WebSocket 握手响应过长");
            }
            String resp = sb.toString();
            String first = resp.split("\r\n", 2)[0];
            if (first.indexOf(" 101") < 0) throw new IOException("WebSocket 握手失败：" + first);
        }

        /** path + query，去掉 Xray 的早期数据参数 ed（本内核不使用早期数据）。 */
        private String path() {
            String p = n.path == null || n.path.isEmpty() ? "/" : n.path;
            if (!p.startsWith("/")) p = "/" + p;
            int q = p.indexOf('?');
            if (q < 0) return p;
            StringBuilder keep = new StringBuilder();
            for (String kv : p.substring(q + 1).split("&")) {
                if (kv.isEmpty() || kv.startsWith("ed=")) continue;
                if (keep.length() > 0) keep.append('&');
                keep.append(kv);
            }
            return keep.length() == 0 ? p.substring(0, q) : p.substring(0, q + 1) + keep;
        }

        void sendFrame(int opcode, byte[] data, int off, int len) throws IOException {
            synchronized (out) {
                out.write(0x80 | opcode);
                if (len < 126) {
                    out.write(0x80 | len);
                } else if (len < 65536) {
                    out.write(0x80 | 126);
                    out.write((len >>> 8) & 0xff);
                    out.write(len & 0xff);
                } else {
                    out.write(0x80 | 127);
                    for (int i = 7; i >= 0; i--) out.write((int) ((((long) len) >>> (8 * i)) & 0xff));
                }
                byte[] mask = new byte[4];
                rnd.nextBytes(mask);
                out.write(mask);
                byte[] buf = new byte[len];
                for (int i = 0; i < len; i++) buf[i] = (byte) (data[off + i] ^ mask[i & 3]);
                out.write(buf);
                out.flush();
            }
        }

        private int readByte() throws IOException {
            int c = in.read();
            if (c < 0) throw new EOFException("WebSocket 连接已关闭");
            return c;
        }

        private void readFully(byte[] b) throws IOException {
            int n = 0;
            while (n < b.length) {
                int r = in.read(b, n, b.length - n);
                if (r < 0) throw new EOFException("WebSocket 连接已关闭");
                n += r;
            }
        }

        /** 下一帧数据负载；对端关闭时返回 null。控制帧在此内部处理。 */
        byte[] nextFrame() throws IOException {
            while (true) {
                int b0 = readByte();
                int b1 = readByte();
                int op = b0 & 0x0f;
                boolean masked = (b1 & 0x80) != 0;
                long len = b1 & 0x7f;
                if (len == 126) {
                    len = (readByte() << 8) | readByte();
                } else if (len == 127) {
                    len = 0;
                    for (int i = 0; i < 8; i++) len = (len << 8) | readByte();
                }
                if (len < 0 || len > (8 << 20)) throw new IOException("WebSocket 帧过大：" + len);
                byte[] mask = null;
                if (masked) {
                    mask = new byte[4];
                    readFully(mask);
                }
                byte[] data = new byte[(int) len];
                readFully(data);
                if (mask != null) {
                    for (int i = 0; i < data.length; i++) data[i] ^= mask[i & 3];
                }
                if (op == 0x8) return null;                     // close
                if (op == 0x9) {                                // ping → pong
                    sendFrame(0xA, data, 0, data.length);
                    continue;
                }
                if (op == 0xA) continue;                        // pong
                return data;
            }
        }

        final class In extends InputStream {
            private byte[] buf = EMPTY;
            private int pos;

            @Override
            public int read() throws IOException {
                byte[] one = new byte[1];
                int n = read(one, 0, 1);
                return n < 0 ? -1 : (one[0] & 0xff);
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                if (len == 0) return 0;
                while (pos >= buf.length) {
                    byte[] f = nextFrame();
                    if (f == null) return -1;
                    buf = f;
                    pos = 0;
                }
                int n = Math.min(len, buf.length - pos);
                System.arraycopy(buf, pos, b, off, n);
                pos += n;
                return n;
            }
        }

        final class Out extends OutputStream {
            @Override
            public void write(int b) throws IOException {
                write(new byte[]{(byte) b}, 0, 1);
            }

            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                if (len > 0) sendFrame(0x2, b, off, len);
            }

            @Override
            public void flush() throws IOException {
                synchronized (out) {
                    out.flush();
                }
            }

            @Override
            public void close() throws IOException {
                try {
                    sendFrame(0x8, EMPTY, 0, 0);
                } catch (IOException ignored) {
                }
            }
        }
    }

    // ---------------------------------------------------------------- 工具

    private static byte[] random16() {
        byte[] b = new byte[16];
        new SecureRandom().nextBytes(b);
        return b;
    }

    private static String base64(byte[] d) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < d.length; i += 3) {
            int n = (d[i] & 0xff) << 16;
            boolean has2 = i + 1 < d.length;
            boolean has3 = i + 2 < d.length;
            if (has2) n |= (d[i + 1] & 0xff) << 8;
            if (has3) n |= d[i + 2] & 0xff;
            sb.append(B64[(n >>> 18) & 63]).append(B64[(n >>> 12) & 63]);
            sb.append(has2 ? B64[(n >>> 6) & 63] : '=');
            sb.append(has3 ? B64[n & 63] : '=');
        }
        return sb.toString();
    }

    private static String msg(Exception e) {
        String m = e.getMessage();
        return m == null || m.isEmpty() ? e.getClass().getSimpleName() : m;
    }

    private static void closeQuietly(Closeable c) {
        try {
            if (c != null) c.close();
        } catch (IOException ignored) {
        }
    }
}
