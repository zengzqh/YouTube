# LiteTube

极简 YouTube 客户端（手机版 + 小米电视/Android TV 版），Android 6.0+，面向中国大陆网络环境。

- **轻量**：纯 Java + 系统 WebView，无 AppCompat / Kotlin / 大型框架；每个 APK ≈ 12 MB（主要是 Xray 内核）。
- **登录**：TV 界面使用 YouTube 官方“电视码”登录（电视显示代码 → 手机打开 `youtube.com/activate` 输入）。
- **内置代理**：内置 Xray-core，支持 `vless://`（TCP / WS / gRPC / HTTPUpgrade / XHTTP，TLS / REALITY）。
  不使用 VpnService，不需要系统授权，只有本应用的流量走代理。
- **扫码添加**：电视上点“添加代理”显示二维码，手机扫码后在网页中粘贴 vless 链接或订阅地址，一键发送到电视。
- **去广告**：JSON 响应剔除 `adPlacements/playerAds/adSlots`、屏蔽广告请求域名、自动跳过残留贴片。
- **不膨胀**：启动/退出时检测缓存，超限即清理（不影响登录）；Xray 日志关闭。
- **遥控器适配**：方向键/确认键由 YouTube TV 页面处理；返回键 = 页面返回；**菜单键 或 长按返回键 = 打开设置**。

## 用 GitHub Actions 打包

1. 新建一个 GitHub 仓库，把本目录**所有文件**（含 `.github/`）推上去。
2. 打开仓库 **Actions → Build APK → Run workflow**（推送到 main 也会自动运行）。
3. 完成后在该次运行页面底部 **Artifacts → LiteTube-apks** 下载。

产物文件名形如：

| 文件 | 说明 |
|---|---|
| `app-tv-armeabi-v7a-release.apk` | **小米电视 / Android 6 电视（32 位，最常用）** |
| `app-tv-arm64-v8a-release.apk` | 64 位电视 |
| `app-phone-armeabi-v7a-release.apk` | 手机版 32 位 |
| `app-phone-arm64-v8a-release.apk` | 手机版 64 位（现代手机） |

> 不确定电视架构就装 `armeabi-v7a`，64 位设备也能运行 32 位包。

### 签名（可选，但建议）
不设置也能出包（自动生成并缓存密钥）。想保证长期可覆盖安装，请在 **Settings → Secrets → Actions** 添加：
`KS_BASE64`（`base64 -w0 your.jks` 的输出）、`KS_PASS`、`KS_ALIAS`。

### 指定 Xray 版本
Run workflow 时填写 `xray_version`（如 `v25.1.1`），默认 `latest`。

## 本地构建
```bash
bash scripts/fetch-xray.sh        # 下载 xray 到 jniLibs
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
- **订阅格式**：支持返回 base64 或明文 vless 列表的订阅；Clash/sing-box 配置文件不支持。
- **去广告** 属于“猫鼠游戏”，YouTube 改版后需更新 `app/src/main/assets/ads.js`。
- 手机版默认加载 `m.youtube.com`（Google 网页登录，偶尔被拒）。如遇登录失败，设置里切到“TV 界面”，用电视码登录。
- Xray 通过 `libxray.so` 子进程运行，默认本地端口 `127.0.0.1:10809`。
