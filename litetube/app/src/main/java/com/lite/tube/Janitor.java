package com.lite.tube;

import android.content.Context;

import java.io.File;

/** 防止缓存膨胀：超过上限就清空缓存目录（不碰 Cookie / 登录信息）。 */
public final class Janitor {
    private Janitor() {
    }

    public static void run(Context c, long limitMb) {
        long limit = limitMb << 20;
        File data = new File(c.getApplicationInfo().dataDir);
        File[] dirs = {
                c.getCacheDir(),
                new File(data, "app_webview/Default/HTTP Cache"),
                new File(data, "app_webview/Default/Code Cache"),
                new File(data, "app_webview/Default/GPUCache"),
        };
        for (File d : dirs) {
            if (d.exists() && size(d) > limit) del(d, false);
        }
    }

    public static void clearAll(Context c) {
        del(c.getCacheDir(), false);
        File data = new File(c.getApplicationInfo().dataDir);
        del(new File(data, "app_webview/Default/HTTP Cache"), false);
        del(new File(data, "app_webview/Default/Code Cache"), false);
        del(new File(data, "app_webview/Default/GPUCache"), false);
    }

    private static long size(File f) {
        if (f.isFile()) return f.length();
        long s = 0;
        File[] l = f.listFiles();
        if (l != null) for (File x : l) s += size(x);
        return s;
    }

    private static void del(File f, boolean self) {
        File[] l = f.listFiles();
        if (l != null) for (File x : l) del(x, true);
        if (self) f.delete();
    }
}
