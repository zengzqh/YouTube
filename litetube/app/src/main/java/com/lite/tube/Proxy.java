package com.lite.tube;

import android.content.Context;

import java.io.OutputStream;

/**
 * 内核门面：决定用哪个引擎在 127.0.0.1:{@link Tunnel#PORT} 上开 HTTP 代理，并给设置页提供自检。
 * 上层（WebView 代理 / 请求拦截 / 测速）只跟本地端口打交道，所以换内核不用动它们。
 *
 *  - {@link XrayEngine}：Xray-core 子进程，全协议（tcp/ws/grpc/httpupgrade/xhttp/h2，tls/reality）；
 *  - {@link JavaEngine}：纯 Java 极轻内核（只支持 tcp/ws + tls/none），Xray 起不来时自动回退。
 */
public final class Proxy {
    private static volatile boolean wanted;
    private static volatile String engine = "";
    private static volatile String note = "";

    private Proxy() {
    }

    // ---------------------------------------------------------------- 生命周期

    /** 启动代理；成功返回 null，失败返回给用户看的原因。需在子线程调用。 */
    public static synchronized String start(Context ctx, String link) {
        stop(ctx);
        note = "";
        StringBuilder why = new StringBuilder();
        int pref = new Prefs(ctx).engine();
        if (pref != Prefs.ENGINE_JAVA) {
            String e = XrayEngine.start(ctx, link);
            if (e == null) {
                engine = "Xray";
                wanted = true;
                return null;
            }
            why.append("Xray：").append(e);
            XrayEngine.stop(ctx);
            if (pref == Prefs.ENGINE_XRAY) {   // 用户指定只用 Xray，不回退
                engine = "";
                note = why.toString();
                return why.toString();
            }
        }
        String e2 = JavaEngine.start(link);
        if (e2 == null) {
            engine = "纯 Java";
            if (why.length() > 0) note = why + "；已自动回退到纯 Java 内核";
            wanted = true;
            return null;
        }
        if (why.length() > 0) why.append("；");
        why.append("纯 Java：").append(e2);
        engine = "";
        return why.toString();
    }

    public static synchronized void stop(Context ctx) {
        wanted = false;
        XrayEngine.stop(ctx);
        JavaEngine.stop();
        engine = "";
    }

    public static boolean isRunning() {
        return XrayEngine.isRunning() || JavaEngine.isRunning();
    }

    /** 用户“希望”代理开着（WebView 代理的补发逻辑用）。 */
    public static boolean wanted() {
        return wanted;
    }

    /** 当前实际生效的内核名。 */
    public static String engine() {
        if (XrayEngine.isRunning()) return "Xray";
        if (JavaEngine.isRunning()) return "纯 Java";
        return engine;
    }

    /** 回退 / 证书降级之类的附加说明。 */
    public static String note() {
        return note;
    }

    static void setNote(String s) {
        note = s;
    }

    public static long connections() {
        return JavaEngine.isRunning() ? JavaEngine.connections() : -1;
    }

    public static String lastError() {
        return JavaEngine.lastError();
    }

    // ---------------------------------------------------------------- 自检

    /** 逐段自检，返回可直接显示在电视上的多行文本（子线程调用）。 */
    public static String selfTest() {
        StringBuilder sb = new StringBuilder();
        sb.append("内核：").append(engine().isEmpty() ? "未启动" : engine()).append('\n');
        if (!note.isEmpty()) sb.append("备注：").append(note).append('\n');

        if (!Tunnel.portOpen()) {
            sb.append("本地代理 127.0.0.1:").append(Tunnel.PORT).append("：没在监听\n");
            String err = JavaEngine.lastError();
            if (err != null && !err.isEmpty()) sb.append("最近错误：").append(err).append('\n');
            return sb.toString();
        }
        sb.append("本地代理 127.0.0.1:").append(Tunnel.PORT).append("：正常");
        long conns = connections();
        if (conns >= 0) sb.append("（已接连接 ").append(conns).append(" 个）");
        sb.append('\n');

        long t0 = System.currentTimeMillis();
        Tunnel.Session t = null;
        try {
            t = Tunnel.connect("www.gstatic.com", 443);
            long t1 = System.currentTimeMillis();
            OutputStream out = t.out;
            out.write(("GET /generate_204 HTTP/1.1\r\nHost: www.gstatic.com\r\n"
                    + "User-Agent: LiteTube\r\nConnection: close\r\n\r\n").getBytes("ISO-8859-1"));
            out.flush();
            StringBuilder line = new StringBuilder();
            int ch;
            while ((ch = t.in.read()) >= 0 && ch != '\n' && line.length() < 160) line.append((char) ch);
            sb.append("CONNECT 建链：成功（").append(t1 - t0).append(" ms）\n");
            sb.append("出站请求：").append(line.toString().trim())
                    .append("（往返 ").append(System.currentTimeMillis() - t0).append(" ms）\n");
        } catch (Exception e) {
            sb.append("出站失败：").append(Tunnel.msg(e)).append('\n');
            String le = JavaEngine.lastError();
            if (le != null && !le.isEmpty()) sb.append("最近错误：").append(le).append('\n');
            if (e.getMessage() != null && e.getMessage().contains("拒绝 CONNECT")) {
                sb.append("说明：节点/服务器连不通，或该节点类型当前内核不支持\n");
            }
        } finally {
            if (t != null) t.close();
        }
        return sb.toString();
    }
}
