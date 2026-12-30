package com.egsc.scheduler;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.View;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 耗电统计「使用过程」图表（参考 Scene 反编译的 PowerStatView 实现）：
 *   - 上部：电量随时间的阶梯折线——亮屏段用主题蓝、熄屏段用灰色，采样间隔 >10s 的休眠间隙用虚线连接；
 *   - 图标：每 32px 一列，把该时间段内前台使用过的应用图标自下而上堆叠（用时长的在最下方，
 *     跳过 unknown/standby/android，图标圆角 + 细描边），与 Scene 的「应用图标时间轴」一致。
 */
public class PowerChartView extends View {

    /** 采样间隔超过该值视为休眠/间断（Scene 的 10000ms） */
    private static final long FUZZY_GAP_MS = 10000L;
    /** 应用段时长超过该值才参与图标时间轴（Scene 的 3000ms） */
    private static final long MIN_ICON_SEG_MS = 3000L;

    private List<PowerStats.Point> points = new ArrayList<>();
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint curvePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG
            | Paint.DITHER_FLAG);
    private final Paint emptyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final RectF iconDst = new RectF();
    private final DashPathEffect dash;
    private final Map<String, Bitmap> iconCache = new HashMap<>();

    private final float density;
    private final int accent;
    private final int gray;

    /** 合并后的采样段（Scene 的 PowerStatRecord：同应用/充电/电量/亮屏且间隔 <10s 合并） */
    private static final class Seg {
        long start, end;
        int level;
        boolean screen, charging, game, fuzzy;
        String pkg;
    }

    public PowerChartView(Context c) {
        this(c, null);
    }

    public PowerChartView(Context c, AttributeSet a) {
        super(c, a);
        density = c.getResources().getDisplayMetrics().density;
        accent = c.getColor(R.color.accent);
        gray = 0x80808080;
        dash = new DashPathEffect(new float[]{dp(3f), dp(3f)}, 0f);

        gridPaint.setStyle(Paint.Style.STROKE);
        gridPaint.setStrokeWidth(dp(1f));
        gridPaint.setColor(c.getColor(R.color.sub));
        gridPaint.setAlpha(38);
        gridPaint.setPathEffect(dash);

        curvePaint.setStyle(Paint.Style.STROKE);
        curvePaint.setStrokeWidth(dp(2.6f));
        curvePaint.setStrokeCap(Paint.Cap.BUTT);
        curvePaint.setStrokeJoin(Paint.Join.MITER);

        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(dp(1f));
        borderPaint.setColor(0x80CCCCCC);

        textPaint.setColor(c.getColor(R.color.sub));
        textPaint.setTextSize(sp(10f));

        emptyPaint.setColor(c.getColor(R.color.muted));
        emptyPaint.setTextSize(sp(12f));
        emptyPaint.setTextAlign(Paint.Align.CENTER);
    }

    public void setData(List<PowerStats.Point> pts) {
        points = pts == null ? new ArrayList<PowerStats.Point>() : pts;
        invalidate();
    }

    private float dp(float v) {
        return v * density;
    }

    private float sp(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v,
                getResources().getDisplayMetrics());
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        float left = dp(36f);
        float right = w - dp(8f);
        float top = dp(6f);
        float xLabelBand = dp(18f);
        float plotBottom = h - xLabelBand;
        float plotW = right - left;
        float plotH = plotBottom - top;
        if (plotW <= 0 || plotH <= 0) return;

        // 网格与 Y 轴标签（100% / 80% / 60% / 40% / 20%，每 10% 一条虚线）
        textPaint.setTextAlign(Paint.Align.RIGHT);
        textPaint.setColor(getContext().getColor(R.color.sub));
        for (int v = 100; v >= 0; v -= 10) {
            float y = plotBottom - plotH * (v / 100f);
            canvas.drawLine(left, y, right, y, gridPaint);
            if (v > 0 && v % 20 == 0) {
                canvas.drawText(v + "%", left - dp(6f), y + sp(3.5f), textPaint);
            }
        }

        if (points.isEmpty()) {
            canvas.drawText("暂无采样数据", (left + right) / 2f,
                    top + plotH / 2f + sp(4f), emptyPaint);
            return;
        }

        long t0 = points.get(0).ts;
        long t1 = points.get(points.size() - 1).ts;
        long total = Math.max(1000L, t1 - t0);

        // 竖向时间网格 + X 轴刻度（5 等分，与 Scene 一致：0 起按 时h/分m/秒s 显示）
        int ticks = 5;
        for (int i = 0; i <= ticks; i++) {
            float x = left + plotW * i / ticks;
            if (i > 0 && i < ticks) {
                canvas.drawLine(x, top, x, plotBottom, gridPaint);
            }
            String label = i == 0 ? "0" : fmtAxis(Math.round(total * i / 1000.0 / ticks));
            textPaint.setTextAlign(i == 0 ? Paint.Align.LEFT
                    : (i == ticks ? Paint.Align.RIGHT : Paint.Align.CENTER));
            canvas.drawText(label, x, plotBottom + dp(14f), textPaint);
        }
        textPaint.setTextAlign(Paint.Align.LEFT);

        // 合并采样段
        ArrayList<Seg> segs = buildSegments();

        // 电量阶梯折线：亮屏主题蓝 / 熄屏灰；间断处用虚线连接
        float prevEndX = left, prevY = plotBottom;
        boolean started = false;
        for (Seg seg : segs) {
            float x1 = xOf(seg.start, t0, total, left, plotW);
            float x2 = xOf(seg.end, t0, total, left, plotW);
            float y = yOf(seg.level, plotBottom, plotH);
            if (!started) {
                started = true;
            } else {
                if (seg.fuzzy) {
                    curvePaint.setPathEffect(dash);
                    curvePaint.setColor(gray);
                    canvas.drawLine(prevEndX, prevY, x1, prevY, curvePaint);
                    canvas.drawLine(x1, prevY, x1, y, curvePaint);
                    curvePaint.setPathEffect(null);
                } else {
                    curvePaint.setColor(seg.screen ? accent : gray);
                    canvas.drawLine(prevEndX, prevY, x1, prevY, curvePaint);
                    canvas.drawLine(x1, prevY, x1, y, curvePaint);
                }
            }
            curvePaint.setColor(seg.screen ? accent : gray);
            if (x2 - x1 < dp(0.8f)) {
                // 单点段画成小方块（Scene 粗线落在台阶上的方块感）
                rect.set(x1 - dp(1.4f), y - dp(1.4f), x1 + dp(1.4f), y + dp(1.4f));
                Paint fill = new Paint(curvePaint);
                fill.setStyle(Paint.Style.FILL);
                canvas.drawRect(rect, fill);
            } else {
                canvas.drawLine(x1, y, x2, y, curvePaint);
            }
            prevEndX = x2;
            prevY = y;
        }

        // 应用图标时间轴（Scene 风格：每 32px 网格一列，图标自下而上按使用时长排序堆叠）
        drawIcons(canvas, segs, left, plotBottom, top, t0, total, plotW);
    }

    private ArrayList<Seg> buildSegments() {
        ArrayList<Seg> segs = new ArrayList<>();
        Seg last = null;
        for (PowerStats.Point p : points) {
            if (p.level < 0 || p.level > 100) continue;
            if (last != null
                    && last.level == p.level
                    && last.screen == p.screen
                    && last.charging == p.charging
                    && eq(last.pkg, p.pkg)
                    && p.ts >= last.end
                    && p.ts - last.end <= FUZZY_GAP_MS) {
                last.end = p.ts;
                continue;
            }
            Seg s = new Seg();
            s.start = p.ts;
            s.end = p.ts;
            s.level = p.level;
            s.screen = p.screen;
            s.charging = p.charging;
            s.game = p.game;
            s.pkg = p.pkg == null ? "" : p.pkg;
            s.fuzzy = last != null && (p.ts - last.end > FUZZY_GAP_MS || p.ts < last.end);
            segs.add(s);
            last = s;
        }
        return segs;
    }

    /**
     * 应用图标时间轴（Scene PowerStatView 的 showIcons 逻辑）：
     * 每 32px（按屏幕密度折算为 dp）一个网格列；统计每列覆盖到的应用（段时长 >3s），
     * 每列内按该应用总使用时长降序，自基线向上堆叠圆角图标。
     */
    private void drawIcons(Canvas canvas, ArrayList<Seg> segs, float left, float plotBottom,
                           float top, long t0, long total, float plotW) {
        // 列宽略放大（16dp），图标源按 160px 超采样渲染后再高质量缩放到目标尺寸，避免模糊
        float colW = dp(16f);
        if (colW <= 0) return;
        float iconSize = colW - dp(2f);
        int nCols = Math.max(1, (int) Math.ceil(plotW / colW));
        @SuppressWarnings("unchecked")
        Set<String>[] cols = new HashSet[nCols];
        Map<String, Long> totalDur = new HashMap<>();
        for (Seg seg : segs) {
            long dur = seg.end - seg.start;
            if (dur <= MIN_ICON_SEG_MS) continue;
            if (!validPkg(seg.pkg)) continue;
            Long old = totalDur.get(seg.pkg);
            totalDur.put(seg.pkg, (old == null ? 0L : old) + dur);
            float x1 = xOf(seg.start, t0, total, left, plotW);
            float x2 = xOf(seg.end, t0, total, left, plotW);
            int c1 = Math.max(0, Math.min(nCols - 1, (int) ((x1 - left) / colW)));
            int c2 = Math.max(0, Math.min(nCols - 1, (int) ((x2 - left) / colW)));
            for (int c = c1; c <= c2; c++) {
                if (cols[c] == null) cols[c] = new HashSet<>();
                cols[c].add(seg.pkg);
            }
        }
        final Map<String, Long> durMap = totalDur;
        float stepY = colW + dp(1.5f);
        float baseY = plotBottom - dp(3f);
        float topLimit = top + dp(2f);
        for (int c = 0; c < nCols; c++) {
            Set<String> set = cols[c];
            if (set == null || set.isEmpty()) continue;
            List<String> pkgs = new ArrayList<>(set);
            Collections.sort(pkgs, new Comparator<String>() {
                @Override
                public int compare(String a, String b) {
                    long da = durMap.containsKey(a) ? durMap.get(a) : 0L;
                    long db = durMap.containsKey(b) ? durMap.get(b) : 0L;
                    return Long.compare(db, da);
                }
            });
            float iconTop = baseY - iconSize;
            float ix = left + c * colW;
            for (String pkg : pkgs) {
                if (iconTop < topLimit) break;
                Bitmap bmp = iconBitmap(pkg);
                if (bmp != null) {
                    iconDst.set(ix, iconTop, ix + iconSize, iconTop + iconSize);
                    canvas.drawBitmap(bmp, null, iconDst, iconPaint);
                    rect.set(iconDst);
                    canvas.drawRoundRect(rect, dp(4f), dp(4f), borderPaint);
                }
                iconTop -= stepY;
            }
        }
    }

    private static boolean validPkg(String pkg) {
        return pkg != null && !pkg.isEmpty()
                && !"unknown".equals(pkg) && !"standby".equals(pkg) && !"android".equals(pkg);
    }

    private static boolean eq(String a, String b) {
        if (a == null) a = "";
        if (b == null) b = "";
        return a.equals(b);
    }

    private float xOf(long ts, long t0, long total, float left, float plotW) {
        float f = (ts - t0) / (float) total;
        if (f < 0f) f = 0f;
        if (f > 1f) f = 1f;
        return left + plotW * f;
    }

    private static float yOf(int level, float plotBottom, float plotH) {
        return plotBottom - plotH * (level / 100f);
    }

    /**
     * 应用图标 → 固定 160px 高分辨率圆角方形位图并缓存。
     * 绘制时再由 Canvas 用 FILTER_BITMAP_FLAG 缩放到目标尺寸（双线性过滤），
     * 相比直接把 Drawable 缩到 30px 再放大清晰得多。
     */
    private Bitmap iconBitmap(String pkg) {
        if (iconCache.containsKey(pkg)) return iconCache.get(pkg);
        final int renderPx = 160;
        Bitmap out = null;
        Bitmap raw = null;
        try {
            Drawable d = getContext().getPackageManager().getApplicationIcon(pkg);
            raw = Bitmap.createBitmap(renderPx, renderPx, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(raw);
            d.setBounds(0, 0, renderPx, renderPx);
            d.draw(c);
            out = Bitmap.createBitmap(renderPx, renderPx, Bitmap.Config.ARGB_8888);
            Canvas oc = new Canvas(out);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setShader(new BitmapShader(raw, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
            float r = renderPx * 0.24f;
            oc.drawRoundRect(0, 0, renderPx, renderPx, r, r, p);
        } catch (Exception ignored) {
        } finally {
            if (raw != null) raw.recycle();
        }
        iconCache.put(pkg, out);
        return out;
    }

    private static String fmtAxis(long sec) {
        if (sec < 0) sec = 0;
        long h = sec / 3600, m = (sec % 3600) / 60, s = sec % 60;
        if (h > 0) return String.format(Locale.US, "%dh%dm", h, m);
        if (m > 0) return String.format(Locale.US, "%dm%ds", m, s);
        return s + "s";
    }
}
