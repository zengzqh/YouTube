package com.lite.tube;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;

/**
 * 纯 Java 代理核心自测（不依赖 Android）：
 *   1) 链接解析 / 不支持类型提示
 *   2) 端到端：本地 HTTP 代理 → 各类上游（socks5/http/ss/vless tcp|ws×plain|tls）→ echo
 * 任一失败以非0退出码结束，供 CI阻断构建。
 */
public final class SelfTest {
    static int failed = 0;
    static final java.util.List<String> failedNames = new java.util.ArrayList<String>();
    private static final String UUID = "12345678-1234-1234-1234-123456789abc";

    private static java.io.ByteArrayOutputStream diagBuf = new java.io.ByteArrayOutputStream();

    /** 把日志里与失败相关的行合成一行输出（绕过注解条数限制）。 */
    private static void dumpDiag() {
        try {
            String all = new String(diagBuf.toByteArray(), "UTF-8");
            StringBuilder sb = new StringBuilder();
            for (String line : all.split("\\r?\\n")) {
                if (line.matches(".*(FAIL |Exception|Error|错误|at com\\.lite|Caused by|\\[proxy\\]|\\[mock|SELFTEST|节点=|E2E .*node=).*")) {
                    if (sb.length() > 0) sb.append(" ⏎ ");
                    sb.append(line.trim());
                }
            }
            String out = sb.toString();
            if (out.length() > 60000) out = out.substring(out.length() - 60000);
            System.out.println("DIAG " + out);
        } catch (Exception ignored) {
        }
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < b.length && i < 40; i++) sb.append(String.format("%02x", b[i]));
        return sb.toString();
    }

    public static void main(String[] args) throws Exception {
        // 诊断回放：tee stdout/stderr
        final java.io.PrintStream origOut = System.out;
        final java.io.PrintStream origErr = System.err;
        System.setOut(new java.io.PrintStream(new java.io.OutputStream() {
            @Override
            public void write(int b) throws java.io.IOException {
                diagBuf.write(b);
                origOut.write(b);
            }

            @Override
            public void write(byte[] b, int off, int len) throws java.io.IOException {
                diagBuf.write(b, off, len);
                origOut.write(b, off, len);
            }
        }, true));
        System.setErr(new java.io.PrintStream(new java.io.OutputStream() {
            @Override
            public void write(int b) throws java.io.IOException {
                diagBuf.write(b);
                origErr.write(b);
            }

            @Override
            public void write(byte[] b, int off, int len) throws java.io.IOException {
                diagBuf.write(b, off, len);
                origErr.write(b, off, len);
            }
        }, true));
        try {
            runAll();
        } catch (Throwable t) {
            t.printStackTrace(System.out);
            System.out.println("SELFTEST CRASHED");
            dumpDiag();
            printFailed();
            System.exit(1);
        }
        if (failed > 0) {
            dumpDiag();
            printFailed();
            System.exit(1);
        }
        System.out.println("SELFTEST OK");
    }

    private static void runAll() throws Exception {
        testParse();

        Mocks.Echo echo = new Mocks.Echo();
        Mocks.Origin origin = new Mocks.Origin();
        Mocks.Socks5 s5 = null, s5a = null;
        Mocks.HttpProxy hp = null;
        Mocks.Ss ss128 = null, ss256 = null, sscc = null;
        Mocks.Vless vPlain = null, vTls = null, vWs = null;
        LocalHttpProxy px = null;
        try {
            s5 = new Mocks.Socks5(false, null, null);
            e2e("socks5-noauth", ProxyNode.parse("socks5://127.0.0.1:" + s5.port() + "#t"), echo);

            s5a = new Mocks.Socks5(true, "alice", "s3cret");
            e2e("socks5-auth", ProxyNode.parse("socks5://alice:s3cret@127.0.0.1:" + s5a.port() + "#t"), echo);

            hp = new Mocks.HttpProxy();
            e2e("http-connect", ProxyNode.parse("http://127.0.0.1:" + hp.port() + "#t"), echo);

            ss128 = new Mocks.Ss("aes-128-gcm", "pw128");
            e2e("ss-aes-128-gcm", ProxyNode.parse("ss://"
                    + B64.encode("aes-128-gcm:pw128".getBytes("UTF-8"))
                    + "@127.0.0.1:" + ss128.port() + "#t"), echo);

            ss256 = new Mocks.Ss("aes-256-gcm", "pw256");
            e2e("ss-aes-256-gcm", ProxyNode.parse("ss://"
                    + B64.encode("aes-256-gcm:pw256".getBytes("UTF-8"))
                    + "@127.0.0.1:" + ss256.port() + "#t"), echo);

            boolean chachaOk;
            try {
                javax.crypto.Cipher.getInstance("ChaCha20-Poly1305");
                chachaOk = true;
            } catch (Exception e) {
                chachaOk = false;
                System.out.println("环境不支持 ChaCha20-Poly1305，跳过 chacha 用例: " + e);
            }
            if (chachaOk) {
                sscc = new Mocks.Ss("chacha20-ietf-poly1305", "pwcc");
                e2e("ss-chacha20", ProxyNode.parse("ss://"
                        + B64.encode("chacha20-ietf-poly1305:pwcc".getBytes("UTF-8"))
                        + "@127.0.0.1:" + sscc.port() + "#t"), echo);
            }

            vPlain = new Mocks.Vless(false, false);
            e2e("vless-tcp-plain", ProxyNode.parse("vless://" + UUID
                    + "@127.0.0.1:" + vPlain.port() + "?security=none&type=tcp#t"), echo);

            vTls = new Mocks.Vless(true, false);
            e2e("vless-tcp-tls", ProxyNode.parse("vless://" + UUID
                    + "@127.0.0.1:" + vTls.port() + "?security=tls&allowInsecure=1&sni=localhost&type=tcp#t"), echo);

            vWs = new Mocks.Vless(true, true);
            e2e("vless-ws-tls", ProxyNode.parse("vless://" + UUID
                    + "@127.0.0.1:" + vWs.port()
                    + "?security=tls&allowInsecure=1&sni=localhost&type=ws&path=/ws#t"), echo);

            // 绝对 URI GET（走 socks5 上游 → HTTP 源站）
            try {
                px = new LocalHttpProxy(ProxyNode.parse("socks5://127.0.0.1:" + s5.port() + "#t"), 0);
                px.start();
                String resp = httpGet(px.port(), "http://127.0.0.1:" + origin.port() + "/path");
                check(resp.contains("OK-origin"), "absolute-uri-get", "resp=" + resp.replace('\n', ' '));
            } catch (Throwable t) {
                check(false, "absolute-uri-get", String.valueOf(t));
            } finally {
                if (px != null) px.stop();
            }
        } finally {
            if (px != null) px.stop();
            if (vWs != null) vWs.stop();
            if (vTls != null) vTls.stop();
            if (vPlain != null) vPlain.stop();
            if (sscc != null) sscc.stop();
            if (ss256 != null) ss256.stop();
            if (ss128 != null) ss128.stop();
            if (hp != null) hp.stop();
            if (s5a != null) s5a.stop();
            if (s5 != null) s5.stop();
            origin.stop();
            echo.stop();
        }

    }

    // ==================== 解析 / 不支持 ====================

    private static void testParse() {
        ProxyNode n = ProxyNode.parse("vless://" + UUID + "@1.2.3.4:443?security=tls&type=ws"
                + "&path=/ws&sni=cdn.example.com#MyNode");
        check(n != null && n.kind == ProxyNode.Kind.VLESS && "1.2.3.4".equals(n.host) && n.port == 443
                && "MyNode".equals(n.name) && "/ws".equals(n.q("path", "")), "parse-vless",
                n == null ? "null" : (n.host + ":" + n.port + " " + n.name));
        check("MyNode".equals(ProxyNode.label("vless://" + UUID + "@1.2.3.4:443#MyNode")), "label-vless", "");
        check("(无效节点)".equals(ProxyNode.label("junk")), "label-invalid", "");

        ProxyNode r = ProxyNode.parse("vless://" + UUID + "@1.2.3.4:443?security=reality#r");
        check(r != null && r.unsupported() != null && r.unsupported().contains("REALITY"), "unsupported-reality",
                r == null ? "null" : String.valueOf(r.unsupported()));
        ProxyNode g = ProxyNode.parse("vless://" + UUID + "@1.2.3.4:443?security=tls&type=grpc#r");
        check(g != null && g.unsupported() != null, "unsupported-grpc", g == null ? "null" : "no msg");
        ProxyNode w = ProxyNode.parse("vless://" + UUID + "@1.2.3.4:443?security=tls&type=ws#r");
        check(w != null && w.unsupported() == null, "support-ws-tls", w == null ? "null" : "unexpected msg");

        ProxyNode s = ProxyNode.parse("ss://" + B64.encode("aes-128-gcm:pass123".getBytes())
                + "@10.0.0.1:8388#ss1");
        check(s != null && s.kind == ProxyNode.Kind.SS && "aes-128-gcm".equals(s.method)
                && "pass123".equals(s.password) && "ss1".equals(s.name), "parse-ss-sip002",
                s == null ? "null" : (s.method + "/" + s.password));
        ProxyNode sl = ProxyNode.parse("ss://" + B64.encode("aes-256-gcm:pw@10.0.0.2:8389".getBytes()) + "#ss2");
        check(sl != null && sl.kind == ProxyNode.Kind.SS && "10.0.0.2".equals(sl.host) && sl.port == 8389
                && "pw".equals(sl.password), "parse-ss-legacy", sl == null ? "null" : sl.host + ":" + sl.port);
        ProxyNode sr = ProxyNode.parse("ss://" + B64.encode("rc4-md5:x@10.0.0.3:8388".getBytes()) + "#x");
        check(sr != null && sr.unsupported() != null, "unsupported-ss-rc4", sr == null ? "null" : "no msg");

        ProxyNode k = ProxyNode.parse("socks5://alice:s3cret@1.1.1.1:1080#k");
        check(k != null && k.kind == ProxyNode.Kind.SOCKS5 && "alice".equals(k.user)
                && "s3cret".equals(k.pass) && k.port == 1080, "parse-socks5", k == null ? "null" : k.user);

        ProxyNode hn = ProxyNode.parse("http://1.1.1.1:8080");
        check(hn != null && hn.kind == ProxyNode.Kind.HTTP && hn.port == 8080, "parse-http-node",
                hn == null ? "null" : hn.host);
        check(ProxyNode.parse("http://example.com/sub?token=x") == null, "http-path-is-sub", "parsed as node");
        check(ProxyNode.parse("https://example.com/sub") == null, "https-is-sub", "parsed as node");
        check(ProxyNode.parse("vless://bad") == null, "parse-invalid", "not null");

        byte[] rt = B64.decode(B64.encode("hello 高清123".getBytes()));
        check(rt != null && "hello 高清123".equals(new String(rt)), "b64-roundtrip", rt == null ? "null" : new String(rt));
        byte[] us = B64.decode("aGVsbG8td29ybGQ"); // url-safe、无 padding（"hello-world"）
        check(us != null && "hello-world".equals(new String(us)), "b64-urlsafe", us == null ? "null" : new String(us));
    }

    // ==================== 端到端 ====================

    private static void e2e(String name, ProxyNode node, Mocks.Echo echo) {
        LocalHttpProxy px = null;
        try {
            if (node == null) throw new IOException("节点解析失败");
            String bad = node.unsupported();
            if (bad != null) throw new IOException("被判为不支持: " + bad);
            System.out.println("E2E " + name + " node=" + node.kind + " " + node.host + ":" + node.port);
            px = new LocalHttpProxy(node, 0);
            px.start();
            String payload = "ping-" + name;
            String got = connectEcho(px.port(), echo.port(), payload);
            check(payload.equals(got), name, payload.equals(got) ? "" : "want=" + payload + " gotHex="
                    + hex(got.getBytes("UTF-8")));
        } catch (Throwable t) {
            check(false, name, String.valueOf(t));
        } finally {
            if (px != null) px.stop();
        }
    }

    /** 经本地代理 CONNECT 到 echo，回显比对。 */
    private static String connectEcho(int proxyPort, int targetPort, String payload) throws IOException {
        Socket s = new Socket("127.0.0.1", proxyPort);
        try {
            s.setSoTimeout(8000);
            OutputStream o = s.getOutputStream();
            String ct = "CONNECT 127.0.0.1:" + targetPort + " HTTP/1.1\r\nHost: 127.0.0.1:"
                    + targetPort + "\r\n\r\n";
            o.write(ct.getBytes("UTF-8"));
            o.flush();
            Upstream.BufferedInput bi = new Upstream.BufferedInput(s.getInputStream());
            String status = Upstream.readLine(bi);
            if (status == null || !status.contains("200")) {
                throw new IOException("代理状态行: " + status);
            }
            String l;
            while ((l = Upstream.readLine(bi)) != null && !l.isEmpty()) {
                // 跳过应答头
            }
            byte[] pl = payload.getBytes("UTF-8");
            o.write(pl);
            o.flush();
            byte[] resp = Upstream.readFully(bi, pl.length);
            return new String(resp, "UTF-8");
        } finally {
            Mocks.close(s);
        }
    }

    /** 经本地代理发绝对 URI GET，返回完整响应文本。 */
    private static String httpGet(int proxyPort, String url) throws IOException {
        Socket s = new Socket("127.0.0.1", proxyPort);
        try {
            s.setSoTimeout(8000);
            OutputStream o = s.getOutputStream();
            String req = "GET " + url + " HTTP/1.1\r\nHost: test\r\nConnection: close\r\n\r\n";
            o.write(req.getBytes("UTF-8"));
            o.flush();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            InputStream in = s.getInputStream();
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return bo.toString("UTF-8");
        } finally {
            Mocks.close(s);
        }
    }

    private static void printFailed() {
        StringBuilder sb = new StringBuilder();
        for (String f : failedNames) sb.append(" | ").append(f);
        System.out.println("SELFTEST FAILED(" + failed + "):" + sb);
    }

    private static void check(boolean ok, String name, String detail) {
        if (ok) {
            System.out.println("PASS " + name);
        } else {
            failed++;
            failedNames.add(name + "=[" + detail + "]");
            System.out.println("FAIL " + name + " — " + detail);
        }
    }
}
