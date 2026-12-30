package com.egsc.scheduler;

import android.content.Context;
import android.graphics.Canvas;
import android.util.AttributeSet;
import android.widget.FrameLayout;

/**
 * 页面容器：仅在页面内容真正重绘（切换页签 / 布局变化 / 文本刷新）时通知回调，
 * 用于节流更新液态玻璃底栏的背景位图，避免 Compose 底栏自身重绘触发循环刷新。
 */
public class PageContainer extends FrameLayout {

    public interface ContentDrawListener {
        void onContentDrawn();
    }

    private ContentDrawListener contentDrawListener;

    public PageContainer(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public void setContentDrawListener(ContentDrawListener l) {
        contentDrawListener = l;
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        if (contentDrawListener != null) contentDrawListener.onContentDrawn();
    }
}
