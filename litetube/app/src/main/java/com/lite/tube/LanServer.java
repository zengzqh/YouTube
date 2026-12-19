package com.lite.tube;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.util.Collections;

/**
 * 电视上临时开的小型 HTTP 服务：手机扫码后打开网页，粘贴 vless 链接或订阅地址并提交。
 * 带一次性 token，退出“添加代理”页面即关闭。
 */
public final class LanServer {
    public interface Handler {
        String onText(String text);
    }

    private ServerSocket ss;
    private volatile boolean running;
    private final String token;
    private final Handler handler;

    public LanServer(String token, Handler h) {
        this.token = token;
        this.handler = h;
    }

    public int start() throws IOException {
        try {
            ss = new ServerSocket(8686);
        } catch (IOException e) {
            ss = new ServerSocket(0);
        }
        running = true;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                loop();
            }
        });
        t.setDaemon(true);
        t.start();
        return ss.getLocalPort();
    }

    public void stop() {
        running = false;
        try {
            if (ss != null) ss.close();
        } catch (IOException ignored) {
        }
    }

    private void loop() {
        while (running) {
            try {
                Socket s = ss.accept();
                s.setSoTimeout(5000);
                try {
                    handle(s);
                } catch (Exception ignored) {
                } finally {
                    s.close();
                }
            } catch (IOException e) {
                if (!running) break;
            }
        }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') b.write(c);
        }
        return b.toString("UTF-8");
    }

    private void handle(Socket s) throws Exception {
        InputStream in = s.getInputStream();
        String req = readLine(in);
        String[] parts = req.split(" ");
        if (parts.length < 2) return;
        int len = 0;
        String h;
        while (!(h = readLine(in)).isEmpty()) {
            if (h.toLowerCase().startsWith("content-length:")) len = Integer.parseInt(h.substring(15).trim());
        }
        len = Math.min(len, 1 << 20);
        byte[] body = new byte[len];
        int off = 0;
        while (off < len) {
            int n = in.read(body, off, len - off);
            if (n < 0) break;
            off += n;
        }

        boolean ok = parts[1].contains("k=" + token);
        String html;
        int code = 200;
        if (!ok) {
            code = 403;
            html = page("无权访问", "请重新扫描电视上的二维码。", false);
        } else if (parts[0].equals("POST")) {
            String text = "";
            for (String kv : new String(body, 0, off, "UTF-8").split("&")) {
                if (kv.startsWith("t=")) text = URLDecoder.decode(kv.substring(2), "UTF-8");
            }
            String msg = text.trim().isEmpty() ? "内容为空" : handler.onText(text);
            html = page(msg, "", true);
        } else {
            html = page("", "", true);
        }
        byte[] out = html.getBytes("UTF-8");
        OutputStream os = s.getOutputStream();
        os.write(("HTTP/1.1 " + code + " OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: "
                + out.length + "\r\nConnection: close\r\n\r\n").getBytes("UTF-8"));
        os.write(out);
        os.flush();
    }

    private String page(String msg, String note, boolean form) {
        StringBuilder sb = new StringBuilder();
        sb.append("<!doctype html><html><head><meta charset=utf-8>")
                .append("<meta name=viewport content='width=device-width,initial-scale=1'>")
                .append("<title>LiteTube</title></head>")
                .append("<body style='font-family:sans-serif;background:#111;color:#eee;padding:16px'>")
                .append("<h2 style='color:#ff4e45'>LiteTube 添加代理</h2>");
        if (!msg.isEmpty()) {
            sb.append("<p style='padding:10px;background:#222;border-radius:8px'>")
                    .append(msg.replace("<", "&lt;").replace(">", "&gt;")).append("</p>");
        }
        if (!note.isEmpty()) sb.append("<p>").append(note).append("</p>");
        if (form) {
            sb.append("<form method=post action='/add?k=").append(token).append("'>")
                    .append("<p>粘贴 <b>vless:// / ss:// / socks5://</b> 链接（可多行），或订阅地址 https://…</p>")
                    .append("<textarea name=t rows=8 style='width:100%;box-sizing:border-box;")
                    .append("background:#222;color:#fff;border:1px solid #444;border-radius:8px;padding:8px'></textarea>")
                    .append("<p><button style='width:100%;padding:14px;font-size:18px;border:0;border-radius:8px;")
                    .append("background:#e62117;color:#fff'>发送到电视</button></p></form>");
        }
        return sb.append("</body></html>").toString();
    }

    /** 优先取 wlan / 有线网卡的 IPv4 地址。 */
    public static String localIp() {
        String fallback = null;
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                        String n = ni.getName();
                        if (n.startsWith("wlan") || n.startsWith("eth") || n.startsWith("ap")) {
                            return a.getHostAddress();
                        }
                        if (fallback == null) fallback = a.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return fallback;
    }
}
