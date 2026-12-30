package com.egsc.scheduler;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.LinearLayout;

/**
 * Miuix 风格卡片：纯色 surfaceContainer 填充 + 24dp 连续圆角（squircle），
 * 无渐变、无玻璃高光，依靠页面底色与卡片底色形成干净层次。
 */
public class GlassCard extends LinearLayout {

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();
    private float radius;

    /** 右下角大水印对勾（参考 MiuixGuiTemplate StatusCard 的 CheckCircleOutline） */
    private boolean checkMark = false;
    private Drawable checkDrawable;
    private int checkColor = 0;
    /** 已按卡片圆角路径裁好的水印位图（软件画布 DST_IN 遮罩，避免硬件 clipPath 漏裁） */
    private Bitmap checkBitmap;
    private int checkBmpLeft, checkBmpTop;

    public GlassCard(Context c) {
        super(c);
        init(c);
    }

    public GlassCard(Context c, AttributeSet a) {
        super(c, a);
        init(c);
    }

    private void init(Context c) {
        setWillNotDraw(false);
        setOrientation(VERTICAL);
        radius = 24f * c.getResources().getDisplayMetrics().density;
        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor(c.getColor(R.color.card));
        // 用 Outline 做真正的圆角裁剪（Canvas.clipPath 在硬件加速下对水印 Drawable 不可靠），
        // 保证水印对勾超出圆角的部分被完全裁掉，不露出卡片圆角外
        setClipToOutline(true);
        setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                if (!path.isEmpty()) {
                    try {
                        outline.setConvexPath(path);
                        return;
                    } catch (Throwable ignored) {
                    }
                }
                outline.setRoundRect(0, 0, Math.max(0, view.getWidth()),
                        Math.max(0, view.getHeight()), radius);
            }
        });
    }

    /** 连续曲率圆角路径（近似 squircle），贴近 Miuix 的连续圆角观感 */
    private static void squircle(Path p, RectF r, float rad, float smooth) {
        p.reset();
        float w = r.width(), h = r.height();
        float cr = Math.min(rad, Math.min(w, h) / 2f);
        float s = Math.max(0f, Math.min(1f, smooth));
        float c = cr * s;
        p.moveTo(r.left + cr, r.top);
        p.lineTo(r.right - cr, r.top);
        p.cubicTo(r.right - cr + c, r.top, r.right, r.top + cr - c, r.right, r.top + cr);
        p.lineTo(r.right, r.bottom - cr);
        p.cubicTo(r.right, r.bottom - cr + c, r.right - cr + c, r.bottom, r.right - cr, r.bottom);
        p.lineTo(r.left + cr, r.bottom);
        p.cubicTo(r.left + cr - c, r.bottom, r.left, r.bottom - cr + c, r.left, r.bottom - cr);
        p.lineTo(r.left, r.top + cr);
        p.cubicTo(r.left, r.top + cr - c, r.left + cr - c, r.top, r.left + cr, r.top);
        p.close();
    }

    /** 自定义卡片填充色（默认 @color/card；状态卡用浅绿/深绿底） */
    public void setFillColor(int color) {
        fillPaint.setColor(color);
        invalidate();
    }

    /**
     * 是否在卡片右下角绘制大水印对勾（绿色圆环+勾，超出卡片部分按圆角轮廓裁剪）。
     *
     * @param on     true 显示
     * @param color  图标颜色
     */
    public void setCheckMark(boolean on, int color) {
        checkMark = on;
        checkColor = color;
        if (on && checkDrawable == null) {
            try {
                Drawable d = getContext().getDrawable(R.drawable.ic_check_circle);
                if (d != null) {
                    d = d.mutate();
                    if (checkColor != 0) d.setTint(checkColor);
                    checkDrawable = d;
                }
            } catch (Throwable ignored) {
            }
        } else if (checkDrawable != null && color != 0) {
            try {
                checkDrawable.setTint(color);
            } catch (Throwable ignored) {
            }
        }
        rebuildCheckBitmap();
        invalidate();
    }

    /**
     * 重生成水印位图：先在透明位图上画对勾，再用卡片 squircle 路径 DST_IN 遮罩，
     * 圆角外（含右下角弧形以外）全部透明，彻底避免对勾在卡片圆角外露出。
     * 位图只覆盖图标与卡片相交的矩形区域，体积很小。
     */
    private void rebuildCheckBitmap() {
        checkBitmap = null;
        int w = getWidth(), h = getHeight();
        if (!checkMark || checkDrawable == null || w <= 0 || h <= 0 || path.isEmpty()) return;
        try {
            float d = getResources().getDisplayMetrics().density;
            int size = Math.round(140f * d);
            int outR = Math.round(26f * d);
            int outB = Math.round(34f * d);
            int left = w - size + outR;
            int top = h - size + outB;
            int bl = Math.max(0, left);
            int bt = Math.max(0, top);
            int br = Math.min(w, left + size);
            int bb = Math.min(h, top + size);
            if (br <= bl || bb <= bt) return;
            Bitmap bmp = Bitmap.createBitmap(br - bl, bb - bt, Bitmap.Config.ARGB_8888);
            Canvas bc = new Canvas(bmp);
            bc.translate(-bl, -bt);
            checkDrawable.setBounds(left, top, left + size, top + size);
            checkDrawable.draw(bc);
            Paint mask = new Paint(Paint.ANTI_ALIAS_FLAG);
            mask.setColor(0xFF000000);
            mask.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
            bc.drawPath(path, mask);
            checkBitmap = bmp;
            checkBmpLeft = bl;
            checkBmpTop = bt;
        } catch (Throwable ignored) {
            checkBitmap = null;
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w <= 0 || h <= 0) return;
        rect.set(0, 0, w, h);
        squircle(path, rect, radius, 0.6f);
        rebuildCheckBitmap();
        try {
            invalidateOutline();
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (!path.isEmpty()) {
            canvas.drawPath(path, fillPaint);
        }
        super.onDraw(canvas);
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        // 水印对勾画在背景之上、子 View（文字/标签）之下（已是按圆角裁好的位图）
        if (checkMark && checkBitmap != null && !checkBitmap.isRecycled()) {
            try {
                canvas.drawBitmap(checkBitmap, checkBmpLeft, checkBmpTop, null);
            } catch (Throwable ignored) {
            }
        }
        super.dispatchDraw(canvas);
    }
}
