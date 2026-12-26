import { useState } from "react";
import { SOURCE_ZIP_B64 } from "./sourceZip";

function downloadZip() {
  const bin = atob(SOURCE_ZIP_B64);
  const bytes = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
  const url = URL.createObjectURL(new Blob([bytes], { type: "application/zip" }));
  const a = document.createElement("a");
  a.href = url;
  a.download = "LiteTube-android-source.zip";
  a.click();
  setTimeout(() => URL.revokeObjectURL(url), 2000);
}

const features = [
  ["🪶", "极致轻量", "纯 Java + 系统 WebView，无 AppCompat / Kotlin / 原生库，没有子进程。APK 约 90 KB，启动即用。"],
  ["🔑", "电视码登录", "TV 界面使用 YouTube 官方“输入代码”登录：电视显示代码，手机打开 youtube.com/activate 输入即可。"],
  ["🚫", "去广告", "剔除 adPlacements / playerAds / adSlots，屏蔽广告请求，自动跳过残留贴片，隐藏推广位。"],
  ["🧹", "不膨胀", "启动/退出时检查缓存，超限自动清理且不影响登录；设置只有界面模式、UA、清缓存。"],
  ["🎮", "遥控器适配", "方向键 / 确认键由 YouTube TV 页面处理；返回键=返回；菜单键或长按返回键=打开设置。"],
  ["📺", "打不开就换标识", "设置里可切换 TV 界面标识（Cobalt / PS4 / Tizen），并直接显示当前 WebView 版本，白屏时不用猜。"],
  ["📦", "手机 + TV 两个版本", "同一份源码两个 flavor：phone 与 tv，共 4 个 APK（没有原生库，四个包内容一致）。"],
  ["🔌", "不含代理", "应用不做任何翻墙：YouTube 必须能直连（路由器科学上网或系统级代理 App）。旧版本 v1.1~v1.3 保留了内置代理。"],
];

const keys = [
  ["方向键 / 确认", "在 YouTube TV 界面中移动、选择"],
  ["返回键（短按）", "页面返回；首页再按会弹出退出确认"],
  ["菜单键 / 长按返回键", "打开 LiteTube 设置（界面模式、TV 标识、清缓存、退出）"],
  ["设置页", "所有按钮可聚焦，高亮为红色"],
];

const tree = `LiteTube/                      ← 整个目录推到 GitHub 仓库根
├─ .github/workflows/build-apk.yml   GitHub Actions：打包 4 个 APK → 可选发 Release
├─ settings.gradle / build.gradle / gradle.properties
└─ app/
   ├─ build.gradle                   minSdk 23，flavor: phone / tv，ABI 拆包（保持 4 个包名）
   └─ src/main/
      ├─ AndroidManifest.xml         同时声明 LAUNCHER 与 LEANBACK_LAUNCHER
      ├─ assets/ads.js               去广告脚本
      ├─ res/drawable/               矢量图标 + TV banner
      └─ java/com/lite/tube/
         ├─ MainActivity.java        WebView、遥控器按键、广告注入、UA / 首页
         ├─ SettingsActivity.java    界面模式 / TV 标识 / 清缓存 / 退出
         ├─ AdBlock.java             广告域名拦截 + 脚本注入
         ├─ Prefs.java               极小的设置存储
         ├─ Janitor.java             缓存体积检测与清理
         └─ Ui.java                  电视上可聚焦的高对比控件`;

