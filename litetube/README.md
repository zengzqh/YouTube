# LiteTube

极简 YouTube 客户端（手机版 + 小米电视/Android TV 版），Android 6.0+，面向中国大陆网络环境。

- **轻量**：纯 Java + 系统 WebView，无 AppCompat / Kotlin / 大型框架；**没有原生二进制**，每个 APK ≈ 80 KB。
- **登录**：TV 界面使用 YouTube 官方“电视码”登录（电视显示代码 → 手机打开 `youtube.com/activate` 输入）。
- **内置代理（纯 Java 实现）**：自带 VLESS 客户端 + 本地 HTTP 代理，支持 `vless://`
  传输 `tcp`（含 `headerType=http` 伪装）/ `ws`，安全层 `tls` / `none`。
  **不支持** `REALITY` / `gRPC` / `XHTTP` / `HTTPUpgrade` / `h2`（需要 Xray 的 TLS 指纹伪装等能力）。
  不使用 VpnService，不需要系统授权，只有本应用的流量走代理。
- **扫码添加**：电视上点“添加代理”显示二维码，手机扫码后在网页中粘贴 vless 链接或订阅地址，一键发送到电视。
- **去广告**：JSON 响应剔除 `adPlacements/playerAds/adSlots`、屏蔽广告请求域名、自动跳过残留贴片。
- **不膨胀**：启动/退出时检测缓存，超限即清理（不影响登录）。
- **遥控器适配**：方向键/确认键由 YouTube TV 页面处理；返回键 = 页面返回；**菜单键 或 长按返回键 = 打开设置**。

## 代理内核（1.1.0 重写）

| 文件 | 作用 |
|---|---|
| `VlessParser.java` | 解析 `vless://`，判断节点是否被轻量内核支持 |
| `VlessSocket.java` | VLESS 客户端：TCP →（TLS）→（WebSocket）→ 请求头 → 透明字节流 |
| `VlessProxy.java` | 本地 HTTP 代理 `127.0.0.1:10809`（CONNECT + 绝对 URI），WebView 指向它 |

请求头按 VLESS 规范写：版本(1) + UUID(16) + 附加长度(1) + 命令(1) + 端口(2) + 地址类型(1) + 地址；
域名直接交给服务器解析（避免本地 DNS 污染）；返回方向由 `Reply` 流剥掉响应头。
WS 传输把 VLESS 头放在第一帧二进制消息里，帧收发、掩码、ping/pong 都在 `VlessSocket.Ws` 里实现。

### 和 Xray-core 的取舍

| | Xray-core | 纯 Java（当前） |
|---|---|---|
| 体积 | ~12 MB / APK | 80 KB / APK |
| 进程 | 额外 fork 一个 native 子进程 | 进程内，无 fork |
| 配置 | 运行时生成 JSON | 无 |
| 传输 / 安全层 | TCP / WS / gRPC / HTTPUpgrade / XHTTP，TLS / REALITY | TCP（含 http 伪装）/ WS，TLS / none |

## 内核自测

```bash
python3 tools/selftest.py
```

脚本会：起 echo 服务 → 起 mock VLESS 服务器（TLS+TCP、TLS+WS、明文 TCP、明文 WS）→ 用 `javac` 编译内核
→ 让 `tools/SelfTest.java` 通过 `VlessProxy` 发 CONNECT 请求并校验回显。CI 每次构建前都会跑一遍。

## 用 GitHub Actions 打包

1. 新建一个 GitHub 仓库，把本目录**所有文件**推上去（工作流在仓库根的 `.github/workflows/`）。
2. 打开仓库 **Actions → Build APK → Run workflow**（推送到 main 也会自动运行）。
   - 填 `release_tag`（如 `v1.1.0`）会顺便发布 Release，把 4 个 APK 作为独立资产附上。
3. 只想要产物：在该次运行页面底部 **Artifacts → LiteTube-apks** 下载。

产物文件名形如：

| 文件 | 说明 |
|---|---|
| `app-tv-armeabi-v7a-release.apk` | **小米电视 / Android 6 电视（32 位，最常用）** |
| `app-tv-arm64-v8a-release.apk` | 64 位电视 |
| `app-phone-armeabi-v7a-release.apk` | 手机版 32 位 |
| `app-phone-arm64-v8a-release.apk` | 手机版 64 位（现代手机） |

> 内核已无原生代码，各架构包内容相同，按名字选即可。

### 签名（可选，但建议）
不设置也能出包（自动生成并缓存密钥）。想保证长期可覆盖安装，请在 **Settings → Secrets → Actions** 添加：
`KS_BASE64`（`base64 -w0 your.jks` 的输出）、`KS_PASS`、`KS_ALIAS`。

## 本地构建
```bash
gradle assembleTvRelease          # 需要 JDK 17 + Android SDK 34 + Gradle 8.7
```

## 使用
1. 安装 TV 版 → 首次打开自动进入“添加代理”，用手机扫码提交 vless 链接/订阅。
2. 进入 YouTube TV 界面 → 选择登录 → 屏幕显示代码 → 手机访问 `youtube.com/activate` 输入。
3. 菜单键 / 长按返回键：切换节点、测速、更新订阅、切换界面、清缓存、退出。

## 注意事项（请务必阅读）
- **WebView 版本**：Android 6 自带的 WebView 很旧，YouTube TV 页面需要较新的 Chromium。
  请通过应用商店把 “Android System WebView” 升级到较新版本（建议 ≥ 90）。
  若 TV 界面白屏/打不开，到设置里切换 “TV 界面标识(UA)”。
- **节点类型**：轻量内核只认 `tcp` / `ws` + `tls` / `none`。REALITY、gRPC、XHTTP 节点会提示“不支持”，
  请在服务端加一个 TLS + WS（或 TLS + TCP）入站。
- **订阅格式**：支持返回 base64 或明文 vless 列表的订阅；Clash/sing-box 配置文件不支持。
- **去广告** 属于“猫鼠游戏”，YouTube 改版后需更新 `app/src/main/assets/ads.js`。
- 手机版默认加载 `m.youtube.com`（Google 网页登录，偶尔被拒）。如遇登录失败，设置里切到“TV 界面”，用电视码登录。
- 本地代理固定监听 `127.0.0.1:10809`，只服务本应用；不需要也不申请 VPN 权限。
