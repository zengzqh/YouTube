# LiteTube

极简 YouTube 客户端（手机版 + 小米电视 / Android TV 版），Android 6.0+。
**不含代理**：只有 WebView 播放、去广告、电视码登录、遥控器适配，**APK 约 45 KB**。

```
.
├─ litetube/                 Android 源码（纯 Java，无 Kotlin / AppCompat / 原生库）
│  └─ app/                   TV / 手机两个 flavor
├─ src/ index.html …         本仓库根目录的展示页（React + Vite，源码以内嵌 zip 形式提供下载）
└─ .github/workflows/        构建 + 发版
```

## 下载

安装包在 [Releases](https://github.com/zengzqh/YouTube/releases)：

| 文件 | 说明 | 体积 |
|---|---|---|
| `app-tv-armeabi-v7a-release.apk` | **小米电视 / Android 6 电视（32 位，最常用）** | ~45 KB |
| `app-tv-arm64-v8a-release.apk` | 64 位电视 | ~45 KB |
| `app-phone-armeabi-v7a-release.apk` | 手机版 32 位 | ~45 KB |
| `app-phone-arm64-v8a-release.apk` | 手机版 64 位（现代手机） | ~45 KB |

> 四个包内容完全一致（没有原生库），按名字装哪个都行。
> **前提**：设备本身要能访问 YouTube —— 例如路由器已科学上网、或系统里另装了代理 App。
> 本应用不内置任何代理，也不使用 VpnService。

## 1.4.0：去掉内置代理

之前几个版本为了在“网络不可直连”的电视上直接看 YouTube，把 VLESS 客户端塞进了应用里（1.3.0 甚至带了一个 13 MB 的
Xray 内核）。这条路能通，但代价是体积、常驻内存和一整套只有自己懂的设置项。1.4.0 把它们全部删掉：

- 删除：Xray 内核与纯 Java 内核、本地 HTTP 代理（`127.0.0.1:10809`）、WebView 代理/广播/请求拦截三套兼容层、
  节点与订阅管理、扫码添加代理、内核切换、自检
- 保留：WebView 播放、去广告（`assets/ads.js`）、电视码登录、遥控器/长按返回、UA 切换、缓存清理
- 代码从 ~3900 行降到 ~700 行，APK 从 13 MB 降到 **45 KB**，没有子进程、没有原生库

还想用带代理的版本？旧 Release 都留着：

| 版本 | 内核 | APK |
|---|---|---|
| [v1.1.0](https://github.com/zengzqh/YouTube/releases/tag/v1.1.0) | 纯 Java VLESS（tcp/ws + tls/none） | ~80 KB |
| [v1.2.0](https://github.com/zengzqh/YouTube/releases/tag/v1.2.0) | 同上 + 老 WebView 请求拦截兜底 + 自检 | ~90 KB |
| [v1.3.0](https://github.com/zengzqh/YouTube/releases/tag/v1.3.0) | Xray-core（REALITY / gRPC / XHTTP）+ 纯 Java 回退 | ~13 MB |

## 功能

- **电视码登录**：TV 界面用 YouTube 官方“输入代码”登录（电视显示代码 → 手机打开 `youtube.com/activate`）
- **去广告**：剔除 JSON 响应里的 `adPlacements` / `playerAds` / `adSlots`，屏蔽广告请求域名，自动跳过残留贴片
- **遥控器适配**：方向键/确认键交给 YouTube TV 页面；返回键 = 页面返回；**菜单键 或 长按返回键 = 打开设置**
- **UA 切换**：TV 界面打不开/白屏时，在设置里切换 TV 标识（Cobalt / PS4 / Tizen）
- **不膨胀**：启动/退出时检查缓存，超限自动清理，不影响登录

## 构建

不需要本地环境，用 GitHub Actions：

1. Actions → **Build APK** → Run workflow。
2. 想顺便出包到 Release：在 `release_tag` 里填 `v1.4.0` 之类的 tag，跑完就会生成带 4 个 APK 的 Release。
3. 只想要产物：跑完在该次运行页面底部 **Artifacts → LiteTube-apks** 下载。

本地构建（JDK 17 + Android SDK 34 + Gradle 8.7）：

```bash
cd litetube
gradle assembleTvRelease assemblePhoneRelease
```

## 使用

1. 电视上安装 TV 版 → 打开进入 YouTube TV 界面。
2. 选择登录 → 屏幕显示代码 → 手机访问 `youtube.com/activate` 输入。
3. 菜单键 / 长按返回键：切换界面模式、切换 TV 标识、清缓存、退出。

## 注意事项

- **WebView 版本**：Android 6 自带的 WebView 很旧，YouTube TV 页面需要较新的 Chromium。
  请通过应用商店把 “Android System WebView” 升级到较新版本（建议 ≥ 90）。
  设置页顶部会显示当前 WebView 的包名与版本，白屏时先看这一行。
- **网络**：应用本身不做任何翻墙，YouTube 必须能直连（路由器科学上网 / 系统级代理 App 均可）。
- **去广告会过时**：YouTube 改版后广告字段可能变化，届时只需更新 `assets/ads.js`，无需改 Java。
