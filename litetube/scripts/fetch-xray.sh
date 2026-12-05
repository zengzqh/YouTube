#!/usr/bin/env bash
# 下载 Xray-core 的 Android/Linux ARM 二进制，重命名为 libxray.so 放进 jniLibs
# 用法: XRAY_VERSION=latest bash scripts/fetch-xray.sh   (也可指定 v25.1.1 之类的版本)
set -euo pipefail
cd "$(dirname "$0")/.."

V="${XRAY_VERSION:-latest}"
if [ "$V" = "latest" ]; then
  BASE="https://github.com/XTLS/Xray-core/releases/latest/download"
else
  BASE="https://github.com/XTLS/Xray-core/releases/download/$V"
fi

TMP="$(mktemp -d)"

get() {
  local asset="$1" abi="$2"
  echo ">> $asset -> $abi"
  curl -fL --retry 3 "$BASE/$asset.zip" -o "$TMP/$asset.zip"
  mkdir -p "$TMP/$abi"
  unzip -o -j "$TMP/$asset.zip" xray -d "$TMP/$abi"
  mkdir -p "app/src/main/jniLibs/$abi"
  cp "$TMP/$abi/xray" "app/src/main/jniLibs/$abi/libxray.so"
  chmod 755 "app/src/main/jniLibs/$abi/libxray.so"
}

# 64 位设备
get Xray-android-arm64-v8a arm64-v8a
# 32 位设备（小米电视 / Android 6 大多是 32 位用户空间）
get Xray-linux-arm32-v7a armeabi-v7a

ls -lh app/src/main/jniLibs/*/