const notes = [
  ["WebView 要够新", "Android 6 自带的 WebView 太旧，YouTube TV 页面可能白屏。请在应用商店把“Android System WebView”升级到较新版本（建议 ≥ 90）。打不开时在设置里切换“TV 界面标识(UA)”，设置页顶部会显示当前 WebView 版本。"],
  ["网络必须能直连", "本版本不含任何代理（1.4.0 已把 Xray / 纯 Java 内核、请求拦截、节点管理全部删掉）。YouTube 需要能直接访问：路由器科学上网或系统里另装代理 App 都可以。"],
  ["我还想要内置代理", "旧版本都还在：v1.1.0 / v1.2.0 是纯 Java 内核（~90 KB，tcp/ws + tls），v1.3.0 是 Xray 内核（~13 MB，REALITY / gRPC 可用）。同一签名，可覆盖安装。"],
  ["我没法替你编译", "这份源码无法在此环境里实际编译与真机测试，请通过 GitHub Actions 构建。若构建报错，把日志贴给我，我来修。"],
  ["去广告会过时", "YouTube 改版后广告字段可能变化，届时只需更新 assets/ads.js，无需改 Java。"],
  ["手机版登录", "手机版默认 m.youtube.com（Google 网页登录，偶尔被拒）。失败时在设置里切到“TV 界面”，用电视码登录。"],
  ["签名", "不配置也能出包（自动生成并缓存密钥）。想长期覆盖安装，请在仓库 Secrets 添加 KS_BASE64 / KS_PASS / KS_ALIAS。"],
];

