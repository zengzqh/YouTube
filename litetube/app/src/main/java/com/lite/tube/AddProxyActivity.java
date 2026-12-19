package com.lite.tube;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import java.util.EnumMap;
import java.util.Map;
import java.util.Random;

/**
 * 添加代理：电视上显示二维码 → 手机扫码 → 在网页里粘贴 vless 链接 / 订阅地址 → 发送到电视。
 * 手机版也可直接在下方输入框粘贴。
 */
public class AddProxyActivity extends Activity {
    private LanServer server;
    private TextView status;
    private EditText input;
    private final Handler ui = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);

        String token = String.valueOf(100000 + new Random().nextInt(900000));
        String url = null;
        try {
            server = new LanServer(token, new LanServer.Handler() {
                @Override
                public String onText(String text) {
                    return doImport(text);
                }
            });
            int port = server.start();
            String ip = LanServer.localIp();
            if (ip != null) url = "http://" + ip + ":" + port + "/?k=" + token;
        } catch (Exception ignored) {
        }

        DisplayMetrics dm = getResources().getDisplayMetrics();
        boolean land = dm.widthPixels > dm.heightPixels;

        LinearLayout qrCol = new LinearLayout(this);
        qrCol.setOrientation(LinearLayout.VERTICAL);
        qrCol.setGravity(Gravity.CENTER_HORIZONTAL);
        int qs = Ui.dp(this, land ? 240 : 220);
        if (url != null) {
            ImageView iv = new ImageView(this);
            iv.setImageBitmap(qr(url, qs));
            qrCol.addView(iv, new LinearLayout.LayoutParams(qs, qs));
            TextView t = Ui.text(this, url, 14, 0xFFAAAAAA);
            t.setGravity(Gravity.CENTER);
            qrCol.addView(t);
        } else {
            qrCol.addView(Ui.text(this, "未检测到局域网地址\n请先连接 Wi-Fi / 网线，\n或在右侧直接粘贴", 16, 0xFFFFB74D));
        }

        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.addView(Ui.text(this, "添加代理 (VLESS)", 26, 0xFFFF4E45), Ui.row(this));
        form.addView(Ui.text(this,
                "1. 手机连同一 Wi-Fi，扫描二维码\n2. 在网页里粘贴 vless:// / ss:// / socks5:// 链接或订阅地址\n3. 点“发送到电视”，这里会自动导入",
                16, Color.WHITE), Ui.row(this));

        input = new EditText(this);
        input.setHint("也可在此直接粘贴 vless:// / ss:// / socks5:// 或订阅地址");
        input.setHintTextColor(0xFF777777);
        input.setTextColor(Color.WHITE);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setMinLines(2);
        input.setMaxLines(4);
        form.addView(input, Ui.row(this));

        form.addView(Ui.btn(this, "导入输入框内容", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final String t = input.getText().toString();
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        doImport(t);
                    }
                }).start();
            }
        }), Ui.row(this));
        form.addView(Ui.btn(this, "从剪贴板粘贴", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null && cm.hasPrimaryClip()) {
                    ClipData.Item it = cm.getPrimaryClip().getItemAt(0);
                    if (it != null && it.getText() != null) input.setText(it.getText());
                }
            }
        }), Ui.row(this));
        form.addView(Ui.btn(this, "完成 / 返回", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        }), Ui.row(this));

        status = Ui.text(this, "等待接收…", 17, 0xFF81C784);
        form.addView(status, Ui.row(this));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(land ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        int p = Ui.dp(this, 28);
        root.setPadding(p, p, p, p);
        root.addView(qrCol, land ? new LinearLayout.LayoutParams(Ui.dp(this, 270), -2)
                : new LinearLayout.LayoutParams(-1, -2));
        root.addView(form, land ? new LinearLayout.LayoutParams(0, -2, 1f)
                : new LinearLayout.LayoutParams(-1, -2));

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(0xFF121212);
        sv.addView(root);
        setContentView(sv);
    }

    private String doImport(String text) {
        final String m = Importer.run(getApplicationContext(), text);
        ui.post(new Runnable() {
            @Override
            public void run() {
                status.setText(m);
                if (m.startsWith("导入成功")) {
                    ui.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            finish();
                        }
                    }, 1500);
                }
            }
        });
        return m;
    }

    private static Bitmap qr(String text, int px) {
        try {
            Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
            hints.put(EncodeHintType.MARGIN, 2);
            hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
            BitMatrix m = new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, px, px, hints);
            int w = m.getWidth(), h = m.getHeight();
            int[] pix = new int[w * h];
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) pix[y * w + x] = m.get(x, y) ? Color.BLACK : Color.WHITE;
            }
            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            bmp.setPixels(pix, 0, w, 0, 0, w, h);
            return bmp;
        } catch (Exception e) {
            return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
        }
    }

    @Override
    protected void onDestroy() {
        if (server != null) server.stop();
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
