package com.lite.tube;

import android.content.Context;
import android.content.SharedPreferences;

/** 所有设置都存在一个很小的 SharedPreferences 里。 */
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

    /** 每次改动 +1，MainActivity 回到前台时据此决定是否重新加载页面。 */
    public int rev() {
        return sp.getInt("rev", 0);
    }

    private void bump(SharedPreferences.Editor e) {
        e.putInt("rev", rev() + 1).apply();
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
}
