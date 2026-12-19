package com.lite.tube;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

public class MainActivity extends Activity {
    private FrameLayout root;
    private WebView web;
    private TextView status;
    private Prefs prefs;
    private int appliedRev = -1;
    private String adJs = "";
    private boolean docStart;
    private boolean errored;
    private View customView;
    private WebChromeClient.CustomViewCallback customCb;
    private long downAt;
    private boolean longDone;
    private final Handler ui = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = new Prefs(this);
        Janitor.run(this, 48);

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        setContentView(root);

        // 老 WebView 初始化网络栈时读取系统属性，所以要在创建 WebView 之前设置
        WebProxy.setProps(prefs.proxyOn() && !prefs.nodes().isEmpty());
        adJs = AdBlock.script(this);
        buildWebView();

        status = new TextView(this);
        status.setTextColor(Color.WHITE);
        status.setTextSize(22);
        status.setGravity(Gravity.CENTER);
        status.setBackgroundColor(Color.BLACK);
        status.setPadding(40, 40, 40, 40);
        root.addView(status, new FrameLayout.LayoutParams(-1, -1));

        if (!BuildConfig.IS_TV) addGear();
        startFlow();
    }

    private void addGear() {
        TextView g = new TextView(this);
        g.setText("⚙");
        g.setTextColor(Color.WHITE);
        g.setTextSize(18);
        g.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0x99000000);
        g.setBackground(bg);
        g.setAlpha(0.5f);
        g.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openSettings();
            }
        });
        int s = Ui.dp(this, 36);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(s, s, Gravity.END | Gravity.CENTER_VERTICAL);
        lp.rightMargin = Ui.dp(this, 2);
        root.addView(g, lp);
    }

    private void say(String t) {
        status.setText(t);
        status.setVisibility(View.VISIBLE);
    }

    private void buildWebView() {
        web = new WebView(this);
        web.setBackgroundColor(Color.BLACK);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setAllowFileAccess(false);
        s.setSupportMultipleWindows(false);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);

        try {
            docStart = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT);
            if (docStart) {
                WebViewCompat.addDocumentStartJavaScript(web, adJs,
                        new HashSet<>(Arrays.asList("https://*.youtube.com")));
            }
        } catch (Throwable t) {
            docStart = false;
        }

        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (AdBlock.blocked(u)) return AdBlock.empty();
                if (!docStart && r.isForMainFrame() && "GET".equals(r.getMethod()) && isYt(u)) {
                    WebResourceResponse x = injectDoc(r);
                    if (x != null) return x;
                }
                return null;
            }

            @Override
            public void onPageStarted(WebView v, String url, android.graphics.Bitmap f) {
                if (!docStart) v.evaluateJavascript(adJs, null);
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                if (!docStart) v.evaluateJavascript(adJs, null);
                if (!errored) status.setVisibility(View.GONE);
                v.requestFocus();
            }

            @Override
            public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
                if (r.isForMainFrame()) {
                    errored = true;
                    say("网络错误，5 秒后重试…\n（菜单键 / 长按返回键 打开设置检查代理）");
                    ui.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            errored = false;
                            if (web != null) web.reload();
                        }
                    }, 5000);
                }
            }

            @Override
            public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail d) {
                recreate();
                return true;
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onShowCustomView(View v, CustomViewCallback cb) {
                if (customView != null) {
                    cb.onCustomViewHidden();
                    return;
                }
                customView = v;
                customCb = cb;
                root.addView(v, new FrameLayout.LayoutParams(-1, -1));
                web.setVisibility(View.GONE);
            }

            @Override
            public void onHideCustomView() {
                hideCustom();
            }

            @Override
            public void onCloseWindow(WebView w) {
                finish();
            }
        });

        root.addView(web, 0, new FrameLayout.LayoutParams(-1, -1));
    }

    private void hideCustom() {
        if (customView == null) return;
        root.removeView(customView);
        customView = null;
        if (customCb != null) customCb.onCustomViewHidden();
        web.setVisibility(View.VISIBLE);
    }

    private static boolean isYt(Uri u) {
        String h = u.getHost();
        return h != null && (h.equals("youtube.com") || h.endsWith(".youtube.com"));
    }

    /** 老 WebView 不支持“文档开始时注入脚本”：自己拉取页面 HTML，在 <head> 里塞入去广告脚本。 */
    private WebResourceResponse injectDoc(WebResourceRequest r) {
        HttpURLConnection c = null;
        try {
            URL url = new URL(r.getUrl().toString());
            Proxy px = ProxyEngine.isRunning()
                    ? new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", ProxyEngine.PORT))
                    : Proxy.NO_PROXY;
            c = (HttpURLConnection) url.openConnection(px);
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(15000);
            c.setReadTimeout(20000);
            for (Map.Entry<String, String> h : r.getRequestHeaders().entrySet()) {
                c.setRequestProperty(h.getKey(), h.getValue());
            }
            String ck = CookieManager.getInstance().getCookie(url.toString());
            if (ck != null) c.setRequestProperty("Cookie", ck);
            c.setRequestProperty("Accept-Encoding", "identity");
            int code = c.getResponseCode();
            List<String> sc = c.getHeaderFields().get("Set-Cookie");
            if (sc != null) for (String s : sc) CookieManager.getInstance().setCookie(url.toString(), s);
            String ct = c.getContentType();
            if (code != 200 || ct == null || !ct.contains("text/html")) return null;

            InputStream in = c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            String html = bo.toString("UTF-8");
            String tag = "<script>" + adJs + "</script>";
            int i = html.indexOf("<head");
            int j = i >= 0 ? html.indexOf('>', i) : -1;
            html = j >= 0 ? html.substring(0, j + 1) + tag + html.substring(j + 1) : tag + html;
            return new WebResourceResponse("text/html", "utf-8", new ByteArrayInputStream(html.getBytes("UTF-8")));
        } catch (Throwable t) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private String ua() {
        if (prefs.tvMode()) return Prefs.UAS[prefs.ua() % Prefs.UAS.length];
        return WebSettings.getDefaultUserAgent(this).replace("; wv", "").replace("Version/4.0 ", "");
    }

    private String home() {
        return prefs.tvMode() ? "https://www.youtube.com/tv" : "https://m.youtube.com/";
    }

    /** 启动 / 重启：本地代理 → 应用代理 → 加载 YouTube。 */
    private void startFlow() {
        appliedRev = prefs.rev();
        final boolean want = prefs.proxyOn();
        final List<String> nodes = prefs.nodes();
        final int sel = prefs.selected();
        if (want && nodes.isEmpty()) {
            say("还没有代理\n正在打开“添加代理”…\n（也可在设置中关闭代理直连）");
            ui.postDelayed(new Runnable() {
                @Override
                public void run() {
                    startActivity(new Intent(MainActivity.this, AddProxyActivity.class));
                }
            }, 800);
            return;
        }
        say("正在连接代理…");
        final Context app = getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final boolean ok = want ? ProxyEngine.start(app, nodes.get(sel)) : stopAndTrue(app);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing()) return;
                        WebProxy.apply(MainActivity.this, want && ok, web, new Runnable() {
                            @Override
                            public void run() {
                                runOnUiThread(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (ok) loadHome();
                                        else say("代理启动失败" + (ProxyEngine.error().isEmpty() ? "" : "\n" + ProxyEngine.error())
                                                + "\n请按菜单键 / 长按返回键打开设置，更换节点");
                                    }
                                });
                            }
                        });
                    }
                });
            }
        }).start();
    }

    private boolean stopAndTrue(Context c) {
        ProxyEngine.stop(c);
        return true;
    }

    private void loadHome() {
        if (web == null) return;
        errored = false;
        web.getSettings().setUserAgentString(ua());
        web.loadUrl(home());
        web.requestFocus();
    }

    private void openSettings() {
        startActivity(new Intent(this, SettingsActivity.class));
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (web != null && prefs.rev() != appliedRev) startFlow();
        if (web != null) web.onResume();
        if (web != null) web.requestFocus();
    }

    @Override
    protected void onPause() {
        if (web != null) web.onPause();
        super.onPause();
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if (i.getBooleanExtra("exit", false)) finish();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        if (k == KeyEvent.KEYCODE_MENU || k == KeyEvent.KEYCODE_SETTINGS) {
            if (e.getAction() == KeyEvent.ACTION_UP) openSettings();
            return true;
        }
        if (k == KeyEvent.KEYCODE_BACK) {
            if (e.getAction() == KeyEvent.ACTION_DOWN) {
                if (e.getRepeatCount() == 0) {
                    downAt = System.currentTimeMillis();
                    longDone = false;
                } else if (!longDone && System.currentTimeMillis() - downAt > 700) {
                    longDone = true;
                    openSettings();
                }
            } else if (e.getAction() == KeyEvent.ACTION_UP) {
                if (!longDone) onBackShort();
                longDone = false;
            }
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    private void onBackShort() {
        if (customView != null) {
            hideCustom();
            return;
        }
        if (status.getVisibility() == View.VISIBLE) {
            finish();
            return;
        }
        if (prefs.tvMode()) {
            // YouTube TV 界面用 Escape(27) 作为“返回”；在首页时它会弹出退出确认，确认后 window.close() → 退出
            web.evaluateJavascript("window.__ltKey&&window.__ltKey(27)", null);
        } else if (web.canGoBack()) {
            web.goBack();
        } else {
            finish();
        }
    }

    @Override
    public void onWindowFocusChanged(boolean f) {
        super.onWindowFocusChanged(f);
        if (f) {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        boolean fin = isFinishing();
        if (web != null) {
            root.removeView(web);
            web.destroy();
            web = null;
        }
        if (fin) {
            Janitor.run(this, 16);
            ProxyEngine.stop(getApplicationContext());
            super.onDestroy();
            android.os.Process.killProcess(android.os.Process.myPid());
            return;
        }
        super.onDestroy();
    }
}
