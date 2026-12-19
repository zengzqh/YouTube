package com.lite.tube;

import android.content.Context;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/** 导入代理链接（vless://、ss://、socks5://、http://）或订阅地址（返回内容为 base64 / 明文的节点列表）。需在子线程调用。 */
public final class Importer {
    private Importer() {
    }

    public static String run(Context ctx, String text) {
        Prefs p = new Prefs(ctx);
        List<String> links = new ArrayList<>();
        String sub = null, err = null;
        for (String line : text.trim().split("[\\r\\n]+")) {
            line = line.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("http://") || line.startsWith("https://")) {
                // 无路径的 host:port 视为代理节点，否则当订阅地址抓取
                if (ProxyNode.parse(line) != null) {
                    links.add(line);
                    continue;
                }
                try {
                    links.addAll(extract(fetch(line)));
                    sub = line;
                } catch (Exception e) {
                    err = "订阅获取失败：" + e.getMessage();
                }
            } else {
                links.addAll(extract(line));
            }
        }
        if (links.isEmpty()) return err != null ? err : "未识别到代理节点";
        int added = p.addNodes(links);
        if (sub != null) p.setSub(sub);
        return "导入成功：新增 " + added + " 个，共识别 " + links.size() + " 个节点";
    }

    static List<String> extract(String text) {
        List<String> r = pick(text);
        if (r.isEmpty()) {
            String d = b64(text);
            if (d != null) r = pick(d);
        }
        return r;
    }

    private static final String[] SCHEMES = {"vless://", "ss://", "socks5h://", "socks5://", "socks://", "http://"};

    private static List<String> pick(String text) {
        List<String> r = new ArrayList<>();
        for (String l : text.split("[\\r\\n]+")) {
            l = l.trim();
            if (l.isEmpty() || l.startsWith("#")) continue;
            int best = -1;
            for (String s : SCHEMES) {
                int i = l.indexOf(s);
                if (i >= 0 && (best < 0 || i < best)) best = i;
            }
            if (best < 0) continue;
            String s = l.substring(best).trim();
            if (ProxyNode.parse(s) != null) r.add(s);
        }
        return r;
    }

    private static String b64(String s) {
        s = s.trim().replaceAll("\\s+", "");
        while (s.length() % 4 != 0) s += "=";
        for (int flag : new int[]{Base64.DEFAULT, Base64.URL_SAFE}) {
            try {
                return new String(Base64.decode(s, flag), "UTF-8");
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private static String fetch(String url) throws Exception {
        Proxy px = ProxyEngine.isRunning()
                ? new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", ProxyEngine.PORT))
                : Proxy.NO_PROXY;
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection(px);
        c.setConnectTimeout(12000);
        c.setReadTimeout(12000);
        c.setRequestProperty("User-Agent", "LiteTube/1.0");
        try {
            InputStream in = c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[4096];
            int n, total = 0;
            while ((n = in.read(b)) > 0 && total < (2 << 20)) {
                bo.write(b, 0, n);
                total += n;
            }
            return bo.toString("UTF-8");
        } finally {
            c.disconnect();
        }
    }
}
