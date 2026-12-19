package com.lite.tube;

import android.content.Context;
import android.content.Intent;
import android.net.ProxyInfo;
import android.os.Handler;
import android.os.Looper;
import android.webkit.WebView;

import androidx.webkit.ProxyConfig;
import androidx.webkit.ProxyController;
import androidx.webkit.WebViewFeature;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.Executor;

/**
 * 让 WebView 走本地 VLESS 内核（VlessProxy）的 HTTP 代理。
 *
 * 三条路，从强到弱：
 *  1. 官方 ProxyController（WebView ≥ 78 / AndroidX webkit）—— 最稳；
 *  2. 反射向 Chromium 的 ProxyChangeListener 发 PROXY_CHANGE 广播（老 WebView，Android 6 自带的那种）；
 *     这条路的坑：接收器是在网络栈初始化时才注册的，早发等于白发，所以要重复发几次；
 *  3. 以上都不灵时不靠 WebView 的代理：见 MainActivity 的 shouldInterceptRequest 请求拦截。
 */
public final class WebProxy {
    private static final String HOST = "127.0.0.1";

    private WebProxy() {
    }

    /** WebView 是否支持官方 ProxyController（= WebView 是否够新）。 */
    public static boolean supported() {
        try {
            return WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 必须在创建第一个 WebView 之前调用，老 WebView 初始化时会读取这些属性。 */
    public static void setProps(boolean on) {
        String[] keys = {"http.proxyHost", "https.proxyHost"};
        String[] ports = {"http.proxyPort", "https.proxyPort"};
        for (int i = 0; i < 2; i++) {
            if (on) {
                System.setProperty(keys[i], HOST);
                System.setProperty(ports[i], String.valueOf(VlessProxy.PORT));
            } else {
                System.clearProperty(keys[i]);
                System.clearProperty(ports[i]);
            }
        }
    }

    /** 在 WebView 已创建之后应用/取消代理，完成后回调 done（可能在任意线程）。 */
    public static void apply(Context ctx, boolean on, WebView ignored, final Runnable done) {
        setProps(on);
        if (supported()) {
            try {
                Executor ex = new Executor() {
                    @Override
                    public void execute(Runnable r) {
                        r.run();
                    }
                };
                ProxyController pc = ProxyController.getInstance();
                if (on) {
                    pc.setProxyOverride(new ProxyConfig.Builder()
                            .addProxyRule(HOST + ":" + VlessProxy.PORT).build(), ex, done);
                } else {
                    pc.clearProxyOverride(ex, done);
                }
                return;
            } catch (Throwable ignoredErr) {
                // 落到老路
            }
        }
        // 老 WebView：先发一次，再在接下来几秒里补发，覆盖“网络栈后注册接收器”的情况
        try {
            legacy(ctx, on);
        } catch (Throwable ignoredErr) {
        }
        final Context app = ctx.getApplicationContext();
        final Handler h = new Handler(Looper.getMainLooper());
        final long[] delays = {250, 800, 1800, 3500};
        for (final long d : delays) {
            h.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (!VlessProxy.isRunning() && !VlessProxy.wanted()) return;
                    try {
                        legacy(app, true);
                    } catch (Throwable ignored) {
                    }
                }
            }, d);
        }
        done.run();
    }

    /** 页面事件（开始加载 / 加载完成）时再补发一次，老 WebView 需要这个。 */
    public static void nudge(Context ctx) {
        if (supported()) return;
        try {
            legacy(ctx.getApplicationContext(), true);
        } catch (Throwable ignored) {
        }
    }

    /** 描述当前能用的方式，给设置页/自检看。 */
    public static String describe() {
        return supported() ? "官方 ProxyController" : "老 WebView（广播反射，可能失效）";
    }

    private static void legacy(Context ctx, boolean on) throws Exception {
        Context app = ctx.getApplicationContext();
        Field f = Class.forName("android.app.Application").getDeclaredField("mLoadedApk");
        f.setAccessible(true);
        Object apk = f.get(app);
        Field rf = Class.forName("android.app.LoadedApk").getDeclaredField("mReceivers");
        rf.setAccessible(true);
        Map<?, ?> receivers = (Map<?, ?>) rf.get(apk);
        Intent i = new Intent("android.intent.action.PROXY_CHANGE");
        if (on) i.putExtra("proxy", ProxyInfo.buildDirectProxy(HOST, VlessProxy.PORT));
        boolean sent = false;
        synchronized (receivers) {
            for (Object inner : receivers.values()) {
                if (!(inner instanceof Map)) continue;
                for (Object rec : ((Map<?, ?>) inner).keySet()) {
                    Class<?> c = rec.getClass();
                    String name = c.getName();
                    if (!name.contains("ProxyChangeListener")) continue;
                    Method m = findOnReceive(c);
                    if (m == null) continue;
                    m.setAccessible(true);
                    m.invoke(rec, app, i);
                    sent = true;
                }
            }
        }
        if (!sent) throw new IllegalStateException("没有找到 ProxyChangeListener 接收器");
    }

    private static Method findOnReceive(Class<?> c) {
        for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
            for (Method m : k.getDeclaredMethods()) {
                if (!"onReceive".equals(m.getName())) continue;
                Class<?>[] p = m.getParameterTypes();
                if (p.length == 2 && p[0].isAssignableFrom(Context.class) && p[1] == Intent.class) return m;
                if (p.length == 2 && Context.class.isAssignableFrom(p[0]) && p[1] == Intent.class) return m;
            }
        }
        return null;
    }
}
