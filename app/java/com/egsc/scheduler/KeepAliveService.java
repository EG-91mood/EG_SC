package com.egsc.scheduler;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 无障碍服务（保活 + 前台主应用识别）。
 *
 * 前台识别按 Kin 的 AppSwitchService 实现：
 *   - TYPE_WINDOW_STATE_CHANGED / TYPE_WINDOWS_CHANGED 事件驱动；
 *   - 事件包名（明确的窗口状态事件）优先，300ms 节流 + 尾沿补评；
 *   - 没有事件包名时枚举当前窗口，取「面积最大的 TYPE_APPLICATION 应用窗口」为主应用
 *     （全屏主应用，不会把焦点小窗/画中画/输入法当成主应用）；
 *   - 过滤 systemui / android / intentresolver / 全部输入法包；
 *   - 每 2 秒心跳重新枚举窗口，修正漏事件；息屏不评估。
 *
 * 保活部分仍只负责把 pid 写入 /data/adb/EG_SC/keepalive.bound，供 egsc_guard 自愈。
 */
public class KeepAliveService extends AccessibilityService {

    private static final long HEARTBEAT_MS = 2000L;
    private static final long THROTTLE_MS = 300L;

    /** 最近一次确认的前台主应用（全屏应用），服务未连接时为空串 */
    private static volatile String foreground = "";

