# LiteTube

极简 YouTube 客户端（手机版 + 小米电视/Android TV 版），Android 6.0+，面向中国大陆网络环境。

- **轻量**：纯 Java + 系统 WebView，无 AppCompat / Kotlin / 大型框架；APK ≈ 13 MB（含 Xray 内核，可按 ABI 拆包），
  切到「极轻」内核时不需要原生库，只有 ≈ 90 KB。
- **登录**：TV 界面使用 YouTube 官方“电视码”登录（电视显示代码 → 手机打开 `youtube.com/activate` 输入）。
- **内置代理（双内核）**：默认 Xray-core，全协议（`tcp` / `ws` / `gRPC` / `httpupgrade` / `xhttp` / `h2`，
  `tls` / `reality` / `none`）；另带一个纯 Java 极轻内核（`tcp` 含 `http` 伪装 / `ws` + `tls` / `none`）作为回退。
  不使用 VpnService，不需要系统授权，只有本应用的流量走代理。
- **扫码添加**：电视上点“添加代理”显示二维码，手机扫码后在网页中粘贴 vless 链接或订阅地址，一键发送到电视。
- **去广告**：JSON 响应剔除 `adPlacements/playerAds/adSlots`、屏蔽广告请求域名、自动跳过残留贴片。
- **不膨胀**：启动/退出时检测缓存，超限即清理（不影响登录）。
- **遥控器适配**：方向键/确认键由 YouTube TV 页面处理；返回键 = 页面返回；**菜单键 或 长按返回键 = 打开设置**。

## 代理内核（1.3.0：双内核）

两种内核都在 `127.0.0.1:10809` 开一个 HTTP 代理，上层（WebView 代理 / 请求拦截 / 自检 / 测速）完全不关心用的是哪个。

| 文件 | 作用 |
|---|---|
| `Proxy.java` | 内核门面：按设置选引擎、失败自动回退、自检 |
| `XrayEngine.java` | 把 `libxray.so` 当子进程跑 `run -c x.json`，等端口起来（≤6 s） |
| `XrayConfig.java` | `vless://` → Xray JSON（手写极小 JSON 拼装器，纯 JDK 可编译，CI 里有逐字段自测） |
| `JavaEngine.java` | 纯 Java 极轻内核：进程内起本地 HTTP 代理（CONNECT + 绝对 URI） |
| `VlessSocket.java` / `VlessParser.java` | 极轻内核的 VLESS 收发与链接解析 |
| `Tunnel.java` | 纯 JDK 的“本地代理客户端”：CONNECT 建隧道、自己完成目标 TLS、解 chunked（请求拦截用） |

内核切换在设置页「内核」：**自动 / Xray / 极轻（纯 Java）**。自动 = 优先 Xray，起不来就回退纯 Java，
原因（比如“APK 里没有 Xray 二进制”）会显示在设置页和自检里。

| | Xray（默认） | 极轻（纯 Java） |
|---|---|---|
| 体积 | 每架构 ≈ 12.5 MB（压缩后） | 0（约 100 KB 代码） |
| 进程 | 额外 fork 一个 native 子进程 | 进程内，无 fork |
| 配置 | 运行时生成 JSON（服务器地址在 App 内解析成 IP） | 无 |
| 传输 / 安全层 | tcp / ws / gRPC / httpupgrade / xhttp / h2，tls / reality / none | tcp（含 http 伪装）/ ws，tls / none |

体积是怎么压下来的：不带 `geoip.dat` / `geosite.dat`，按 ABI 拆包（每个 APK 只放自己那份），
内核以 `libxray.so` 打包并由 `useLegacyPackaging` 压缩（13 MB 而不是 34 MB），安装时解压到 `nativeLibraryDir` 才能 exec。

## 老 WebView 怎么办（代理方式 / 自检）

WebView 的代理能力差别很大，LiteTube 三条路都准备了：

| 方式 | 说明 | 适用 |
|---|---|---|
| 官方 ProxyController | `WebViewFeature.PROXY_OVERRIDE` | WebView ≥ 78（AndroidX webkit 提供的官方接口） |
| 广播反射 | 向 Chromium 的 `ProxyChangeListener` 发 `PROXY_CHANGE`，并重复补发覆盖“网络栈后注册接收器” | 老 WebView（Android 6 自带的那种） |
| 请求拦截 | 完全不依赖 WebView 代理：`shouldInterceptRequest` 里把每个 GET/HEAD 自己送进 VLESS 隧道 | 上面两条都不灵时（最稳，略慢） |

设置页 →「代理方式」可选 **自动 / 系统代理 / 请求拦截**；默认「自动」= 支持官方接口就用它，否则直接走请求拦截。

请求拦截模式下内核会做这些事（都在纯 Java 里）：
- `https://` 目标在隧道内自己完成 TLS（SNI = 目标域名；老系统没有新 CA 时降级为不校验，隧道本身仍端到端加密）
- 跟随 3xx 重定向（含相对 Location）、把 `Set-Cookie` 写回 WebView 的 CookieManager
- 解码 `Transfer-Encoding: chunked`，透传状态码 / `Content-Range` / `Cache-Control` 等
- 请求统一用 `Accept-Encoding: identity`，避免老 WebView 解不开压缩

