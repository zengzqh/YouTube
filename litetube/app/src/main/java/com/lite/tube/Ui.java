package com.lite.tube;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 极简 UI 工具：焦点高亮明显，方便遥控器操作。 */
final class Ui {
    private Ui() {
    }

    static int dp(Context c, int v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }

    private static GradientDrawable rect(Context c, int color) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(c, 8));
        return g;
    }

    static TextView btn(Context c, String text, View.OnClickListener l) {
        TextView v = new TextView(c);
        v.setText(text);
        v.setTextSize(18);
        v.setTextColor(Color.WHITE);
        v.setPadding(dp(c, 18), dp(c, 12), dp(c, 18), dp(c, 12));
        v.setFocusable(true);
        v.setClickable(true);
        v.setOnClickListener(l);
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_focused}, rect(c, 0xFFE62117));
        s.addState(new int[]{android.R.attr.state_pressed}, rect(c, 0xFFB71C1C));
        s.addState(new int[]{}, rect(c, 0xFF2A2A2A));
        v.setBackground(s);
        return v;
    }

    static TextView text(Context c, String t, int sp, int color) {
        TextView v = new TextView(c);
        v.setText(t);
        v.setTextSize(sp);
        v.setTextColor(color);
        return v;
    }

    static LinearLayout.LayoutParams row(Context c) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.bottomMargin = dp(c, 8);
        return p;
    }
}
