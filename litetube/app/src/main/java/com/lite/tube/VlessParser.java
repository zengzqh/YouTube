package com.lite.tube;

import java.net.URLDecoder;
import java.util.HashMap;
import java.util.Map;

/**
 * 解析 vless:// 分享链接。
 *
 * 轻量内核（纯 Java，无原生二进制）只实现两种传输 + 两种安全层：
 *   传输：tcp（含 headerType=http 伪装）/ ws
 *   安全层：none / tls
 * REALITY、gRPC、XHTTP、HTTPUpgrade、h2 等需要 Xray 内核的特性会被 {@link #unsupported} 明确拒绝，
 * 而不是让用户面对一个“连不上也说不清”的状态。
 */
public final class VlessParser {

    public static final class Node {
        public String name = "";
        public String uuid = "";
        public String host = "";
        public int port = 443;
        /** tcp / ws */
        public String transport = "tcp";
        /** none / tls */
        public String security = "none";
        public String sni = "";
        public String wsHost = "";
        public String path = "/";
        public boolean allowInsecure = false;
        public final Map<String, String> q = new HashMap<>();

        public String q(String k, String def) {
            String v = q.get(k);
            return (v == null || v.isEmpty()) ? def : v;
        }

        public boolean tls() {
            return "tls".equals(security);
        }

        /** 旧式 TCP + HTTP 伪装（headerType=http）。 */
        public boolean httpHeader() {
            return "tcp".equals(transport) && "http".equals(q("headerType", "none"));
        }

        /** TLS/SNI 用的主机名。 */
        public String serverName() {
            return sni.isEmpty() ? host : sni;
        }

        /** WS 握手与 Host 头用的主机名。 */
        public String wsHostHdr() {
            return wsHost.isEmpty() ? serverName() : wsHost;
        }

        /** VLESS 的 16 字节 UUID。 */
        public byte[] uuidBytes() {
            String s = uuid.replace("-", "").trim();
            if (s.length() != 32) throw new IllegalArgumentException("uuid 长度不对");
            byte[] out = new byte[16];
            for (int i = 0; i < 16; i++) {
                int hi = Character.digit(s.charAt(i * 2), 16);
                int lo = Character.digit(s.charAt(i * 2 + 1), 16);
                if (hi < 0 || lo < 0) throw new IllegalArgumentException("uuid 含非十六进制字符");
                out[i] = (byte) ((hi << 4) | lo);
            }
            return out;
        }
    }

    private VlessParser() {
    }

    public static Node parse(String link) {
        try {
            if (link == null) return null;
            link = link.trim();
            if (!link.startsWith("vless://")) return null;
            String rest = link.substring(8);
            Node n = new Node();

            int hash = rest.indexOf('#');
            if (hash >= 0) {
                n.name = URLDecoder.decode(rest.substring(hash + 1), "UTF-8");
                rest = rest.substring(0, hash);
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
                if (rb < 0) return null;
                n.host = hp.substring(1, rb);
                if (hp.length() > rb + 2) n.port = Integer.parseInt(hp.substring(rb + 2));
            } else {
                int c = hp.lastIndexOf(':');
                if (c < 0) return null;
                n.host = hp.substring(0, c);
                n.port = Integer.parseInt(hp.substring(c + 1));
            }
            if (n.uuid.isEmpty() || n.host.isEmpty()) return null;

            n.transport = n.q("type", "tcp").toLowerCase();
            n.security = n.q("security", "none").toLowerCase();
            n.sni = n.q("sni", "");
            n.wsHost = n.q("host", "");
            String path = n.q("path", "/");
            n.path = path.isEmpty() ? "/" : path;
            String insecure = n.q("allowInsecure", n.q("insecure", "0"));
            n.allowInsecure = "1".equals(insecure) || "true".equalsIgnoreCase(insecure);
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

    /** 返回不支持的原因；null 表示轻量内核能跑这个节点。 */
    public static String unsupported(Node n) {
        if (n == null) return "链接无法解析";
        if ("tls".equals(n.security) || "none".equals(n.security)) {
            if ("tcp".equals(n.transport) || "ws".equals(n.transport)) {
                try {
                    n.uuidBytes();
                } catch (Exception e) {
                    return "UUID 格式不对：" + n.uuid;
                }
                return null;
            }
            return "传输方式 " + n.transport + " 需要 Xray 内核，轻量版只支持 tcp / ws";
        }
        if ("reality".equals(n.security)) {
            return "REALITY 节点需要 Xray 内核（要做 TLS 指纹伪装），轻量版请换用 TLS 节点";
        }
        return "安全层 " + n.security + " 需要 Xray 内核，轻量版只支持 tls / none";
    }
}
