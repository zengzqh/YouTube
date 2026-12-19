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

import java.util.List;

/** 设置页：节点选择、添加代理、开关、界面模式等。所有控件都可用遥控器聚焦。 */
public class SettingsActivity extends Activity {
    private Prefs prefs;
    /** 自检结果（重建界面也保留）。 */
    private String report = "";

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

    private static String engineName(int e) {
        return e == Prefs.ENGINE_XRAY ? "Xray" : e == Prefs.ENGINE_JAVA ? "极轻（纯 Java）" : "自动";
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
        List<String> nodes = prefs.nodes();
        int sel = prefs.selected();
        String cur = nodes.isEmpty() ? "无" : VlessParser.label(nodes.get(sel));
        String eng = Proxy.isRunning() ? Proxy.engine() : "未运行";
        add(col, Ui.text(this, "代理：" + (prefs.proxyOn() ? "开" : "关") + "    当前节点：" + cur
                + "    内核：" + eng, 15, 0xFFAAAAAA));
        if (!Proxy.note().isEmpty()) {
            add(col, Ui.text(this, "⚠ " + Proxy.note(), 13, 0xFFFFB74D));
        }
        if (!nodes.isEmpty() && !(Proxy.isRunning() && "Xray".equals(Proxy.engine()))
                && (prefs.engine() == Prefs.ENGINE_JAVA || !XrayEngine.available(this))) {
            String why = VlessParser.unsupported(VlessParser.parse(nodes.get(sel)));
            if (why != null) {
                add(col, Ui.text(this, "⚠ 当前节点纯 Java 内核不支持：" + why + "\n切到 Xray 内核即可。", 14, 0xFFFFB74D));
            }
        }
        if (!report.isEmpty()) {
            TextView rv = Ui.text(this, report, 13, 0xFF8AB4F8);
            rv.setTextIsSelectable(true);
            add(col, rv);
        }

        TextView first = Ui.btn(this, "▶ 返回播放", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        add(col, first);

        add(col, Ui.btn(this, "代理开关：" + (prefs.proxyOn() ? "开（点击关闭，直连）" : "关（点击开启）"),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        prefs.setProxyOn(!prefs.proxyOn());
                        build();
                    }
                }));

        add(col, Ui.btn(this, "代理方式：" + Prefs.MODE_NAMES[prefs.proxyMode()] + "（点击切换）",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        prefs.setProxyMode(prefs.proxyMode() + 1);
                        report = "";
                        build();
                    }
                }));
        add(col, Ui.text(this, "自动：WebView 支持官方代理就用它，否则改为请求拦截。\n"
                + "系统代理：只用 WebView 代理（老 WebView 可能无效）。\n"
                + "请求拦截：不依赖 WebView 代理，逐条请求自己转发（略慢，最稳）。", 13, 0xFF888888));

        add(col, Ui.btn(this, "内核：" + engineName(prefs.engine()) + "（点击切换）",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        prefs.setEngine((prefs.engine() + 1) % 3);
                        report = "";
                        build();
                    }
                }));
        add(col, Ui.text(this, "自动：优先用 Xray（全协议），起不来时自动回退纯 Java。\n"
                + "Xray：Xray-core 原生内核，支持 REALITY / gRPC / XHTTP，稳定但 APK 约 13 MB。\n"
                + "极轻：纯 Java 内核（省内存），只支持 tcp/ws + tls/none。\n"
                + "切换内核会在返回播放页后重新连接。", 13, 0xFF888888));

        add(col, Ui.btn(this, "🔍 自检（结果显示在上方）", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toast("自检中…");
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        final String r = environment() + "\n" + Proxy.selfTest();
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                report = r;
                                build();
                            }
                        });
                    }
                }).start();
            }
        }));

        add(col, Ui.btn(this, "＋ 添加代理（二维码 / 订阅链接）", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(SettingsActivity.this, AddProxyActivity.class));
            }
        }));

        if (!prefs.sub().isEmpty()) {
            add(col, Ui.btn(this, "↻ 更新订阅", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    toast("正在更新订阅…");
                    new Thread(new Runnable() {
                        @Override
                        public void run() {
                            toast(Importer.run(getApplicationContext(), prefs.sub()));
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    build();
                                }
                            });
                        }
                    }).start();
                }
            }));
        }

        add(col, Ui.btn(this, "⏱ 测试当前代理延迟", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!Proxy.isRunning()) {
                    toast("代理未运行（返回播放后会自动启动）");
                    return;
                }
                toast("测试中…");
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        int ms = Tunnel.latency();
                        toast(ms < 0 ? "代理不通 / 超时" : "延迟 " + ms + " ms");
                    }
                }).start();
            }
        }));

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

        add(col, Ui.text(this, "\n节点列表（点击选择，右侧删除）", 16, Color.WHITE));
        if (nodes.isEmpty()) add(col, Ui.text(this, "暂无节点，请先添加。", 15, 0xFF888888));
        for (int i = 0; i < nodes.size(); i++) {
            final int idx = i;
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.HORIZONTAL);
            TextView s = Ui.btn(this, (i == sel ? "● " : "○ ") + VlessParser.label(nodes.get(i)),
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            prefs.select(idx);
                            build();
                        }
                    });
            TextView d = Ui.btn(this, "删除", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    List<String> l = prefs.nodes();
                    l.remove(idx);
                    int ns = prefs.selected();
                    if (idx < ns) ns--;
                    prefs.saveNodes(l, ns);
                    build();
                }
            });
            r.addView(s, new LinearLayout.LayoutParams(0, -2, 1f));
            LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(-2, -2);
            dl.leftMargin = Ui.dp(this, 8);
            r.addView(d, dl);
            add(col, r);
        }

        setContentView(sv);
        first.requestFocus();
    }

    /** 汇总 WebView 侧的环境信息，配合内核自检一起显示。 */
    private String environment() {
        int mode = prefs.proxyMode();
        boolean intercept = mode == 2 || (mode == 0 && !WebProxy.supported());
        return "WebView 代理能力：" + WebProxy.describe()
                + "\n实际方式：" + (intercept ? "请求拦截（不依赖 WebView 代理）" : "系统/WebView 代理")
                + (Proxy.connections() >= 0 ? "\n已接连接：" + Proxy.connections() + " 个"
                : "\n已接连接：Xray 内核不统计");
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
