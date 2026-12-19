# LiteTube

极简 YouTube 客户端（手机版 + 小米电视 / Android TV 版），Android 6.0+，面向中国大陆网络环境。
**内置 VLESS 代理，内核为纯 Java 实现，APK 只有约 80 KB。**

```
.
├─ litetube/                 Android 源码（纯 Java，无 Kotlin / AppCompat / 原生二进制）
│  ├─ app/                   TV / 手机两个 flavor
│  └─ tools/                 内核端到端自测（mock VLESS 服务器 + 回显用例）
├─ src/ index.html …         本仓库根目录的展示页（React + Vite，源码以内嵌 zip 形式提供下载）
└─ .github/workflows/        构建 + 自测 + 发版
```

## 下载

安装包在 [Releases](https://github.com/zengzqh/YouTube/releases)：

| 文件 | 说明 | 体积 |
|---|---|---|
| `app-tv-armeabi-v7a-release.apk` | **小米电视 / Android 6 电视（32 位，最常用）** | ~80 KB |
| `app-tv-arm64-v8a-release.apk` | 64 位电视 | ~80 KB |
| `app-phone-armeabi-v7a-release.apk` | 手机版 32 位 | ~80 KB |
| `app-phone-arm64-v8a-release.apk` | 手机版 64 位（现代手机） | ~80 KB |

> 不确定电视架构就装 `armeabi-v7a`，64 位设备也能运行 32 位包。

## 1.1.0：代理内核换成纯 Java

原来内置 Xray-core，以 `libxray.so` 形式随 APK 分发，每个包 ≈ 12 MB，运行时还要 fork 一个子进程 + 生成 JSON 配置。
现在内核是自己写的三个 Java 文件（`VlessParser` / `VlessSocket` / `VlessProxy`），没有 `.so`、没有子进程、没有配置文件，
APK 从 **12 MB 降到 80 KB**，启动更快、内存更省。

| | 1.0.x（Xray-core） | 1.1.0（纯 Java） |
|---|---|---|
| APK 体积 | ≈ 12 MB | ≈ 80 KB |
| 运行方式 | fork `libxray.so` 子进程 | 应用进程内起本地 HTTP 代理 |
| 传输 | TCP / WS / gRPC / HTTPUpgrade / XHTTP | TCP（含 `headerType=http` 伪装）/ WS |
| 安全层 | TLS / REALITY | TLS / none |
| 去广告、电视码登录、扫码导入 | 有 | 有（不变） |

不支持 `REALITY` / `gRPC` / `XHTTP` / `HTTPUpgrade` / `h2`：它们要么需要 Xray 的 TLS 指纹伪装（uTLS），
要么是内核里的额外 mux 实现。设置页会直接提示“当前节点轻量内核不支持”，而不是让你对着黑屏猜。

## 构建

不需要任何本地环境，用 GitHub Actions：

1. Actions → **Build APK** → Run workflow。
2. 想顺便出包到 Release：在 `release_tag` 里填 `v1.1.0` 之类的 tag，跑完就会生成带 4 个 APK 的 Release。
3. 只想要源码改动：跑完在该次运行页面底部 **Artifacts → LiteTube-apks** 下载。

本地构建（JDK 17 + Android SDK 34 + Gradle 8.7）：

```bash
cd litetube
gradle assembleTvRelease assemblePhoneRelease
```

内核自测（会用 Python 起一个 mock VLESS 服务器，验证 TLS / WS / 明文三条链路）：

```bash
cd litetube && python3 tools/selftest.py
```

## 使用

1. 安装 TV 版 → 首次打开自动进入“添加代理”，用手机扫码提交 vless 链接/订阅。
2. 进入 YouTube TV 界面 → 选择登录 → 屏幕显示代码 → 手机访问 `youtube.com/activate` 输入。
3. 菜单键 / 长按返回键：切换节点、测速、更新订阅、切换界面、清缓存、退出。

更多细节见 [litetube/README.md](litetube/README.md)。
