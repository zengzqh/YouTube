package com.lite.tube;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.webkit.WebViewCompat;

/** 设置页：界面模式、TV 标识、清缓存、退出。所有控件都可用遥控器聚焦。 */
public class SettingsActivity extends Activity {
    private Prefs prefs;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = new Prefs(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        build();
    }

    private void toast(final String s) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                Toast.makeText(SettingsActivity.this, s, Toast.LENGTH_LONG).show();
            }
        });
    }

    private void add(LinearLayout col, View v) {
        col.addView(v, Ui.row(this));
    }

    private void build() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(0xFF121212);
        sv.setFillViewport(true);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 32);
        col.setPadding(p, Ui.dp(this, 20), p, p);
        sv.addView(col);

        add(col, Ui.text(this, "LiteTube 设置", 26, 0xFFFF4E45));
        add(col, Ui.text(this, "界面：" + (prefs.tvMode() ? "TV（遥控器 + 电视码登录）" : "手机（触屏）")
                + "    " + webViewInfo(), 14, 0xFFAAAAAA));
        add(col, Ui.text(this, "本版本不含内置代理：设备需要能直接访问 YouTube"
                + "（例如路由器已科学上网，或系统里装了代理 App）。", 14, 0xFFAAAAAA));

        TextView first = Ui.btn(this, "▶ 返回播放", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        add(col, first);

        add(col, Ui.btn(this, "界面模式：" + (prefs.tvMode() ? "TV 界面（遥控器 + 电视码登录）" : "手机界面（触屏）"),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        prefs.setTvMode(!prefs.tvMode());
                        build();
                    }
                }));

        if (prefs.tvMode()) {
            add(col, Ui.btn(this, "TV 界面标识(UA)：" + Prefs.UA_NAMES[prefs.ua() % Prefs.UA_NAMES.length]
                    + "（打不开/白屏时切换）", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    prefs.setUa(prefs.ua() + 1);
                    build();
                }
            }));
            add(col, Ui.text(this, "TV 界面需要较新的 WebView。打不开/白屏时：先在应用商店把"
                    + "「Android System WebView」升级，再回来切换这里的标识。", 13, 0xFF888888));
        }

        add(col, Ui.btn(this, "🧹 清理缓存", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Janitor.clearAll(SettingsActivity.this);
                toast("缓存已清理（登录状态保留）");
            }
        }));

        add(col, Ui.btn(this, "⏻ 退出应用", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent i = new Intent(SettingsActivity.this, MainActivity.class);
                i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                i.putExtra("exit", true);
                startActivity(i);
            }
        }));

        setContentView(sv);
        first.requestFocus();
    }

    /** 当前 WebView 包与版本，白屏时最有用的一条信息。 */
    private String webViewInfo() {
        try {
            android.content.pm.PackageInfo pi = WebViewCompat.getCurrentWebViewPackage(this);
            if (pi == null) return "WebView：未知";
            return "WebView：" + pi.packageName + " " + pi.versionName;
        } catch (Throwable t) {
            return "WebView：未知";
        }
    }

    @Override
    public boolean onKeyDown(int k, KeyEvent e) {
        if (k == KeyEvent.KEYCODE_MENU) {
            finish();
            return true;
        }
        return super.onKeyDown(k, e);
    }
}
