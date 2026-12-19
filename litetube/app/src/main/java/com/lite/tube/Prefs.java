package com.lite.tube;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.List;

/** 所有设置都存在一个很小的 SharedPreferences 里（节点只存 vless 原始链接）。 */
public final class Prefs {
    public static final String[] UA_NAMES = {"Cobalt (安卓TV)", "PS4", "Tizen (三星)"};
    public static final String[] UAS = {
            "Mozilla/5.0 (Linux; Android 7.1.2) Cobalt/22.lts.3.306369-gold (unlike Gecko) v8/8.8.278.8-jit gles Starboard/13, Android_ATV_Mediatek_2020/Unknown (Xiaomi, MiTV) Wired",
            "Mozilla/5.0 (PlayStation; PlayStation 4/12.00) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/15.0 Safari/605.1.15",
            "Mozilla/5.0 (SMART-TV; LINUX; Tizen 6.5) AppleWebKit/537.36 (KHTML, like Gecko) 85.0.4183.93/6.5 TV Safari/537.36"
    };

    private final SharedPreferences sp;

    public Prefs(Context c) {
        sp = c.getApplicationContext().getSharedPreferences("lt", Context.MODE_PRIVATE);
    }

    /** 每次改动 +1，MainActivity 回到前台时据此决定是否重启代理/刷新页面。 */
    public int rev() {
        return sp.getInt("rev", 0);
    }

    private void bump(SharedPreferences.Editor e) {
        e.putInt("rev", rev() + 1).apply();
    }

    public List<String> nodes() {
        ArrayList<String> l = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(sp.getString("nodes", "[]"));
            for (int i = 0; i < a.length(); i++) l.add(a.getString(i));
        } catch (Exception ignored) {
        }
        return l;
    }

    public void saveNodes(List<String> l, int sel) {
        JSONArray a = new JSONArray();
        for (String s : l) a.put(s);
        if (sel >= l.size()) sel = l.size() - 1;
        if (sel < 0) sel = 0;
        bump(sp.edit().putString("nodes", a.toString()).putInt("sel", sel));
    }

    /** 返回新增数量（按链接去重）。 */
    public int addNodes(List<String> links) {
        List<String> cur = nodes();
        int added = 0;
        for (String s : links) {
            if (!cur.contains(s)) {
                cur.add(s);
                added++;
            }
        }
        saveNodes(cur, selected());
        return added;
    }

    public int selected() {
        int n = nodes().size();
        int s = sp.getInt("sel", 0);
        return (s < 0 || s >= n) ? 0 : s;
    }

    public void select(int i) {
        bump(sp.edit().putInt("sel", i));
    }

    public boolean proxyOn() {
        return sp.getBoolean("proxy", true);
    }

    public void setProxyOn(boolean b) {
        bump(sp.edit().putBoolean("proxy", b));
    }

    public boolean tvMode() {
        return sp.getBoolean("tv", BuildConfig.IS_TV);
    }

    public void setTvMode(boolean b) {
        bump(sp.edit().putBoolean("tv", b));
    }

    public int ua() {
        return sp.getInt("ua", 0);
    }

    public void setUa(int i) {
        bump(sp.edit().putInt("ua", i % UAS.length));
    }

    /** 代理方式：0 自动，1 只用系统/WebView 代理，2 强制请求拦截（老 WebView 兜底）。 */
    public static final String[] MODE_NAMES = {"自动", "系统代理", "请求拦截"};

    public int proxyMode() {
        int m = sp.getInt("pmode", 0);
        return (m < 0 || m >= MODE_NAMES.length) ? 0 : m;
    }

    public void setProxyMode(int m) {
        bump(sp.edit().putInt("pmode", m % MODE_NAMES.length));
    }

    /** 内核：0 自动（Xray 优先，失败自动回退纯 Java），1 只用 Xray，2 只用极轻纯 Java。 */
    public static final int ENGINE_AUTO = 0, ENGINE_XRAY = 1, ENGINE_JAVA = 2;

    public int engine() {
        int e = sp.getInt("engine", ENGINE_AUTO);
        return (e < ENGINE_AUTO || e > ENGINE_JAVA) ? ENGINE_AUTO : e;
    }

    public void setEngine(int e) {
        bump(sp.edit().putInt("engine", e));
    }

    public String sub() {
        return sp.getString("sub", "");
    }

    public void setSub(String s) {
        sp.edit().putString("sub", s).apply();
    }
}
