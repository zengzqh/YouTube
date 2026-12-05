package com.lite.tube;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.URL;

/**
 * 以子进程方式运行 libxray.so（Xray-core），监听 127.0.0.1:10809 (HTTP)。
 * 不使用 VpnService，不需要任何系统授权，只有本应用的 WebView 走代理。
 */
public final class XrayManager {
    public static final int PORT = 10809;
    private static Process proc;

    private XrayManager() {
    }

    public static synchronized boolean start(Context ctx, String link) {
        stop(ctx);
        try {
            VlessParser.Node n = VlessParser.parse(link);
            if (n == null) return false;
            String ip = VlessParser.resolve(n.host);

            File dir = ctx.getFilesDir();
            File cfg = new File(dir, "x.json");
            FileOutputStream fo = new FileOutputStream(cfg);
            fo.write(VlessParser.config(n, ip, PORT).getBytes("UTF-8"));
            fo.close();

            File bin = new File(ctx.getApplicationInfo().nativeLibraryDir, "libxray.so");
            if (!bin.exists()) return false;

            // sh 先打印自己的 pid，再 exec 成 xray（pid 不变），便于异常退出后清理残留进程
            ProcessBuilder pb = new ProcessBuilder("/system/bin/sh", "-c",
                    "echo $$; exec \"$0\" run -c \"$1\"", bin.getAbsolutePath(), cfg.getAbsolutePath());
            pb.environment().put("XRAY_LOCATION_ASSET", dir.getAbsolutePath());
            pb.redirectErrorStream(true);
            final Process p = pb.start();
            proc = p;

            final BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String first = r.readLine();
            try {
                sp(ctx).edit().putInt("pid", Integer.parseInt(first.trim())).apply();
            } catch (Exception ignored) {
            }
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

            for (int i = 0; i < 50; i++) {
                if (portOpen()) return true;
                if (!alive(p)) break;
                sleep(100);
            }
            stop(ctx);
            return false;
        } catch (Throwable e) {
            stop(ctx);
            return false;
        }
    }

    public static synchronized void stop(Context ctx) {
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
        for (int i = 0; i < 15 && portOpen(); i++) sleep(100);
    }

    public static synchronized boolean isRunning() {
        // 注意：可能在主线程调用，不能做网络连接检测
        return proc != null && alive(proc);
    }

    /** 通过代理访问 generate_204，返回毫秒；失败 -1。 */
    public static int latency() {
        try {
            long t = System.currentTimeMillis();
            Proxy px = new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", PORT));
            HttpURLConnection c = (HttpURLConnection) new URL("https://www.gstatic.com/generate_204").openConnection(px);
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            int code = c.getResponseCode();
            c.disconnect();
            return (code == 204 || code == 200) ? (int) (System.currentTimeMillis() - t) : -1;
        } catch (Exception e) {
            return -1;
        }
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

    private static boolean portOpen() {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress("127.0.0.1", PORT), 200);
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            try {
                s.close();
            } catch (Exception ignored) {
            }
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }
}
