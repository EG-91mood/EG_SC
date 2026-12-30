package com.egsc.scheduler;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

/**
 * 纯色背景板：浅色为纯白、深色为深蓝黑，由卡片自身的亮边与投影提供层次。
 */
public class BackdropView extends View {
    private final Paint paint = new Paint();

    public BackdropView(Context c, AttributeSet a) {
        super(c, a);
        setFocusable(false);
        setClickable(false);
        paint.setColor(getContext().getColor(R.color.bg));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;
        canvas.drawRect(0, 0, w, h, paint);
    }
}
