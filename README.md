# LiteTube

极简 YouTube 客户端（手机版 + 小米电视 / Android TV 版），Android 6.0+，面向中国大陆网络环境。
**内置 VLESS 代理，双内核：Xray-core（全协议，≈13 MB）或纯 Java 极轻内核（≈90 KB），可在设置里切换。**

```
.
├─ litetube/                 Android 源码（纯 Java，无 Kotlin / AppCompat）
│  ├─ app/                   TV / 手机两个 flavor
│  ├─ scripts/fetch-xray.sh  取 Xray 内核（jniLibs，构建前跑，不进仓库）
│  └─ tools/                 内核端到端自测（mock VLESS 服务器 + Xray 配置自测）
├─ src/ index.html …         本仓库根目录的展示页（React + Vite，源码以内嵌 zip 形式提供下载）
└─ .github/workflows/        构建 + 自测 + 发版
```

## 下载

安装包在 [Releases](https://github.com/zengzqh/YouTube/releases)：

| 文件 | 说明 | 体积 |
|---|---|---|
| `app-tv-armeabi-v7a-release.apk` | **小米电视 / Android 6 电视（32 位，最常用）** | ~13 MB |
| `app-tv-arm64-v8a-release.apk` | 64 位电视 | ~13 MB |
| `app-phone-armeabi-v7a-release.apk` | 手机版 32 位 | ~13 MB |
| `app-phone-arm64-v8a-release.apk` | 手机版 64 位（现代手机） | ~13 MB |

> 不确定电视架构就装 `armeabi-v7a`，64 位设备也能运行 32 位包。
> 还在用 1.2.0 的 90 KB 包也没问题：那个版本只有纯 Java 内核，tcp/ws + tls 的节点照样能用。

## 1.3.0：内核换回 Xray（REALITY / gRPC 都能用了）

1.2.0 的纯 Java 内核只懂 tcp/ws + tls，遇到 REALITY / gRPC / XHTTP 节点就完全连不上。1.3.0 把 Xray-core 请了回来，
但**和 1.0.x 的做法不同**，体积和兼容性都做了取舍：

- **双内核**：默认 Xray-core（全协议）；设置页「内核」可切 自动 / Xray / 极轻（纯 Java）。
  自动模式下 Xray 起不来（比如 32 位库被 ROM 禁了、内存不够）会**自动回退纯 Java**，原因写在设置页和自检里。
- **体积控制**：Xray 压缩后约 12.5 MB/架构，所以按 ABI 拆包，每个 APK 只带自己那份；
  **不带 geoip.dat / geosite.dat**（省 20+ MB，节点服务器地址在 App 内解析成 IP 再交给内核）；
  32 位包用官方 `Xray-linux-arm32-v7a`（Go 静态编译，不依赖 glibc），64 位用 `Xray-android-arm64-v8a`。
  内核以 `libxray.so` 形式随包分发，安装时解压到 `nativeLibraryDir`（这是 Android 上唯一允许 exec 应用私有目录之外的位置）。
- **上层零改动**：两种内核都在 `127.0.0.1:10809` 开 HTTP 代理，WebView 代理、请求拦截、自检、测速全都照旧，
  老 WebView（小米电视 Android 6）的那套兜底逻辑原样保留。
- **配置生成有自测**：CI 里用纯 JDK 编译 `VlessParser` + `XrayConfig`，把 6 种典型节点（REALITY+gRPC、REALITY+tcp+vision、
  ws+tls、tcp+http 伪装、httpupgrade、xhttp）转成 JSON 再用真解析器逐字段校验，避免配置写错导致静默连不上。

## 1.2.0：老 WebView 也能用（代理方式 + 自检）

1.1.0 的纯 Java 内核依赖 WebView 自己走本地代理。但老 WebView（Android 6 自带、不支持官方 `ProxyController`）
上这条链路经常静默失效：请求根本不会进本地代理，页面上就是一直转圈/白屏。1.2.0 补了三件事：

- **广播补发**：老 WebView 靠 Chromium 的 `ProxyChangeListener` 接收 `PROXY_CHANGE`，而它是在网络栈初始化时才注册接收器的，
  早发等于白发 —— 现在会在 0.25/0.8/1.8/3.5 秒各补发一次，并在页面开始/加载完成时再补。
- **请求拦截兜底**：完全不依赖 WebView 代理，在 `shouldInterceptRequest` 里把每个 GET/HEAD 自己送进 VLESS 隧道
  （隧道内自己做 HTTPS 的 TLS、跟随重定向、把 Set-Cookie 写回 CookieManager、解 chunked、透传状态码与 Range）。
  设置页「代理方式」可选 自动 / 系统代理 / 请求拦截。
- **自检**：设置页点「🔍 自检」，电视上直接显示 WebView 代理能力、实际生效方式、已接连接数、
  VLESS 建链耗时和出站请求结果 —— 到底是节点不通还是请求没进来，一眼能看出来。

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
sh scripts/fetch-xray.sh          # 取 Xray 内核到 app/src/main/jniLibs（约 34 MB/架构，不进仓库）
gradle assembleTvRelease assemblePhoneRelease
```

只想要 90 KB 的极轻版本：跳过 `fetch-xray.sh` 即可，APK 里没有 `libxray.so` 时内核自动回退纯 Java。

内核自测（会用 Python 起一个 mock VLESS 服务器，验证 TLS / WS / 明文三条链路）：

```bash
cd litetube && python3 tools/selftest.py
```

## 使用

1. 安装 TV 版 → 首次打开自动进入“添加代理”，用手机扫码提交 vless 链接/订阅。
2. 进入 YouTube TV 界面 → 选择登录 → 屏幕显示代码 → 手机访问 `youtube.com/activate` 输入。
3. 菜单键 / 长按返回键：切换节点、测速、更新订阅、切换界面、清缓存、退出。

更多细节见 [litetube/README.md](litetube/README.md)。
