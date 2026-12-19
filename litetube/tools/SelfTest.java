package com.lite.tube;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * 内核自测（只在开发/CI 用，不打包进 APK，见 tools/selftest.py）。
 *
 * 用法：java -cp <classes> com.lite.tube.SelfTest <echo端口> <http端口> <https端口> <vless链接> [更多链接…]
 * 每个链接都会：起本地代理 → 用 CONNECT 连 echo 服务 → 校验回显 → 关闭代理。
 */
public final class SelfTest {

    public static void main(String[] args) throws Exception {
        if (args.length < 4) {
            System.out.println("用法: SelfTest <echo端口> <http端口> <https端口> <vless链接>…");
            System.exit(2);
        }
        int echoPort = Integer.parseInt(args[0]);
        int httpPort = Integer.parseInt(args[1]);
        int httpsPort = Integer.parseInt(args[2]);
        int fail = 0;
        for (int i = 3; i < args.length; i++) {
            String link = args[i];
            VlessParser.Node n = VlessParser.parse(link);
            String title = n == null ? link : (n.transport + "/" + n.security + " " + n.host + ":" + n.port);
            String err = JavaEngine.start(link);
            if (err != null) {
                System.out.println("[FAIL] " + title + " → " + err);
                fail++;
                continue;
            }
            try {
                String got;
                try {
                    got = echo(echoPort);
                } catch (Exception e) {
                    got = "异常 " + e;
                }
                String httpMsg;
                long t0 = System.currentTimeMillis();
                try {
                    httpMsg = http("http://127.0.0.1:" + httpPort + "/hello");
                    String chunked = http("http://127.0.0.1:" + httpPort + "/chunked");
                    if (!"通".equals(chunked)) httpMsg = "chunked " + chunked;
                    String tls = http("https://127.0.0.1:" + httpsPort + "/hello");
                    if (!"通".equals(tls)) httpMsg = "https " + tls;
                    System.out.println("        [debug] 拦截总耗时 " + (System.currentTimeMillis() - t0) + " ms");
                } catch (Exception e) {
                    httpMsg = "异常 " + e + "（拦截已耗时 " + (System.currentTimeMillis() - t0)
                            + " ms，内核最近错误：" + JavaEngine.lastError() + "）";
                }
                if ("hello-vless".equals(got) && "通".equals(httpMsg)) {
                    System.out.println("[ OK ] " + title + "（CONNECT 隧道 + 请求拦截 都通）");
                } else {
                    System.out.println("[FAIL] " + title + " → 隧道回显：" + got + "，请求拦截：" + httpMsg);
                    if (!"hello-vless".equals(got)) System.out.println("        最近错误：" + JavaEngine.lastError());
                    fail++;
                }
            } finally {
                JavaEngine.stop();
            }
        }
        if (fail > 0) {
            System.out.println(fail + " 个用例失败");
            System.exit(1);
        }
        System.out.println("全部用例通过");
    }

    /** 请求拦截模式（老 WebView 兜底）：Tunnel.get 应该拿到目标页面的完整响应。 */
    private static String http(String url) throws Exception {
        Tunnel.Relay res = null;
        System.out.println("        [debug] 拦截 " + url);
        try {
            res = Tunnel.get("GET", url, null);
            System.out.println("        [debug] 响应状态 " + res.status + "，头 " + res.headers.keySet());
            int want = 64;
            String cl = res.headers.get("Content-Length");
            if (cl != null) {
                try {
                    want = Math.min(Integer.parseInt(cl.trim()), 4096);
                } catch (NumberFormatException ignored) {
                }
            }
            byte[] buf = new byte[Math.max(want, 1)];
            int n = 0;
            int r;
            while (n < want && (r = res.body.read(buf, n, want - n)) > 0) n += r;
            String body = new String(buf, 0, n, "UTF-8");
            System.out.println("        [debug] 正文 " + n + " 字节：" + body);
            return (res.status == 200 && body.contains("hello-vless")) ? "通" : ("HTTP " + res.status + " 正文不符：" + body);
        } finally {
            if (res != null) res.close();
        }
    }

    private static String echo(int echoPort) throws Exception {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress("127.0.0.1", Tunnel.PORT), 3000);
            s.setSoTimeout(10000);
            OutputStream out = s.getOutputStream();
            InputStream in = s.getInputStream();

            out.write(("CONNECT 127.0.0.1:" + echoPort + " HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
                    .getBytes("ISO-8859-1"));
            out.flush();

            StringBuilder sb = new StringBuilder();
            int state = 0;
            while (state < 4) {
                int c = in.read();
                if (c < 0) throw new Exception("本地代理没有响应");
                sb.append((char) c);
                if (c == '\r' && (state == 0 || state == 2)) state++;
                else if (c == '\n' && (state == 1 || state == 3)) state++;
                else state = c == '\r' ? 1 : 0;
            }
            String head = sb.toString();
            if (head.indexOf(" 200") < 0) throw new Exception("CONNECT 被拒绝：" + head.split("\r\n")[0]);

            byte[] msg = "hello-vless".getBytes("UTF-8");
            out.write(msg);
            out.flush();

            byte[] back = new byte[msg.length];
            int n = 0;
            while (n < back.length) {
                int r = in.read(back, n, back.length - n);
                if (r < 0) break;
                n += r;
            }
            return new String(back, 0, n, "UTF-8");
        } finally {
            s.close();
        }
    }
}