export default function App() {
  const [copied, setCopied] = useState(false);

  return (
    <div className="min-h-screen bg-neutral-950 text-neutral-200">
      {/* Hero */}
      <header className="relative overflow-hidden border-b border-white/5">
        <div className="absolute inset-0 bg-[radial-gradient(ellipse_at_top,rgba(230,33,23,0.25),transparent_60%)]" />
        <div className="relative mx-auto max-w-5xl px-6 py-16 sm:py-24">
          <div className="mb-6 flex items-center gap-3">
            <div className="flex h-12 w-12 items-center justify-center rounded-xl bg-red-600 shadow-lg shadow-red-900/40">
              <div className="ml-1 h-0 w-0 border-y-[9px] border-l-[15px] border-y-transparent border-l-white" />
            </div>
            <span className="text-2xl font-bold tracking-tight text-white">LiteTube</span>
          </div>
          <h1 className="text-4xl font-extrabold leading-tight text-white sm:text-5xl">
            轻量 YouTube 客户端
            <br />
            <span className="text-red-500">手机版 + 小米电视版</span>
          </h1>
          <p className="mt-5 max-w-2xl text-lg text-neutral-400">
            Android 6.0+，纯 Java + 系统 WebView，APK 约 90 KB；电视码登录，遥控器友好，去广告，不占空间。
            不含任何代理（设备网络需能直连 YouTube）。下载源码 → 推到 GitHub → 一键 Actions 打包成 APK。
          </p>
          <div className="mt-8 flex flex-wrap items-center gap-3">
            <button
              onClick={downloadZip}
              className="rounded-xl bg-red-600 px-6 py-3 font-semibold text-white shadow-lg shadow-red-900/40 transition hover:bg-red-500 focus:outline-none focus:ring-4 focus:ring-red-400/50"
            >
              ⬇ 下载 Android 源码 (zip · 45 KB)
            </button>
            <span className="text-sm text-neutral-500">含 GitHub 工作流、README、全部 Java 源码</span>
          </div>
          <div className="mt-8 flex flex-wrap gap-2 text-xs">
            {["Android 6.0+", "小米电视", "90 KB", "纯 Java", "无广告", "不含代理"].map((t) => (
              <span key={t} className="rounded-full border border-white/10 bg-white/5 px-3 py-1 text-neutral-300">
                {t}
              </span>
            ))}
          </div>
        </div>
      </header>

      <main className="mx-auto max-w-5xl space-y-20 px-6 py-16">
        {/* Steps */}
        <section>
          <h2 className="mb-6 text-2xl font-bold text-white">三步打包 APK</h2>
          <div className="grid gap-4 sm:grid-cols-3">
            {[
              ["1", "建仓库并上传", "解压 zip，把里面所有文件（含隐藏的 .github 目录）推到你的 GitHub 仓库根目录。"],
              ["2", "运行工作流", "打开仓库 Actions → Build APK → Run workflow。推送到 main 分支也会自动触发。"],
              ["3", "下载 APK", "运行结束后，在页面底部 Artifacts → LiteTube-apks 下载。填 release_tag 还会自动发 Release。"],
            ].map(([n, t, d]) => (
              <div key={n} className="rounded-2xl border border-white/10 bg-white/[0.03] p-5">
                <div className="mb-3 flex h-8 w-8 items-center justify-center rounded-full bg-red-600 text-sm font-bold text-white">{n}</div>
                <h3 className="font-semibold text-white">{t}</h3>
                <p className="mt-1 text-sm text-neutral-400">{d}</p>
              </div>
            ))}
          </div>

          <div className="mt-6 overflow-hidden rounded-2xl border border-white/10">
            <table className="w-full text-left text-sm">
              <thead className="bg-white/5 text-neutral-400">
                <tr>
                  <th className="px-4 py-3">产物</th>
                  <th className="px-4 py-3">适用</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-white/5">
                {[
                  ["app-tv-armeabi-v7a-release.apk", "小米电视 / Android 6 电视（32 位，最常用）"],
                  ["app-tv-arm64-v8a-release.apk", "64 位电视盒子"],
                  ["app-phone-armeabi-v7a-release.apk", "旧手机（32 位）"],
                  ["app-phone-arm64-v8a-release.apk", "现代手机（64 位）"],
                ].map(([f, d]) => (
                  <tr key={f}>
                    <td className="px-4 py-3 font-mono text-xs text-red-300">{f}</td>
                    <td className="px-4 py-3 text-neutral-300">{d}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <p className="mt-3 text-sm text-neutral-500">
            四个包内容完全一致（没有原生库），按名字装哪个都行。前提：设备本身要能访问 YouTube。
            最新版本在 <a className="text-red-300 underline" href="https://github.com/zengzqh/YouTube/releases/latest">Releases</a>。
          </p>
        </section>

        {/* Features */}
        <section>
          <h2 className="mb-6 text-2xl font-bold text-white">功能</h2>
          <div className="grid gap-4 sm:grid-cols-2">
            {features.map(([icon, t, d]) => (
              <div key={t} className="flex gap-4 rounded-2xl border border-white/10 bg-white/[0.03] p-5">
                <div className="text-3xl">{icon}</div>
                <div>
                  <h3 className="font-semibold text-white">{t}</h3>
                  <p className="mt-1 text-sm leading-relaxed text-neutral-400">{d}</p>
                </div>
              </div>
            ))}
          </div>
        </section>

        {/* Flow */}
        <section>
          <h2 className="mb-6 text-2xl font-bold text-white">安装 & 登录流程</h2>
          <div className="grid gap-6 md:grid-cols-2">
            <div className="rounded-2xl border border-white/10 bg-white/[0.03] p-6">
              <h3 className="mb-4 font-semibold text-white">① 装上就能看</h3>
              <ol className="space-y-3 text-sm text-neutral-300">
                {[
                  "把 app-tv-armeabi-v7a-release.apk 拷到电视（U 盘 / 当贝市场 / adb install）并安装。",
                  "打开即进入 YouTube TV 界面，没有账号密码、没有节点要填。",
                  "前提：这台电视的网络已经能访问 YouTube（路由器科学上网或系统里另装代理 App）。",
                  "打不开/白屏时：升级“Android System WebView”，或在设置里切换 TV 界面标识。",
                ].map((s, i) => (
                  <li key={i} className="flex gap-3">
                    <span className="mt-0.5 flex h-5 w-5 shrink-0 items-center justify-center rounded-full bg-red-600/80 text-xs text-white">{i + 1}</span>
                    {s}
                  </li>
                ))}
              </ol>
            </div>
            <div className="rounded-2xl border border-white/10 bg-white/[0.03] p-6">
              <h3 className="mb-4 font-semibold text-white">② Google 电视码登录</h3>
              <ol className="space-y-3 text-sm text-neutral-300">
                {[
                  "在 YouTube TV 界面选择“登录”。",
                  "电视屏幕显示一串代码。",
                  "手机浏览器打开 youtube.com/activate（需能访问 Google）。",
                  "输入代码并授权，电视自动完成登录，登录状态保存在 WebView 里。",
                ].map((s, i) => (
                  <li key={i} className="flex gap-3">
                    <span className="mt-0.5 flex h-5 w-5 shrink-0 items-center justify-center rounded-full bg-red-600/80 text-xs text-white">{i + 1}</span>
                    {s}
                  </li>
                ))}
              </ol>
            </div>
          </div>
        </section>

        {/* Remote */}
        <section>
          <h2 className="mb-6 text-2xl font-bold text-white">遥控器按键</h2>
          <div className="overflow-hidden rounded-2xl border border-white/10">
            <table className="w-full text-left text-sm">
              <tbody className="divide-y divide-white/5">
                {keys.map(([k, d]) => (
                  <tr key={k}>
                    <td className="whitespace-nowrap px-4 py-3 font-semibold text-white">{k}</td>
                    <td className="px-4 py-3 text-neutral-400">{d}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </section>

        {/* Architecture */}
        <section>
          <h2 className="mb-6 text-2xl font-bold text-white">工作原理</h2>
          <div className="rounded-2xl border border-white/10 bg-white/[0.03] p-6 text-sm leading-relaxed text-neutral-300">
            <p>
              App 本体只有一个 <b className="text-white">WebView</b>，加载 <code className="text-red-300">youtube.com/tv</code>（TV）或{" "}
              <code className="text-red-300">m.youtube.com</code>（手机），没有代理层，流量直接走设备网络。
              <code className="text-red-300">AdBlock</code> 在 <code className="text-red-300">shouldInterceptRequest</code> 里拦掉广告域名；
              去广告脚本在新 WebView 用 <code className="text-red-300">DOCUMENT_START_SCRIPT</code> 注入，
              老 WebView（不支持该特性）由 App 自己拉一次 HTML、在 <code className="text-red-300">&lt;head&gt;</code> 里塞入脚本再交回去。
              整个 APK 只有六个 Java 文件，没有原生库、没有子进程、没有常驻服务。
            </p>
          </div>
          <pre className="mt-4 overflow-x-auto rounded-2xl border border-white/10 bg-black/60 p-5 text-xs leading-relaxed text-neutral-300">{tree}</pre>
        </section>

        {/* Notes */}
        <section>
          <h2 className="mb-6 text-2xl font-bold text-white">请务必阅读</h2>
          <div className="grid gap-4 sm:grid-cols-2">
            {notes.map(([t, d]) => (
              <div key={t} className="rounded-2xl border border-amber-500/20 bg-amber-500/5 p-5">
                <h3 className="font-semibold text-amber-300">{t}</h3>
                <p className="mt-1 text-sm leading-relaxed text-neutral-400">{d}</p>
              </div>
            ))}
          </div>
        </section>

        {/* CTA */}
        <section className="rounded-3xl border border-red-500/20 bg-gradient-to-br from-red-600/20 to-transparent p-8 text-center">
          <h2 className="text-2xl font-bold text-white">准备好了？</h2>
          <p className="mt-2 text-neutral-400">下载源码，推到 GitHub，跑一次 Actions 就有 APK。</p>
          <button
            onClick={() => {
              downloadZip();
              setCopied(true);
              setTimeout(() => setCopied(false), 2500);
            }}
            className="mt-5 rounded-xl bg-red-600 px-6 py-3 font-semibold text-white transition hover:bg-red-500 focus:outline-none focus:ring-4 focus:ring-red-400/50"
          >
            {copied ? "✓ 已开始下载" : "⬇ 下载 Android 源码"}
          </button>
        </section>
      </main>

      <footer className="border-t border-white/5 py-8 text-center text-xs text-neutral-600">
        LiteTube · 与 Google / YouTube 无关联 · 仅供个人学习使用
      </footer>
    </div>
  );
}
