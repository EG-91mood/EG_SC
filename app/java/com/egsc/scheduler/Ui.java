package com.egsc.scheduler;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.drawable.GradientDrawable;
import android.widget.TextView;

/** 通用 UI 小工具：dp 换算、圆角背景与 Miuix 语义配色 */
public final class Ui {
    private Ui() {}

    public static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    public static GradientDrawable roundRect(Context c, float radiusDp, int fill,
                                             int strokeColor, float strokeDp) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(fill);
        g.setCornerRadius(dp(c, radiusDp));
        if (strokeDp > 0) {
            g.setStroke(Math.max(1, dp(c, strokeDp)), strokeColor);
        }
        return g;
    }

    public static void pill(android.widget.TextView tv, Context c, int fill, int stroke, int textColor) {
        tv.setBackground(roundRect(c, 24, fill, stroke, 0f));
        tv.setTextColor(textColor);
    }

    /** 当前是否处于深色模式（跟随资源夜间限定符） */
    public static boolean isDark(Context c) {
        int mask = c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return mask == Configuration.UI_MODE_NIGHT_YES;
    }

    public static void pillNeutral(TextView tv, Context c) {
        pill(tv, c, c.getColor(R.color.panel), 0, c.getColor(R.color.sub));
    }

    public static void pillOk(TextView tv, Context c) {
        pill(tv, c, c.getColor(R.color.green_soft), 0, c.getColor(R.color.green));
    }

    public static void pillWarn(TextView tv, Context c) {
        pill(tv, c, c.getColor(R.color.amber_soft), 0, c.getColor(R.color.amber));
    }

    public static void pillErr(TextView tv, Context c) {
        pill(tv, c, c.getColor(R.color.red_soft), 0, c.getColor(R.color.red));
    }

    public static void pillAccent(TextView tv, Context c) {
        pill(tv, c, c.getColor(R.color.accent_soft), 0, c.getColor(R.color.accent));
    }

    public static void badgeMuted(TextView tv, Context c) {
        tv.setBackground(roundRect(c, 24, c.getColor(R.color.panel), 0, 0));
        tv.setTextColor(c.getColor(R.color.sub));
    }
}
