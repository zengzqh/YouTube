package com.lite.tube;

import java.util.ArrayList;
import java.util.List;

/**
 * vless:// → Xray 配置（只开一个本地 HTTP 入站，出站就一条 vless + 直连）。
 * 支持：tcp（含 headerType=http）/ ws / grpc / httpupgrade / xhttp / h2，安全层 tls / reality / none。
 *
 * 这里不用 org.json：手写一个极小的 JSON 拼装器，好处是纯 JDK 就能编译，
 * CI 里可以直接 javac 出来验证配置（不依赖 Android 运行时）。
 */
final class XrayConfig {

    private XrayConfig() {
    }

    static String build(VlessParser.Node n, String address, int localPort) {
        String type = n.transport == null || n.transport.isEmpty() ? "tcp" : n.transport;
        String sec = n.security == null || n.security.isEmpty() ? "none" : n.security;
        String sni = n.serverName();
        String hostHdr = n.wsHostHdr();
        String path = n.path == null || n.path.isEmpty() ? "/" : n.path;

        J user = J.obj().put("id", n.uuid).put("encryption", n.q("encryption", "none"))
                .put("flow", emptyToNull(n.q("flow", "")));
        J server = J.obj().put("address", address).put("port", n.port).put("users", J.arr().add(user));
        J ss = J.obj().put("network", type).put("security", sec);

        if ("tls".equals(sec)) {
            J t = J.obj().put("serverName", sni).put("fingerprint", n.q("fp", "chrome"));
            String alpn = n.q("alpn", "");
            if (!alpn.isEmpty()) t.put("alpn", csv(alpn));
            t.put("allowInsecure", n.allowInsecure ? Boolean.TRUE : null);
            ss.put("tlsSettings", t);
        } else if ("reality".equals(sec)) {
            ss.put("realitySettings", J.obj()
                    .put("serverName", sni)
                    .put("fingerprint", n.q("fp", "chrome"))
                    .put("publicKey", n.q("pbk", ""))
                    .put("shortId", n.q("sid", ""))
                    .put("spiderX", n.q("spx", "")));
        }

        switch (type) {
            case "ws":
                ss.put("wsSettings", J.obj().put("path", path)
                        .put("headers", J.obj().put("Host", hostHdr)));
                break;
            case "grpc":
                ss.put("grpcSettings", J.obj().put("serviceName", n.q("serviceName", ""))
                        .put("multiMode", "multi".equals(n.q("mode", "")) ? Boolean.TRUE : null));
                break;
            case "httpupgrade":
                ss.put("httpupgradeSettings", J.obj().put("path", path).put("host", hostHdr));
                break;
            case "xhttp":
            case "splithttp":
                ss.put("xhttpSettings", J.obj().put("path", path).put("host", hostHdr)
                        .put("mode", n.q("mode", "auto")));
                break;
            case "h2":
                ss.put("httpSettings", J.obj().put("path", path).put("host", csv(hostHdr)));
                break;
            case "tcp":
                if (n.httpHeader()) {
                    ss.put("tcpSettings", J.obj().put("header", J.obj()
                            .put("type", "http")
                            .put("request", J.obj()
                                    .put("path", csv(path))
                                    .put("headers", J.obj().put("Host", csv(hostHdr))))));
                }
                break;
            default:
                break;
        }

        J out = J.obj().put("tag", "proxy").put("protocol", "vless")
                .put("settings", J.obj().put("vnext", J.arr().add(server)))
                .put("streamSettings", ss);
        J direct = J.obj().put("tag", "direct").put("protocol", "freedom");
        J in = J.obj().put("tag", "in").put("listen", "127.0.0.1")
                .put("port", localPort).put("protocol", "http")
                .put("settings", J.obj().put("timeout", 300));

        return J.obj()
                .put("log", J.obj().put("loglevel", "none"))
                .put("inbounds", J.arr().add(in))
                .put("outbounds", J.arr().add(out).add(direct))
                .toString();
    }

    private static String emptyToNull(String s) {
        return s == null || s.isEmpty() ? null : s;
    }

    private static J csv(String s) {
        J a = J.arr();
        if (s != null) {
            for (String p : s.split(",")) {
                if (!p.trim().isEmpty()) a.add(p.trim());
            }
        }
        return a;
    }

    /** 只够用的 JSON 拼装器：null 值自动忽略，嵌套对象直接当值。 */
    static final class J {
        private final StringBuilder b = new StringBuilder();
        private final boolean arr;
        private boolean first = true;

        private J(boolean arr) {
            this.arr = arr;
            b.append(arr ? '[' : '{');
        }

        static J obj() {
            return new J(false);
        }

        static J arr() {
            return new J(true);
        }

        J put(String k, Object v) {
            String s = val(v);
            if (s == null || arr) return this;
            sep();
            b.append(quote(k)).append(':').append(s);
            return this;
        }

        J add(Object v) {
            String s = val(v);
            if (s == null || !arr) return this;
            sep();
            b.append(s);
            return this;
        }

        private void sep() {
            if (!first) b.append(',');
            first = false;
        }

        private static String val(Object v) {
            if (v == null) return null;
            if (v instanceof J) return v.toString();
            if (v instanceof Boolean || v instanceof Number) return v.toString();
            return quote(String.valueOf(v));
        }

        private static String quote(String s) {
            StringBuilder q = new StringBuilder(s.length() + 2);
            q.append('"');
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                switch (c) {
                    case '"':
                        q.append("\\\"");
                        break;
                    case '\\':
                        q.append("\\\\");
                        break;
                    case '\n':
                        q.append("\\n");
                        break;
                    case '\r':
                        q.append("\\r");
                        break;
                    case '\t':
                        q.append("\\t");
                        break;
                    default:
                        if (c < 0x20) q.append(String.format("\\u%04x", (int) c));
                        else q.append(c);
                }
            }
            return q.append('"').toString();
        }

        @Override
        public String toString() {
            return b.toString() + (arr ? "]" : "}");
        }
    }

    /** 供自检/CI 使用：列出当前节点会被映射成什么，便于排查。 */
    static List<String> describe(VlessParser.Node n) {
        List<String> l = new ArrayList<String>();
        l.add("传输：" + (n.transport.isEmpty() ? "tcp" : n.transport));
        l.add("安全层：" + (n.security.isEmpty() ? "none" : n.security));
        l.add("服务器名：" + n.serverName());
        return l;
    }
}
