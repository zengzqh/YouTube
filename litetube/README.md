# LiteTube（源码）

极简 YouTube 客户端（手机版 + 小米电视/Android TV 版），Android 6.0+。**不含代理**。

- **轻量**：纯 Java + 系统 WebView，无 AppCompat / Kotlin / 原生库，APK ≈ 90 KB，无子进程
- **登录**：TV 界面用 YouTube 官方“电视码”登录（电视显示代码 → 手机打开 `youtube.com/activate` 输入）
- **去广告**：JSON 响应剔除 `adPlacements/playerAds/adSlots`、屏蔽广告请求域名、自动跳过残留贴片
- **不膨胀**：启动/退出时检测缓存，超限即清理（不影响登录）
- **遥控器适配**：方向键/确认键由 YouTube TV 页面处理；返回键 = 页面返回；**菜单键 或 长按返回键 = 打开设置**

> 网络前提：设备本身要能访问 YouTube（路由器科学上网、或系统里另装代理 App）。本应用不内置代理、不使用 VpnService。

## 代码结构

| 文件 | 作用 |
|---|---|
| `MainActivity.java` | WebView 容器、遥控器按键、去广告注入、UA / 首页选择、页面错误重试 |
| `SettingsActivity.java` | 设置：界面模式、TV 标识(UA)、清缓存、退出；顶部显示 WebView 版本 |
| `AdBlock.java` | 去广告脚本注入、广告请求域名拦截、空响应 |
| `Prefs.java` | 极小的 SharedPreferences 封装（TV 模式、UA） |
| `Janitor.java` | 缓存体积检测与清理（不碰 Cookie / 登录信息） |
| `Ui.java` | 电视上能聚焦、高对比的按钮/文字样式 |
| `assets/ads.js` | 去广告脚本本体（YouTube 改版时改这里） |

请求链路很短：`WebView → youtube.com/tv`，`shouldInterceptRequest` 里拦掉广告域名；
新 WebView 用 `DOCUMENT_START_SCRIPT` 注入脚本，老 WebView（不支持该特性）由 App 自己拉一次 HTML、
在 `<head>` 里塞入脚本再交给 WebView。

## 构建

用 GitHub Actions（仓库根 `.github/workflows/build-apk.yml`）：

1. 把本目录推到仓库根，Actions → **Build APK** → Run workflow。
2. 填 `release_tag`（如 `v1.4.0`）会顺便发布 Release，把 4 个 APK 作为独立资产附上。
3. 只想要产物：该次运行页面底部 **Artifacts → LiteTube-apks**。

本地：

```bash
gradle assembleTvRelease assemblePhoneRelease   # JDK 17 + Android SDK 34 + Gradle 8.7
```

产物：

| 文件 | 设备 |
|---|---|
| `app-tv-armeabi-v7a-release.apk` | 小米电视 / Android 6 电视（32 位，最常用） |
| `app-tv-arm64-v8a-release.apk` | 64 位电视 |
| `app-phone-armeabi-v7a-release.apk` | 手机 32 位 |
| `app-phone-arm64-v8a-release.apk` | 手机 64 位（现代手机） |

> 没有原生库，四个包内容一致；`splits` 只是为了保持原来的 4 个文件名。

### 签名（可选，但建议）

不设置也能出包（自动生成并缓存密钥）。想保证长期可覆盖安装，请在 **Settings → Secrets → Actions** 添加：
`KS_BASE64`（`base64 -w0 your.jks` 的输出）、`KS_PASS`、`KS_ALIAS`。

## 使用

1. 安装 TV 版 → 直接进入 YouTube TV 界面。
2. 选择登录 → 屏幕显示代码 → 手机访问 `youtube.com/activate` 输入。
3. 菜单键 / 长按返回键：切换界面、切换 TV 标识、清缓存、退出。

## 注意事项

- **WebView 版本**：Android 6 自带的 WebView 很旧，YouTube TV 页面可能白屏。请把
  “Android System WebView” 升级到较新版本（建议 ≥ 90）；设置页顶部会显示当前 WebView 版本。
- **网络**：YouTube 必须能直连，应用不做代理。
- **手机版登录**：默认 `m.youtube.com`（Google 网页登录，偶尔被拒）。失败时在设置里切到「TV 界面」用电视码登录。