    /** 当前已确认的前台主应用包名；服务未连接/未评估过时返回 null */
    public static String foregroundPackage() {
        String p = foreground;
        return p == null || p.isEmpty() ? null : p;
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<String> ignore = new HashSet<>();
    private PowerManager power;
    private boolean connected = false;
    private String lastPkg = "";
    private long lastEvalMs = 0L;
    private boolean trailingQueued = false;

    private void loadImePackages() {
        ignore.add("com.android.systemui");
        ignore.add("com.oplus.systemui");
        ignore.add("com.coloros.systemui");
        ignore.add("android");
        ignore.add("com.android.intentresolver");
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) {
                for (InputMethodInfo info : imm.getInputMethodList()) {
                    if (info != null) ignore.add(info.getPackageName());
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private boolean shouldIgnore(String pkg) {
        return pkg == null || pkg.isEmpty() || !pkg.contains(".") || ignore.contains(pkg);
    }

    private boolean isInteractive() {
        try {
            return power == null || power.isInteractive();
        } catch (Throwable ignored) {
            return true;
        }
    }

    // ==================== 心跳（每 2 秒重枚举一次，修复漏事件） ====================
    private final Runnable heartbeat = new Runnable() {
        @Override
        public void run() {
            try {
                if (!connected || !isInteractive()) return;
                // 真正前台始终由窗口面积判定，避免焦点小窗夺主
                String cur = mainAppFromWindows();
                if (cur != null) push(cur);
            } catch (Throwable ignored) {
            }
            if (connected) main.postDelayed(this, HEARTBEAT_MS);
        }
    };

    private void startScreenWork() {
        stopScreenWork();
        if (!connected || !isInteractive()) return;
        main.post(heartbeat);
    }

    private void stopScreenWork() {
        main.removeCallbacks(heartbeat);
        main.removeCallbacks(trailingEval);
        trailingQueued = false;
        lastEvalMs = 0L;
    }

    // ==================== 事件（Kin AppSwitchService 的节流 + 尾沿补评） ====================
    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        try {
            handleEvent(event);
        } catch (Throwable ignored) {
        }
    }

    private void handleEvent(AccessibilityEvent event) {
        if (event == null || !connected || !isInteractive()) return;
        int type = event.getEventType();
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && type != AccessibilityEvent.TYPE_WINDOWS_CHANGED) return;
        // 只有 TYPE_WINDOW_STATE_CHANGED 才代表某个 Activity 刚获得窗口状态；
        // TYPE_WINDOWS_CHANGED 可能带旧窗口/系统窗口包名，只用来触发重枚举
        String eventPkg = type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                ? (event.getPackageName() == null ? null : event.getPackageName().toString()) : null;
        if (eventPkg != null && shouldIgnore(eventPkg)) return;
        long now = android.os.SystemClock.uptimeMillis();
        if (now - lastEvalMs < THROTTLE_MS) {
            // 切换动画期间窗口枚举可能还是旧应用：节流只标记，安静后统一补评一次
            if (!trailingQueued) {
                trailingQueued = true;
                main.postDelayed(trailingEval, THROTTLE_MS);
            }
            return;
        }
        lastEvalMs = now;
        push(mainAppFromWindows());
    }

    private final Runnable trailingEval = new Runnable() {
        @Override
        public void run() {
            try {
                trailingQueued = false;
                if (!connected || !isInteractive()) return;
                lastEvalMs = android.os.SystemClock.uptimeMillis();
                push(mainAppFromWindows());
            } catch (Throwable ignored) {
            }
        }
    };

    private void push(String pkg) {
        if (shouldIgnore(pkg)) return;
        if (pkg.equals(lastPkg)) return;
        lastPkg = pkg;
        foreground = pkg;
    }

    /** Kin mainAppFromWindows：枚举所有应用窗口，取面积最大的应用窗口包名（全屏主应用） */
    private String mainAppFromWindows() {
        AccessibilityWindowInfo[] wins;
        try {
            List<AccessibilityWindowInfo> list = getWindows();
            if (list == null || list.isEmpty()) return null;
            wins = list.toArray(new AccessibilityWindowInfo[0]);
        } catch (Throwable ignored) {
            return null;
        }
        Rect r = new Rect();
        String best = null;
        long bestArea = 0L;
        long screenArea = 0L;
        try {
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            screenArea = (long) dm.widthPixels * (long) dm.heightPixels;
        } catch (Throwable ignored) {
        }
        boolean systemOverlay = false;
        for (AccessibilityWindowInfo w : wins) {
            if (w == null) continue;
            try {
                w.getBoundsInScreen(r);
                long area = (long) r.width() * (long) r.height();
                if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) {
                    // 全屏系统窗口（通知栏下拉/锁屏等）聚焦：冻结当前前台，不再重新识别
                    if ((w.isFocused() || w.isActive()) && screenArea > 0 && area * 100L >= screenArea * 50L) {
                        systemOverlay = true;
                    }
                    continue;
                }
                if (area <= bestArea) continue;
                AccessibilityNodeInfo root = null;
                try {
                    root = w.getRoot();
                    if (root == null || root.getPackageName() == null) continue;
                    String pkg = root.getPackageName().toString();
                    if (shouldIgnore(pkg)) continue;
                    bestArea = area;
                    best = pkg;
                } finally {
                    if (root != null) {
                        try {
                            //noinspection deprecation
                            root.recycle();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                try {
                    //noinspection deprecation
                    w.recycle();
                } catch (Throwable ignored) {
                }
            }
        }
        if (systemOverlay) return null;
        // 面积最大的应用窗口都不足全屏（只剩小窗/分屏）：保持上一个主应用，不切换
        if (screenArea > 0 && bestArea > 0 && bestArea * 100L < screenArea * 80L) return null;
        return best;
    }

    // ==================== 保活上报 ====================
    @Override
    public void onServiceConnected() {
        super.onServiceConnected();
        power = (PowerManager) getSystemService(POWER_SERVICE);
        loadImePackages();
        connected = true;
        startScreenWork();
        try {
            final int pid = android.os.Process.myPid();
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        RootShell.exec("mkdir -p /data/adb/EG_SC; echo " + pid
                                + " > /data/adb/EG_SC/keepalive.bound; chmod 644 /data/adb/EG_SC/keepalive.bound 2>/dev/null", 8);
                    } catch (Throwable ignored) {
                    }
                }
            }, "egsc-keepflag").start();
        } catch (Throwable ignored) {
        }
    }

    @Override
    public boolean onUnbind(Intent intent) {
        connected = false;
        stopScreenWork();
        lastPkg = "";
        foreground = "";
        clearBoundAsync();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        connected = false;
        stopScreenWork();
        lastPkg = "";
        foreground = "";
        clearBoundAsync();
        super.onDestroy();
    }

    private void clearBoundAsync() {
        try {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        RootShell.exec("rm -f /data/adb/EG_SC/keepalive.bound", 8);
                    } catch (Throwable ignored) {
                    }
                }
            }, "egsc-keepunbind").start();
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onInterrupt() {
        // 仅保活/前台识别，无中断处理
    }
}
