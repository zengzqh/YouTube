#!/usr/bin/env python3
"""检查 ConfigTest 生成的 Xray 配置（真 JSON 解析 + 关键字段断言）。

    java -cp /tmp/cfg com.lite.tube.ConfigTest | python3 tools/configcheck.py
"""
import json
import sys

raw = sys.stdin.read()
cases = {}
cur = None
for line in raw.splitlines():
    line = line.strip()
    if not line:
        continue
    if line.startswith("###"):
        cur = int(line[3:])
        cases[cur] = ""
    elif cur is not None:
        cases[cur] += line
cases = {k: json.loads(v) for k, v in cases.items()}

fails = []


def check(name, cond, detail=""):
    if not cond:
        fails.append(f"{name}: {detail}")


def ob(i):
    """取第 i 个用例的 vless 出站。"""
    c = cases.get(i)
    check(f"case{i} 存在", c is not None, "缺这个用例")
    if not c:
        return {}, {}, {}
    outs = c.get("outbounds", [])
    check(f"case{i} 出站数", len(outs) == 2, f"实际 {len(outs)}")
    ob_ = outs[0] if outs else {}
    ss = ob_.get("streamSettings", {})
    vnext = ob_.get("settings", {}).get("vnext", [{}])[0]
    return ob_, ss, vnext


def base(i):
    c = cases.get(i, {})
    check(f"case{i} 入站", [x.get("protocol") for x in c.get("inbounds", [])] == ["http"], "入站应为 http")
    check(f"case{i} 入站端口", c.get("inbounds", [{}])[0].get("port") == 10809, "端口不对")
    check(f"case{i} 入站地址", c.get("inbounds", [{}])[0].get("listen") == "127.0.0.1", "应只听本地")
    check(f"case{i} 直连出站", [x.get("protocol") for x in c.get("outbounds", [])] == ["vless", "freedom"],
          "出站应为 vless + freedom")
    ob_, ss, vnext = ob(i)
    check(f"case{i} 用户", vnext.get("users", [{}])[0].get("id", "").startswith("b831381d"), "uuid 丢了")
    check(f"case{i} 加密", vnext.get("users", [{}])[0].get("encryption") == "none", "encryption 应为 none")
    return ob_, ss, vnext


# 0 REALITY + gRPC
_, ss, vnext = base(0)
check("0 服务器地址", vnext.get("address") == "203.0.113.7", vnext.get("address"))
check("0 端口", vnext.get("port") == 443, vnext.get("port"))
check("0 网络", ss.get("network") == "grpc", ss.get("network"))
check("0 安全", ss.get("security") == "reality", ss.get("security"))
rs = ss.get("realitySettings", {})
check("0 pbk", rs.get("publicKey", "").startswith("abcdefghij"), rs.get("publicKey"))
check("0 sid", rs.get("shortId") == "0123abcd", rs.get("shortId"))
check("0 sni", rs.get("serverName") == "www.cloudflare.com", rs.get("serverName"))
check("0 fp", rs.get("fingerprint") == "chrome", rs.get("fingerprint"))
check("0 无 tlsSettings", "tlsSettings" not in ss, "reality 不该有 tlsSettings")
check("0 grpc 服务名", ss.get("grpcSettings", {}).get("serviceName") == "gun", ss.get("grpcSettings"))
check("0 grpc multiMode", ss.get("grpcSettings", {}).get("multiMode") is True, ss.get("grpcSettings"))

# 1 REALITY + TCP + vision
_, ss, vnext = base(1)
check("1 网络", ss.get("network") == "tcp", ss.get("network"))
check("1 flow", vnext.get("users", [{}])[0].get("flow") == "xtls-rprx-vision", vnext.get("users"))
check("1 无 tcpSettings", "tcpSettings" not in ss, "裸 tcp 不需要 tcpSettings")
check("1 sid 允许空", ss.get("realitySettings", {}).get("shortId") == "", ss.get("realitySettings"))

# 2 TLS + WS
_, ss, vnext = base(2)
check("2 网络", ss.get("network") == "ws", ss.get("network"))
check("2 安全", ss.get("security") == "tls", ss.get("security"))
check("2 无 flow", "flow" not in vnext.get("users", [{}])[0], "ws 不该有 flow")
ts = ss.get("tlsSettings", {})
check("2 sni", ts.get("serverName") == "cdn.example.com", ts.get("serverName"))
check("2 alpn", ts.get("alpn") == ["h2", "http/1.1"], ts.get("alpn"))
check("2 ws path", ss.get("wsSettings", {}).get("path") == "/ws?ed=2048", ss.get("wsSettings"))
check("2 ws host", ss.get("wsSettings", {}).get("headers", {}).get("Host") == "cdn.example.com",
      ss.get("wsSettings"))
check("2 不开启 allowInsecure", "allowInsecure" not in ts, "没写 allowInsecure 就不该出现")

# 3 明文 TCP + HTTP 伪装
_, ss, vnext = base(3)
check("3 安全", ss.get("security") == "none", ss.get("security"))
check("3 无 tls/reality",
      "tlsSettings" not in ss and "realitySettings" not in ss, "明文不该带 TLS 设置")
hdr = ss.get("tcpSettings", {}).get("header", {})
check("3 header 类型", hdr.get("type") == "http", hdr)
check("3 header path", hdr.get("request", {}).get("path") == ["/"], hdr.get("request"))
check("3 header host", hdr.get("request", {}).get("headers", {}).get("Host") == ["www.bing.com"],
      hdr.get("request"))

# 4 TLS + HTTPUpgrade
_, ss, vnext = base(4)
check("4 网络", ss.get("network") == "httpupgrade", ss.get("network"))
check("4 设置", ss.get("httpupgradeSettings", {}).get("path") == "/up", ss.get("httpupgradeSettings"))
check("4 host", ss.get("httpupgradeSettings", {}).get("host") == "up.example.com",
      ss.get("httpupgradeSettings"))

# 5 TLS + XHTTP
_, ss, vnext = base(5)
check("5 网络", ss.get("network") == "xhttp", ss.get("network"))
check("5 path", ss.get("xhttpSettings", {}).get("path") == "/x", ss.get("xhttpSettings"))
check("5 mode", ss.get("xhttpSettings", {}).get("mode") == "packet-up", ss.get("xhttpSettings"))

if fails:
    for f in fails:
        print("::error::" + f)
    print(f"\n{len(fails)} 处不符合预期")
    sys.exit(1)
print(f"::notice::Xray 配置自测通过（{len(cases)} 个用例：reality-grpc / reality-tcp-vision / ws-tls / tcp-http / httpupgrade / xhttp）")
