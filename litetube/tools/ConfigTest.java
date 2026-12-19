package com.lite.tube;

/**
 * CI 用：把几种典型节点转成 Xray 配置并打印出来，交给 tools/configcheck.py 用真 JSON 解析器验证。
 * 纯 JDK 编译（不依赖 Android），所以能在构建前就跑。
 *
 *   javac -d /tmp/cfg VlessParser.java XrayConfig.java tools/ConfigTest.java
 *   java -cp /tmp/cfg com.lite.tube.ConfigTest | python3 tools/configcheck.py
 */
public final class ConfigTest {

    private static final String UUID = "b831381d-6324-4d53-ad4f-8cda48b30811";

    static final String[] LINKS = {
            // 0 REALITY + gRPC（老电视上最常见的一类“轻量防封”节点）
            "vless://" + UUID + "@example.com:443?encryption=none&security=reality&sni=www.cloudflare.com"
                    + "&fp=chrome&pbk=abcdefghijklmnopqrstuvwxyz0123456789ABCDEFGHIJ&sid=0123abcd"
                    + "&type=grpc&serviceName=gun&mode=multi#reality-grpc",
            // 1 REALITY + TCP + vision 流控
            "vless://" + UUID + "@example.com:8443?encryption=none&security=reality&sni=www.apple.com"
                    + "&fp=chrome&pbk=KEYKEYKEYKEYKEYKEYKEYKEYKEYKEYKEYKEYKEYKEYKEY0&sid=&flow=xtls-rprx-vision"
                    + "&type=tcp#reality-tcp-vision",
            // 2 TLS + WebSocket（机场最常见的组合）
            "vless://" + UUID + "@example.com:443?encryption=none&security=tls&sni=cdn.example.com"
                    + "&host=cdn.example.com&path=%2Fws%3Fed%3D2048&type=ws&alpn=h2,http/1.1#ws-tls",
            // 3 明文 TCP + HTTP 伪装
            "vless://" + UUID + "@example.com:80?encryption=none&security=none&headerType=http"
                    + "&host=www.bing.com&path=%2F#tcp-http",
            // 4 TLS + HTTPUpgrade
            "vless://" + UUID + "@example.com:443?encryption=none&security=tls&sni=up.example.com"
                    + "&host=up.example.com&path=%2Fup&type=httpupgrade#httpupgrade",
            // 5 TLS + XHTTP
            "vless://" + UUID + "@example.com:443?encryption=none&security=tls&sni=x.example.com"
                    + "&host=x.example.com&path=%2Fx&type=xhttp&mode=packet-up#xhttp",
    };

    private ConfigTest() {
    }

    public static void main(String[] args) {
        for (int i = 0; i < LINKS.length; i++) {
            VlessParser.Node n = VlessParser.parse(LINKS[i]);
            if (n == null) {
                System.out.println("###" + i);
                System.out.println("{\"parseFailed\":true}");
                continue;
            }
            System.out.println("###" + i);
            System.out.println(XrayConfig.build(n, "203.0.113.7", 10809));
        }
    }
}
