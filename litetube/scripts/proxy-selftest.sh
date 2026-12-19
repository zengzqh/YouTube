#!/usr/bin/env bash
# 纯 Java 代理核心自测：javac 编译核心类 + mock 服务，跑解析与端到端用例。
# 依赖：JDK（工作流 setup-java 提供）。任一失败 → 非0退出码阻断构建。
echo "== proxy-selftest start =="
set -euxo pipefail
cd "$(dirname "$0")/.."

OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT

echo "== 环境 =="
javac -version
java -version

echo "== 生成测试证书（openssl → PKCS12） =="
KS="$OUT/ks.p12"
openssl req -x509 -newkey rsa:2048 -keyout "$OUT/k.pem" -out "$OUT/c.pem" \
  -days 2 -nodes -subj "/CN=localhost"
openssl pkcs12 -export -out "$KS" -inkey "$OUT/k.pem" -in "$OUT/c.pem" \
  -passout pass:testpass
export SELFTEST_KS="$KS"

echo "== javac（纯 Java 代理核心 + 自测） =="
javac -encoding UTF-8 -d "$OUT" \
  app/src/main/java/com/lite/tube/B64.java \
  app/src/main/java/com/lite/tube/ProxyNode.java \
  app/src/main/java/com/lite/tube/Upstream.java \
  app/src/main/java/com/lite/tube/LocalHttpProxy.java \
  scripts/selftest/Mocks.java \
  scripts/selftest/SelfTest.java

echo "== 运行自测 =="
java -cp "$OUT" com.lite.tube.SelfTest
