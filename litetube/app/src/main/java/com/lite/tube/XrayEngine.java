package com.lite.tube;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;

/**
 * Xray-core 内核：以 libxray.so 形式随 APK 分发，运行时作为子进程监听 127.0.0.1:10809（HTTP 入站）。
 * 全协议支持（tcp / ws / grpc / httpupgrade / xhttp / h2，tls / reality）。
 *
 * 体积换兼容性：每个 ABI 一份压缩后的 xray（约 12.5 MB/签名），所以按 ABI 拆包。
 */
final class XrayEngine {
    private static Process proc;

    private XrayEngine() {
    }

    static boolean available(Context ctx) {
        return binary(ctx).exists();
    }

    private static File binary(Context ctx) {
        return new File(ctx.getApplicationInfo().nativeLibraryDir, "libxray.so");
    }

    /** 成功返回 null，失败返回给用户看的原因。 */
    static synchronized String start(Context ctx, String link) {
        stop(ctx);
        File bin = binary(ctx);
        if (!bin.exists()) return "这个 APK 里没有 Xray 二进制（本地构建时忘了跑 scripts/fetch-xray.sh）";
        try {
            VlessParser.Node n = VlessParser.parse(link);
            if (n == null) return "链接无法解析";
            String ip = VlessParser.resolve(n.host);

            File dir = ctx.getFilesDir();
            File cfg = new File(dir, "x.json");
            FileOutputStream fo = new FileOutputStream(cfg);
            fo.write(XrayConfig.build(n, ip, Tunnel.PORT).getBytes("UTF-8"));
            fo.close();

            ProcessBuilder pb = new ProcessBuilder("/system/bin/sh", "-c",
                    "echo $$; exec \"$0\" run -c \"$1\"", bin.getAbsolutePath(), cfg.getAbsolutePath());
            pb.environment().put("XRAY_LOCATION_ASSET", dir.getAbsolutePath());
            pb.redirectErrorStream(true);
            Process p = pb.start();
            proc = p;

            final BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String first = r.readLine();
            try {
                sp(ctx).edit().putInt("pid", Integer.parseInt(first.trim())).apply();
            } catch (Exception ignored) {
            }
            final Process fp = p;
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        char[] b = new char[512];
                        while (r.read(b) != -1) {
                            // 丢弃输出，避免管道写满
                        }
                    } catch (IOException ignored) {
                    }
                }
            });
            t.setDaemon(true);
            t.start();

            for (int i = 0; i < 60; i++) {
                if (Tunnel.portOpen()) return null;
                if (!alive(fp)) break;
                sleep(100);
            }
            stop(ctx);
            return "Xray 内核没能起来（端口没打开）";
        } catch (Throwable e) {
            stop(ctx);
            String m = e.getMessage();
            return "Xray 内核启动异常：" + (m == null ? e.getClass().getSimpleName() : m);
        }
    }

    static synchronized void stop(Context ctx) {
        if (proc != null) {
            proc.destroy();
            proc = null;
        }
        SharedPreferences sp = sp(ctx);
        int pid = sp.getInt("pid", 0);
        if (pid > 0 && pid != android.os.Process.myPid()) {
            try {
                android.os.Process.killProcess(pid);
            } catch (Throwable ignored) {
            }
        }
        sp.edit().remove("pid").apply();
    }

    static synchronized boolean isRunning() {
        return proc != null && alive(proc);
    }

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences("lt", Context.MODE_PRIVATE);
    }

    private static boolean alive(Process p) {
        try {
            p.exitValue();
            return false;
        } catch (IllegalThreadStateException e) {
            return true;
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }
}