设置页还有「🔍 自检」，结果直接显示在电视屏幕上：

```
WebView 代理能力：老 WebView（广播反射，可能失效）
实际方式：请求拦截（不依赖 WebView 代理）
已接连接：0 个
节点：tls / ws  example.com:443
本地代理 127.0.0.1:10809：正常（已接连接 0 个）
VLESS 建链：成功（210 ms）
出站请求：HTTP/1.1 204 No Content（往返 350 ms）
```

出问题先看这里：`VLESS 建链` 失败说明节点/服务器不通，`已接连接` 一直是 0 说明 WebView 的请求根本没进来（那就切「请求拦截」）。

## 内核自测

```bash
python3 tools/selftest.py
```

脚本会：起 echo 服务 → 起 mock VLESS 服务器（TLS+TCP、TLS+WS、明文 TCP、明文 WS）→ 用 `javac` 编译纯 Java 内核
→ 让 `tools/SelfTest.java` 通过 `JavaEngine` 发 CONNECT 请求并校验回显。CI 每次构建前都会跑一遍。

Xray 那边不跑端到端（要真服务器），但配置生成有自测：`tools/ConfigTest.java` 把 6 种典型节点转成 JSON，
`tools/configcheck.py` 用真 JSON 解析器逐字段校验（reality+gRPC、reality+tcp+vision、ws+tls、tcp+http 伪装、httpupgrade、xhttp）。

## 用 GitHub Actions 打包

1. 新建一个 GitHub 仓库，把本目录**所有文件**推上去（工作流在仓库根的 `.github/workflows/`）。
2. 打开仓库 **Actions → Build APK → Run workflow**（推送到 main 也会自动运行）。
   - 填 `release_tag`（如 `v1.3.0`）会顺便发布 Release，把 4 个 APK 作为独立资产附上。
3. 只想要产物：在该次运行页面底部 **Artifacts → LiteTube-apks** 下载。

产物文件名形如：

| 文件 | 说明 |
|---|---|
| `app-tv-armeabi-v7a-release.apk` | **小米电视 / Android 6 电视（32 位，最常用）** |
| `app-tv-arm64-v8a-release.apk` | 64 位电视 |
| `app-phone-armeabi-v7a-release.apk` | 手机版 32 位 |
| `app-phone-arm64-v8a-release.apk` | 手机版 64 位（现代手机） |

> 每个包只带自己架构的 Xray 内核（≈13 MB），不要互相替代安装；
> 64 位设备装 32 位包也能跑（只是没有 64 位内核的优势）。

### 签名（可选，但建议）
不设置也能出包（自动生成并缓存密钥）。想保证长期可覆盖安装，请在 **Settings → Secrets → Actions** 添加：
`KS_BASE64`（`base64 -w0 your.jks` 的输出）、`KS_PASS`、`KS_ALIAS`。

## 本地构建
```bash
sh scripts/fetch-xray.sh          # 取 Xray 内核到 app/src/main/jniLibs（约 34 MB/架构，gitignore）
gradle assembleTvRelease          # 需要 JDK 17 + Android SDK 34 + Gradle 8.7
```

不想带 Xray（只要 90 KB 的极轻包）：跳过 `fetch-xray.sh` 即可，没有 `libxray.so` 时内核自动回退纯 Java。

## 使用
1. 安装 TV 版 → 首次打开自动进入“添加代理”，用手机扫码提交 vless 链接/订阅。
2. 进入 YouTube TV 界面 → 选择登录 → 屏幕显示代码 → 手机访问 `youtube.com/activate` 输入。
3. 菜单键 / 长按返回键：切换节点、测速、更新订阅、切换界面、清缓存、退出。

## 注意事项（请务必阅读）
- **WebView 版本**：Android 6 自带的 WebView 很旧，YouTube TV 页面需要较新的 Chromium。
  请通过应用商店把 “Android System WebView” 升级到较新版本（建议 ≥ 90）。
  若 TV 界面白屏/打不开，到设置里切换 “TV 界面标识(UA)”。
- **代理方式**：老 WebView（不支持官方 ProxyController）默认走「请求拦截」，这是不依赖 WebView 代理的兜底方案；
  如果页面加载偏慢，可以在设置里试「系统代理」。
- **节点类型**：轻量内核只认 `tcp` / `ws` + `tls` / `none`。REALITY、gRPC、XHTTP 节点会提示“不支持”，
  请在服务端加一个 TLS + WS（或 TLS + TCP）入站。
- **订阅格式**：支持返回 base64 或明文 vless 列表的订阅；Clash/sing-box 配置文件不支持。
- **去广告** 属于“猫鼠游戏”，YouTube 改版后需更新 `app/src/main/assets/ads.js`。
- 手机版默认加载 `m.youtube.com`（Google 网页登录，偶尔被拒）。如遇登录失败，设置里切到“TV 界面”，用电视码登录。
- 本地代理固定监听 `127.0.0.1:10809`，只服务本应用；不需要也不申请 VPN 权限。
