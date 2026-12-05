package com.lite.tube;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.URLDecoder;
import java.util.HashMap;
import java.util.Map;

/** 解析 vless:// 分享链接，并生成 Xray 配置（只开一个本地 HTTP 入站）。 */
public final class VlessParser {

    public static final class Node {
        public String name = "", uuid = "", host = "";
        public int port = 443;
        public Map<String, String> q = new HashMap<>();

        public String q(String k, String def) {
            String v = q.get(k);
            return (v == null || v.isEmpty()) ? def : v;
        }
    }

    public static Node parse(String link) {
        try {
            link = link.trim();
            if (!link.startsWith("vless://")) return null;
            String rest = link.substring(8);
            Node n = new Node();
            int h = rest.indexOf('#');
            if (h >= 0) {
                n.name = URLDecoder.decode(rest.substring(h + 1), "UTF-8");
                rest = rest.substring(0, h);
            }
            int qi = rest.indexOf('?');
            if (qi >= 0) {
                for (String kv : rest.substring(qi + 1).split("&")) {
                    int e = kv.indexOf('=');
                    if (e > 0) n.q.put(kv.substring(0, e), URLDecoder.decode(kv.substring(e + 1), "UTF-8"));
                }
                rest = rest.substring(0, qi);
            }
            int at = rest.lastIndexOf('@');
            if (at < 0) return null;
            n.uuid = rest.substring(0, at);
            String hp = rest.substring(at + 1);
            if (hp.endsWith("/")) hp = hp.substring(0, hp.length() - 1);
            if (hp.startsWith("[")) {
                int rb = hp.indexOf(']');
                n.host = hp.substring(1, rb);
                n.port = Integer.parseInt(hp.substring(rb + 2));
            } else {
                int c = hp.lastIndexOf(':');
                n.host = hp.substring(0, c);
                n.port = Integer.parseInt(hp.substring(c + 1));
            }
            if (n.uuid.isEmpty() || n.host.isEmpty()) return null;
            return n;
        } catch (Exception e) {
            return null;
        }
    }

    public static String label(String link) {
        Node n = parse(link);
        if (n == null) return "(无效节点)";
        if (!n.name.isEmpty()) return n.name;
        return n.host + ":" + n.port;
    }

    /** 先在 App 里解析好服务器 IP，避免 Go 内核在 Android 上读不到 /etc/resolv.conf。 */
    public static String resolve(String host) {
        try {
            InetAddress[] all = InetAddress.getAllByName(host);
            for (InetAddress a : all) if (a instanceof Inet4Address) return a.getHostAddress();
            return all[0].getHostAddress();
        } catch (Exception e) {
            return host;
        }
    }

    private static JSONArray arr(String csv) {
        JSONArray a = new JSONArray();
        for (String s : csv.split(",")) if (!s.trim().isEmpty()) a.put(s.trim());
        return a;
    }

    public static String config(Node n, String ip, int localPort) throws Exception {
        String type = n.q("type", "tcp");
        String sec = n.q("security", "none");
        String sni = n.q("sni", n.q("host", n.host));
        String hostHdr = n.q("host", sni);
        String path = n.q("path", "/");

        JSONObject user = new JSONObject().put("id", n.uuid).put("encryption", n.q("encryption", "none"));
        String flow = n.q("flow", "");
        if (!flow.isEmpty()) user.put("flow", flow);
        JSONObject server = new JSONObject().put("address", ip).put("port", n.port)
                .put("users", new JSONArray().put(user));

        JSONObject ss = new JSONObject().put("network", type).put("security", sec);

        if ("tls".equals(sec)) {
            JSONObject t = new JSONObject().put("serverName", sni).put("fingerprint", n.q("fp", "chrome"));
            String alpn = n.q("alpn", "");
            if (!alpn.isEmpty()) t.put("alpn", arr(alpn));
            if ("1".equals(n.q("allowInsecure", "0"))) t.put("allowInsecure", true);
            ss.put("tlsSettings", t);
        } else if ("reality".equals(sec)) {
            ss.put("realitySettings", new JSONObject()
                    .put("serverName", sni)
                    .put("fingerprint", n.q("fp", "chrome"))
                    .put("publicKey", n.q("pbk", ""))
                    .put("shortId", n.q("sid", ""))
                    .put("spiderX", n.q("spx", "")));
        }

        switch (type) {
            case "ws":
                ss.put("wsSettings", new JSONObject().put("path", path)
                        .put("headers", new JSONObject().put("Host", hostHdr)));
                break;
            case "grpc":
                ss.put("grpcSettings", new JSONObject().put("serviceName", n.q("serviceName", ""))
                        .put("multiMode", "multi".equals(n.q("mode", ""))));
                break;
            case "httpupgrade":
                ss.put("httpupgradeSettings", new JSONObject().put("path", path).put("host", hostHdr));
                break;
            case "xhttp":
            case "splithttp":
                ss.put("xhttpSettings", new JSONObject().put("path", path).put("host", hostHdr)
                        .put("mode", n.q("mode", "auto")));
                break;
            case "h2":
                ss.put("httpSettings", new JSONObject().put("path", path).put("host", arr(hostHdr)));
                break;
            case "tcp":
                if ("http".equals(n.q("headerType", "none"))) {
                    ss.put("tcpSettings", new JSONObject().put("header", new JSONObject()
                            .put("type", "http")
                            .put("request", new JSONObject()
                                    .put("path", arr(path))
                                    .put("headers", new JSONObject().put("Host", arr(hostHdr))))));
                }
                break;
            default:
                break;
        }

        JSONObject out = new JSONObject().put("tag", "proxy").put("protocol", "vless")
                .put("settings", new JSONObject().put("vnext", new JSONArray().put(server)))
                .put("streamSettings", ss);
        JSONObject direct = new JSONObject().put("tag", "direct").put("protocol", "freedom");
        JSONObject in = new JSONObject().put("tag", "in").put("listen", "127.0.0.1")
                .put("port", localPort).put("protocol", "http").put("settings", new JSONObject());

        return new JSONObject()
                .put("log", new JSONObject().put("loglevel", "none"))
                .put("inbounds", new JSONArray().put(in))
                .put("outbounds", new JSONArray().put(out).put(direct))
                .toString();
    }
}
