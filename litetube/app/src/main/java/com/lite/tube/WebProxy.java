package com.lite.tube;

import android.content.Context;
import android.content.Intent;
import android.net.ProxyInfo;
import android.webkit.WebView;

import androidx.webkit.ProxyConfig;
import androidx.webkit.ProxyController;
import androidx.webkit.WebViewFeature;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.Executor;

/**
 * 让 WebView 走本地代理（127.0.0.1:10809，ProxyEngine）。
 * - 新版 WebView：官方 ProxyController
 * - 老版 WebView（Android 6 自带）：系统属性 + 向 Chromium 的 ProxyChangeListener 发广播
 */
public final class WebProxy {
    private static final String HOST = "127.0.0.1";

    private WebProxy() {
    }

    /** 必须在创建第一个 WebView 之前调用，老 WebView 初始化时会读取这些属性。 */
    public static void setProps(boolean on) {
        String[] keys = {"http.proxyHost", "https.proxyHost"};
        String[] ports = {"http.proxyPort", "https.proxyPort"};
        for (int i = 0; i < 2; i++) {
            if (on) {
                System.setProperty(keys[i], HOST);
                System.setProperty(ports[i], String.valueOf(ProxyEngine.PORT));
            } else {
                System.clearProperty(keys[i]);
                System.clearProperty(ports[i]);
            }
        }
    }

    /** 在 WebView 已创建之后应用/取消代理，完成后回调 done（可能在任意线程）。 */
    public static void apply(Context ctx, boolean on, WebView ignored, final Runnable done) {
        setProps(on);
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
                Executor ex = new Executor() {
                    @Override
                    public void execute(Runnable r) {
                        r.run();
                    }
                };
                ProxyController pc = ProxyController.getInstance();
                if (on) {
                    pc.setProxyOverride(new ProxyConfig.Builder()
                            .addProxyRule(HOST + ":" + ProxyEngine.PORT).build(), ex, done);
                } else {
                    pc.clearProxyOverride(ex, done);
                }
                return;
            }
        } catch (Throwable ignoredErr) {
        }
        try {
            legacy(ctx, on);
        } catch (Throwable ignoredErr) {
        }
        done.run();
    }

    private static void legacy(Context ctx, boolean on) throws Exception {
        Context app = ctx.getApplicationContext();
        Field f = Class.forName("android.app.Application").getDeclaredField("mLoadedApk");
        f.setAccessible(true);
        Object apk = f.get(app);
        Field rf = Class.forName("android.app.LoadedApk").getDeclaredField("mReceivers");
        rf.setAccessible(true);
        Map<?, ?> receivers = (Map<?, ?>) rf.get(apk);
        for (Object inner : receivers.values()) {
            for (Object rec : ((Map<?, ?>) inner).keySet()) {
                Class<?> c = rec.getClass();
                if (c.getName().contains("ProxyChangeListener")) {
                    Method m = c.getDeclaredMethod("onReceive", Context.class, Intent.class);
                    m.setAccessible(true);
                    Intent i = new Intent("android.intent.action.PROXY_CHANGE");
                    if (on) i.putExtra("proxy", ProxyInfo.buildDirectProxy(HOST, ProxyEngine.PORT));
                    m.invoke(rec, app, i);
                }
            }
        }
    }
}
