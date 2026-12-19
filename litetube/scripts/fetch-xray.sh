#!/bin/sh
# 取 Xray-core 的可执行文件，放进 jniLibs，按 ABI 拆包（每个 APK 只带自己那份）。
#
#   sh scripts/fetch-xray.sh            # 用最新 release
#   XRAY_VERSION=v25.3.6 sh ...         # 固定版本
#
# 结果：app/src/main/jniLibs/{arm64-v8a,armeabi-v7a}/libxray.so
# 说明：Xray 官方只提供 android-arm64-v8a 和 linux-arm32-v7a（Go 静态编译，不依赖 glibc），
#       正好对上 TV 盒子的两种 CPU。geoip/geosite 不带（省 20+ MB，节点用 IP 直连）。
set -e

ver="${XRAY_VERSION:-latest}"
root=$(cd "$(dirname "$0")/.." && pwd)
dst="$root/app/src/main/jniLibs"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT

fetch() { # $1 = release 资产名, $2 = abi 目录名
    asset="$1"
    abi="$2"
    if [ "$ver" = "latest" ]; then
        url="https://github.com/XTLS/Xray-core/releases/latest/download/$asset.zip"
    else
        url="https://github.com/XTLS/Xray-core/releases/download/$ver/$asset.zip"
    fi
    echo "下载 $asset …"
    curl -fsSL --retry 3 --retry-delay 2 "$url" -o "$tmp/$asset.zip"
    mkdir -p "$tmp/$asset"
    # 压缩包里可执行文件就叫 xray（个别版本在子目录里）
    unzip -o -q "$tmp/$asset.zip" -d "$tmp/$asset" || true
    bin=$(find "$tmp/$asset" -type f -name 'xray*' | head -1)
    if [ -z "$bin" ]; then
        echo "!! $asset.zip 里没找到 xray" >&2
        exit 1
    fi
    mkdir -p "$dst/$abi"
    cp "$bin" "$dst/$abi/libxray.so"
    chmod 755 "$dst/$abi/libxray.so"
    echo "  $abi/libxray.so  $(wc -c < "$dst/$abi/libxray.so") 字节"
}

fetch Xray-android-arm64-v8a arm64-v8a
fetch Xray-linux-arm32-v7a armeabi-v7a

echo "完成："
ls -l "$dst"/*/libxray.so
