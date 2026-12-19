package com.lite.tube;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * 解析代理节点链接（纯 Java，替代原 VlessParser）：
 *   vless://uuid@host:port?params#name      （tcp / ws，none / tls）
 *   ss://base64(method:password)@host:port#name   （SIP002，也兼容整段 base64 旧格式）
 *   socks5://[user:pass@]host:port#name     （socks5h / socks 同义，域名交给服务端解析）
 *   http://[user:pass@]host:port#name       （无路径的 host:port 视为代理节点；带路径的是订阅地址）
 */
public final class ProxyNode {
    public enum Kind {VLESS, SS, SOCKS5, HTTP}

    public Kind kind;
    public String link = "", name = "", host = "";
    public int port = 0;
    public Map<String, String> q = new HashMap<String, String>();
    // vless
    public String uuid = "";
    // ss
    public String method = "", password = "";
    // socks5 / http
    public String user, pass;

    public String q(String k, String def) {
        String v = q.get(k);
        return (v == null || v.isEmpty()) ? def : v;
    }

    public static ProxyNode parse(String link) {
        try {
            if (link == null) return null;
            link = link.trim();
            if (link.startsWith("vless://")) return parseVless(link);
            if (link.startsWith("ss://")) return parseSs(link);
            if (link.startsWith("socks5h://")) return parseSocks(link.substring(10), Kind.SOCKS5);
            if (link.startsWith("socks5://")) return parseSocks(link.substring(9), Kind.SOCKS5);
            if (link.startsWith("socks://")) return parseSocks(link.substring(7), Kind.SOCKS5);
            if (link.startsWith("http://")) return parseHttp(link.substring(7));
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    /** 节点显示名；无效返回 "(无效节点)"。 */
    public static String label(String link) {
        ProxyNode n = parse(link);
        if (n == null) return "(无效节点)";
        if (n.name != null && !n.name.isEmpty()) return n.name;
        return n.host + ":" + n.port;
    }

    /** null=支持；否则为不支持的原因（轻量版没有 Xray 内核，特殊类型无法工作）。 */
    public String unsupported() {
        if (kind == Kind.VLESS) {
            String sec = q("security", "none");
            String type = q("type", "tcp");
            if (sec.equals("reality") || sec.equals("xtls")) {
                return "轻量版暂不支持 REALITY/XTLS 节点\n请更换为 tls 类型节点";
            }
            if (!sec.equals("none") && !sec.equals("tls")) {
                return "轻量版暂不支持 security=" + sec;
            }
            if (!type.equals("tcp") && !type.equals("ws")) {
                return "轻量版暂不支持传输类型 " + type + "\n（支持 tcp / ws）";
            }
            if (type.equals("tcp") && !q("headerType", "none").equals("none")) {
                return "轻量版暂不支持 tcp 伪装头";
            }
        } else if (kind == Kind.SS) {
            if (!method.equals("aes-128-gcm") && !method.equals("aes-256-gcm")
                    && !method.equals("chacha20-ietf-poly1305")) {
                return "轻量版暂不支持 ss 加密方式 " + method + "\n（支持 aes-128/256-gcm、chacha20-ietf-poly1305）";
            }
        }
        return null;
    }

    // ---------------- vless ----------------

    private static ProxyNode parseVless(String link) {
        ProxyNode n = new ProxyNode();
        n.kind = Kind.VLESS;
        n.link = link;
        String rest = link.substring(8);
        int h = rest.indexOf('#');
        if (h >= 0) {
            n.name = urlDec(rest.substring(h + 1));
            rest = rest.substring(0, h);
        }
        int qi = rest.indexOf('?');
        if (qi >= 0) {
            for (String kv : rest.substring(qi + 1).split("&")) {
                int e = kv.indexOf('=');
                if (e > 0) n.q.put(kv.substring(0, e), urlDec(kv.substring(e + 1)));
            }
            rest = rest.substring(0, qi);
        }
        int at = rest.lastIndexOf('@');
        if (at < 0) return null;
        n.uuid = rest.substring(0, at);
        if (!hostPort(rest.substring(at + 1), n)) return null;
        if (n.uuid.isEmpty()) return null;
        return n;
    }

    // ---------------- ss ----------------

    private static ProxyNode parseSs(String link) {
        ProxyNode n = new ProxyNode();
        n.kind = Kind.SS;
        n.link = link;
        String rest = link.substring(5);
        int h = rest.indexOf('#');
        if (h >= 0) {
            n.name = urlDec(rest.substring(h + 1));
            rest = rest.substring(0, h);
        }
        String mp, hp;
        int at = rest.lastIndexOf('@');
        if (at >= 0) {
            mp = rest.substring(0, at);
            hp = rest.substring(at + 1);
            if (mp.indexOf(':') < 0) {
                byte[] d = B64.decode(mp);
                if (d == null) return null;
                mp = new String(d, StandardCharsets.UTF_8);
            }
        } else {
            // 旧格式：ss://base64(method:password@host:port)
            byte[] d = B64.decode(rest);
            if (d == null) return null;
            String dec = new String(d, StandardCharsets.UTF_8);
            int a2 = dec.lastIndexOf('@');
            if (a2 < 0) return null;
            mp = dec.substring(0, a2);
            hp = dec.substring(a2 + 1);
        }
        int c = mp.indexOf(':');
        if (c <= 0) return null;
        n.method = mp.substring(0, c);
        n.password = mp.substring(c + 1);
        if (!hostPort(hp, n)) return null;
        return n;
    }

    // ---------------- socks5 / http ----------------

    private static ProxyNode parseSocks(String rest, Kind kind) {
        ProxyNode n = new ProxyNode();
        n.kind = kind;
        n.link = rest;
        int h = rest.indexOf('#');
        if (h >= 0) {
            n.name = urlDec(rest.substring(h + 1));
            rest = rest.substring(0, h);
        }
        int at = rest.lastIndexOf('@');
        if (at >= 0) {
            String up = rest.substring(0, at);
            rest = rest.substring(at + 1);
            int c = up.indexOf(':');
            if (c >= 0) {
                n.user = up.substring(0, c);
                n.pass = up.substring(c + 1);
            } else {
                n.user = up;
                n.pass = "";
            }
        }
        if (!hostPort(rest, n)) return null;
        return n;
    }

    private static ProxyNode parseHttp(String rest) {
        int h = rest.indexOf('#');
        String name = "";
        if (h >= 0) {
            name = urlDec(rest.substring(h + 1));
            rest = rest.substring(0, h);
        }
        int qm = rest.indexOf('?');
        int sl = rest.indexOf('/');
        if (qm >= 0 && (sl < 0 || qm < sl)) return null; // 带 query → 订阅地址
        if (sl >= 0) {
            String path = rest.substring(sl);
            if (!path.isEmpty() && !path.equals("/")) return null; // 带路径 → 订阅地址
            rest = rest.substring(0, sl);
        }
        ProxyNode n = new ProxyNode();
        n.kind = Kind.HTTP;
        n.link = "http://" + rest;
        n.name = name;
        int at = rest.lastIndexOf('@');
        if (at >= 0) {
            String up = rest.substring(0, at);
            rest = rest.substring(at + 1);
            int c = up.indexOf(':');
            if (c >= 0) {
                n.user = up.substring(0, c);
                n.pass = up.substring(c + 1);
            }
        }
        if (!hostPort(rest, n)) return null;
        return n;
    }

    // ---------------- 通用 ----------------

    /** host[:port]（支持 [ipv6]:port 与结尾的 /）；要求端口显式给出。 */
    private static boolean hostPort(String hp, ProxyNode n) {
        if (hp == null) return false;
        if (hp.endsWith("/")) hp = hp.substring(0, hp.length() - 1);
        int port;
        if (hp.startsWith("[")) {
            int rb = hp.indexOf(']');
            if (rb < 0 || rb + 2 >= hp.length() || hp.charAt(rb + 1) != ':') return false;
            n.host = hp.substring(1, rb);
            port = Integer.parseInt(hp.substring(rb + 2));
        } else {
            int c = hp.lastIndexOf(':');
            if (c < 0) return false;
            n.host = hp.substring(0, c);
            port = Integer.parseInt(hp.substring(c + 1));
        }
        if (n.host.isEmpty() || port <= 0 || port > 65535) return false;
        n.port = port;
        return true;
    }

    private static String urlDec(String s) {
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return s;
        } catch (Exception e) {
            return s;
        }
    }
}
