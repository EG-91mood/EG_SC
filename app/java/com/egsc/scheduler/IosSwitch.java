package com.egsc.scheduler;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.animation.PathInterpolator;
import android.widget.Switch;

/**
 * 仿 iOS 开关：51×31dp 胶囊轨道（开 #34C759 / 关 #E9E9EA，夜间 #30D158 / #39393D），
 * 27dp 白色圆形滑块带柔和投影；支持点击与左右拖动，滑块位置与轨道颜色随状态平滑过渡。
 */
public class IosSwitch extends Switch {

    private static final float TRACK_W_DP = 51f;
    private static final float TRACK_H_DP = 31f;
    private static final float THUMB_DP = 27f;
    private static final float PAD_DP = 2f;

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF trackRect = new RectF();
    private float density;
    private float travel;
    private int colorOn, colorOff;
    private float pos; // 0 = 关，1 = 开
    private boolean ready;
    private ValueAnimator anim;
    private int touchSlop;
    private float downX, downY, downPos;
    private boolean dragging, moved;

    public IosSwitch(Context c) {
        super(c);
        init(c);
    }

    public IosSwitch(Context c, AttributeSet a) {
        super(c, a);
        init(c);
    }

    private void init(Context c) {
        density = c.getResources().getDisplayMetrics().density;
        colorOn = c.getColor(R.color.ios_switch_on);
        colorOff = c.getColor(R.color.ios_switch_off);
        travel = dp(TRACK_W_DP - PAD_DP * 2f - THUMB_DP);
        touchSlop = ViewConfiguration.get(c).getScaledTouchSlop();
        trackPaint.setStyle(Paint.Style.FILL);
        thumbPaint.setStyle(Paint.Style.FILL);
        thumbPaint.setColor(0xFFFFFFFF);
        shadowPaint.setStyle(Paint.Style.FILL);
        pos = isChecked() ? 1f : 0f;
        ready = true;
    }

    private float dp(float v) {
        return v * density;
    }

    private static int blend(int from, int to, float t) {
        t = Math.max(0f, Math.min(1f, t));
        int fr = (from >> 16) & 0xFF, fg = (from >> 8) & 0xFF, fb = from & 0xFF;
        int tr = (to >> 16) & 0xFF, tg = (to >> 8) & 0xFF, tb = to & 0xFF;
        int r = Math.round(fr + (tr - fr) * t);
        int g = Math.round(fg + (tg - fg) * t);
        int b = Math.round(fb + (tb - fb) * t);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    @Override
    public void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        setMeasuredDimension(
                resolveSize(Math.round(dp(TRACK_W_DP)), widthMeasureSpec),
                resolveSize(Math.round(dp(TRACK_H_DP)), heightMeasureSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = dp(TRACK_W_DP);
        float h = dp(TRACK_H_DP);
        float left = (getWidth() - w) / 2f;
        float top = (getHeight() - h) / 2f;
        trackRect.set(left, top, left + w, top + h);

        float t = Math.max(0f, Math.min(1f, pos));
        trackPaint.setColor(blend(colorOff, colorOn, t));
        float radius = h / 2f;
        canvas.drawRoundRect(trackRect, radius, radius, trackPaint);

        float r = dp(THUMB_DP) / 2f;
        float cy = trackRect.centerY();
        float cx = left + dp(PAD_DP) + r + travel * t;

        // iOS 滑块自带的轻微投影
        shadowPaint.setColor(0x1A000000);
        canvas.drawCircle(cx, cy + dp(1.0f), r + dp(0.35f), shadowPaint);
        shadowPaint.setColor(0x12000000);
        canvas.drawCircle(cx, cy + dp(1.8f), r + dp(0.8f), shadowPaint);

        canvas.drawCircle(cx, cy, r, thumbPaint);
    }

    @Override
    public void setChecked(boolean checked) {
        boolean was = isChecked();
        super.setChecked(checked);
        if (!ready || was == checked) return;
        animateTo(checked ? 1f : 0f);
    }

    private void animateTo(float target) {
        if (anim != null) {
            anim.cancel();
            anim = null;
        }
        if (!isLaidOut() || !isAttachedToWindow()) {
            pos = target;
            invalidate();
            return;
        }
        if (Math.abs(pos - target) < 0.001f) {
            pos = target;
            invalidate();
            return;
        }
        ValueAnimator a = ValueAnimator.ofFloat(pos, target);
        a.setDuration(220);
        a.setInterpolator(new PathInterpolator(0.32f, 0.72f, 0f, 1f));
        a.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator animation) {
                pos = (Float) animation.getAnimatedValue();
                invalidate();
            }
        });
        anim = a;
        a.start();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled()) return false;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = event.getX();
                downY = event.getY();
                downPos = pos;
                dragging = true;
                moved = false;
                if (anim != null) {
                    anim.cancel();
                    anim = null;
                }
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dx = event.getX() - downX;
                float dy = event.getY() - downY;
                if (!moved && Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy)) {
                    moved = true;
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                }
                if (moved) {
                    pos = Math.max(0f, Math.min(1f, downPos + dx / Math.max(1f, travel)));
                    invalidate();
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
                if (!dragging) return false;
                dragging = false;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                if (!moved) {
                    performClick();
                } else {
                    boolean target = pos >= 0.5f;
                    if (target != isChecked()) setChecked(target);
                    else animateTo(target ? 1f : 0f);
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                animateTo(isChecked() ? 1f : 0f);
                return true;
        }
        return super.onTouchEvent(event);
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (anim != null) {
            anim.cancel();
            anim = null;
        }
    }
}
