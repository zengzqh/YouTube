package com.lite.tube;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;

/**
 * 本地代理引擎门面（纯 Java 轻量版，替代原 XrayManager / libxray.so 内核）。
 * 对外接口保持一致：start / stop / isRunning / latency，供 MainActivity、
 * SettingsActivity、Importer、WebProxy 调用。WebView 侧仍走127.0.0.1:10809。
 */
public final class ProxyEngine {
    /** WebView 面向的本地代理端口。 */
    public static final int PORT = LocalHttpProxy.DEFAULT_PORT;

    private static LocalHttpProxy proxy;
    private static String lastError = "";

    private ProxyEngine() {
    }

    /** 启动本地代理（内部先 stop 清理旧版残留进程）。 */
    public static synchronized boolean start(Context ctx, String link) {
        stop(ctx);
        ProxyNode n = ProxyNode.parse(link);
        if (n == null) {
            lastError = "无法识别的节点链接";
            return false;
        }
        String bad = n.unsupported();
        if (bad != null) {
            lastError = bad;
            return false;
        }
        try {
            LocalHttpProxy p = new LocalHttpProxy(n);
            p.start();
            proxy = p;
            lastError = "";
            return true;
        } catch (Throwable e) {
            lastError = "启动失败: " + e;
            return false;
        }
    }

    public static synchronized void stop(Context ctx) {
        if (proxy != null) {
            try {
                proxy.stop();
            } catch (Throwable ignored) {
            }
            proxy = null;
        }
        try {
            // 清理旧版（xray 内核）可能残留的子进程与 pid 记录
            SharedPreferences sp = ctx.getSharedPreferences("lt", Context.MODE_PRIVATE);
            int pid = sp.getInt("pid", 0);
            if (pid > 0 && pid != android.os.Process.myPid()) {
                android.os.Process.killProcess(pid);
            }
            sp.edit().remove("pid").apply();
        } catch (Throwable ignored) {
        }
    }

    public static synchronized boolean isRunning() {
        return proxy != null && proxy.alive();
    }

    /** 最近一次启动失败的原因（用于界面提示）。 */
    public static String error() {
        return lastError;
    }

    /** 经本地代理访问 gstatic 测延迟；不可用返回 -1。 */
    public static int latency() {
        try {
            long t = System.currentTimeMillis();
            Proxy px = new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", PORT));
            HttpURLConnection c = (HttpURLConnection) new URL("https://www.gstatic.com/generate_204")
                    .openConnection(px);
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            int code = c.getResponseCode();
            c.disconnect();
            return (code == 204 || code == 200) ? (int) (System.currentTimeMillis() - t) : -1;
        } catch (IOException e) {
            return -1;
        }
    }
}
