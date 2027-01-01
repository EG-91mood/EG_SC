package com.egsc.scheduler;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 无障碍服务（保活 + 前台主应用识别）。
 *
 * 前台识别按 Scene（AccessibilityScenceMode.modernModeEvent）的窗口判定实现：
 *   1) 监听 TYPE_WINDOW_STATE_CHANGED / TYPE_WINDOWS_CHANGED，事件时间戳去重 + 300ms 节流 + 尾沿补评；
 *   2) 窗口列表来自 getWindows()，过滤 TYPE_SYSTEM / TYPE_INPUT_METHOD / TYPE_ACCESSIBILITY_OVERLAY /
 *      TYPE_SPLIT_SCREEN_DIVIDER（状态栏、输入法、悬浮层、分屏分割条都不参与）；
 *   3) 过滤后没有任何 focused/active 的应用窗口时冻结（下拉状态栏、锁屏、切换过渡、输入法弹出等
 *      一律保持上一个主应用，不会把系统窗口/输入法当成前台）；
 *   4) 竖屏取焦点窗口、横屏取面积最大窗口，并要求主应用窗口面积 >= 屏幕 50%：
 *      触摸小窗/浮窗/画中画时焦点在小窗口上，小窗不满足面积条件，仍返回底层全屏主应用
 *      （找不到全屏窗口时保持上一个主应用，绝不让小窗夺取前台）；
 *   5) 窗口包名按 windowId 缓存（Scene 的窗口 ID 缓存思路），事件包名只用于填充缓存，
 *      避免每次读 root 节点；每 2 秒心跳重新评估一次修正漏事件，息屏不评估但心跳不停。
 *
 * 保活部分仍只负责把 pid 写入 /data/adb/EG_SC/keepalive.bound，供 egsc_guard 自愈。
 */
public class KeepAliveService extends AccessibilityService {

    private static final long HEARTBEAT_MS = 2000L;
    private static final long THROTTLE_MS = 300L;
    /** 主应用窗口最小面积占比（小于屏幕 50% 视为小窗/非主应用） */
    private static final long MAIN_AREA_PCT = 50L;

    /** 最近一次确认的前台主应用（全屏应用），服务未连接时为空串 */
    private static volatile String foreground = "";

    /** 当前已确认的前台主应用包名；服务未连接/未评估过时返回 null */
    public static String foregroundPackage() {
        String p = foreground;
        return p == null || p.isEmpty() ? null : p;
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<String> ignore = new HashSet<>();
    /** windowId -> 包名缓存（Scene 的窗口 ID 缓存，减少 window.root 读取） */
    private final Map<Integer, String> pkgCache = new LinkedHashMap<Integer, String>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Integer, String> eldest) {
            return size() > 24;
        }
    };
    private PowerManager power;
    private boolean connected = false;
    private String lastPkg = "";
    private long lastEvalMs = 0L;
    private long lastEventTime = 0L;
    private boolean trailingQueued = false;
    /** 节流期间暂存最近一次应用事件（只保存包名与窗口 id，不持有事件对象） */
    private String pendingPkg = null;
    private int pendingWindowId = -1;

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
                    if (info != null && info.getPackageName() != null) ignore.add(info.getPackageName());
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

    // ==================== 心跳（每 2 秒重评一次，修正漏事件；息屏不评估但保持调度） ====================
    private final Runnable heartbeat = new Runnable() {
        @Override
        public void run() {
            try {
                if (connected && isInteractive()) {
                    evaluate(null, -1);
                }
            } catch (Throwable ignored) {
            }
            if (connected) main.postDelayed(this, HEARTBEAT_MS);
        }
    };

    private void startScreenWork() {
        stopScreenWork();
        if (!connected) return;
        main.post(heartbeat);
    }

    private void stopScreenWork() {
        main.removeCallbacks(heartbeat);
        main.removeCallbacks(trailingEval);
        trailingQueued = false;
        lastEvalMs = 0L;
        pendingPkg = null;
        pendingWindowId = -1;
    }

    // ==================== 事件（事件时间戳去重 + 300ms 节流 + 尾沿补评） ====================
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
        long t = event.getEventTime();
        // 与 Scene 一致：同一时间戳事件只处理一次
        if (t != 0 && lastEventTime != 0 && t <= lastEventTime) return;
        if (t != 0) lastEventTime = t;

        String ep = null;
        int wid = -1;
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            CharSequence cs = event.getPackageName();
            ep = cs == null ? null : cs.toString();
            wid = event.getWindowId();
            // 状态栏/输入法/系统弹窗的窗口状态事件不更新前台（保持上一个主应用）
            if (ep != null && shouldIgnore(ep)) return;
        }

        long now = SystemClock.uptimeMillis();
        if (now - lastEvalMs < THROTTLE_MS) {
            // 切换动画期间窗口列表可能还是旧应用：只记录，安静后统一补评一次
            if (ep != null) {
                pendingPkg = ep;
                pendingWindowId = wid;
            }
            if (!trailingQueued) {
                trailingQueued = true;
                main.postDelayed(trailingEval, THROTTLE_MS);
            }
            return;
        }
        lastEvalMs = now;
        String p = ep != null ? ep : pendingPkg;
        int id = ep != null ? wid : pendingWindowId;
        pendingPkg = null;
        pendingWindowId = -1;
        evaluate(p, id);
    }

    private final Runnable trailingEval = new Runnable() {
        @Override
        public void run() {
            try {
                trailingQueued = false;
                if (!connected || !isInteractive()) return;
                lastEvalMs = SystemClock.uptimeMillis();
                String p = pendingPkg;
                int id = pendingWindowId;
                pendingPkg = null;
                pendingWindowId = -1;
                evaluate(p, id);
            } catch (Throwable ignored) {
            }
        }
    };

    private static final class Cand {
        String pkg;
        long area;
        boolean focused;
        boolean pip;
    }

    /**
     * 窗口评估（Scene modernModeEvent 规则 + 小窗不夺主）：
     *   过滤系统/输入法/悬浮层/分屏分割条 → 必须有 focused/active 应用窗口（否则冻结）→
     *   在全屏候选（非画中画且面积 >= 屏幕 50%）中优先取焦点窗口，其次取面积最大；
     *   焦点在小窗时小窗不进入全屏候选，仍返回底层全屏主应用。
     */
    private void evaluate(String eventPkg, int eventWindowId) {
        List<AccessibilityWindowInfo> list;
        try {
            list = getWindows();
        } catch (Throwable ignored) {
            return;
        }
        if (list == null || list.isEmpty()) return;

        long screenArea = 0L;
        try {
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            screenArea = (long) dm.widthPixels * (long) dm.heightPixels;
        } catch (Throwable ignored) {
        }

        // 事件包名仅用于窗口 ID 缓存（Scene 的 event.windowId 快路径），不作为前台直接结果
        if (eventPkg != null && eventWindowId >= 0 && !shouldIgnore(eventPkg)) {
            pkgCache.put(eventWindowId, eventPkg);
        }

        List<Cand> cands = new ArrayList<>();
        boolean anyFocused = false;
        Rect r = new Rect();
        for (AccessibilityWindowInfo w : list) {
            if (w == null) continue;
            try {
                int type = w.getType();
                if (type == AccessibilityWindowInfo.TYPE_SYSTEM
                        || type == AccessibilityWindowInfo.TYPE_INPUT_METHOD
                        || type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
                        || type == AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER) {
                    continue;
                }
                boolean focused = false;
                try {
                    focused = w.isFocused() || w.isActive();
                } catch (Throwable ignored) {
                }
                boolean pip = false;
                try {
                    pip = w.isInPictureInPictureMode();
                } catch (Throwable ignored) {
                }
                r.setEmpty();
                w.getBoundsInScreen(r);
                long area = (long) r.width() * (long) r.height();
                if (area <= 0) continue;
                String pkg = pkgOf(w, eventPkg, eventWindowId);
                if (pkg == null || shouldIgnore(pkg)) continue;
                Cand c = new Cand();
                c.pkg = pkg;
                c.area = area;
                c.focused = focused;
                c.pip = pip;
                cands.add(c);
                if (focused) anyFocused = true;
            } catch (Throwable ignored) {
            } finally {
                try {
                    //noinspection deprecation
                    w.recycle();
                } catch (Throwable ignored) {
                }
            }
        }
        if (cands.isEmpty()) return;
        // 过滤后没有 focused/active 应用窗口：状态栏下拉 / 锁屏 / 切换过渡 / 输入法弹出 → 保持上一个
        if (!anyFocused) return;

        Cand focusedMain = null;
        Cand bestMain = null;
        for (Cand c : cands) {
            if (c.pip) continue;
            if (screenArea > 0 && c.area * 100L < screenArea * MAIN_AREA_PCT) continue;
            if (bestMain == null || c.area > bestMain.area) bestMain = c;
            if (c.focused && (focusedMain == null || c.area > focusedMain.area)) focusedMain = c;
        }
        // 竖屏取焦点窗口（横屏同样优先焦点，面积不足半屏的已过滤）；焦点在小窗/画中画时
        // focusedMain 为空，退到面积最大的全屏窗口（底层主应用）
        Cand pick = focusedMain != null ? focusedMain : bestMain;
        if (pick == null) return; // 只有小窗/分屏碎片：保持上一个主应用
        push(pick.pkg);
    }

    /** 窗口包名：优先 windowId 缓存 → 事件包名（同窗口）→ window.root.packageName */
    private String pkgOf(AccessibilityWindowInfo w, String eventPkg, int eventWindowId) {
        int id = -1;
        try {
            id = w.getId();
        } catch (Throwable ignored) {
        }
        if (id >= 0) {
            String cached = pkgCache.get(id);
            if (cached != null) return cached;
        }
        if (eventPkg != null && eventWindowId >= 0 && eventWindowId == id) {
            if (!shouldIgnore(eventPkg)) {
                if (id >= 0) pkgCache.put(id, eventPkg);
                return eventPkg;
            }
        }
        AccessibilityNodeInfo root = null;
        try {
            root = w.getRoot();
            if (root == null || root.getPackageName() == null) return null;
            String pkg = root.getPackageName().toString();
            if (pkg != null && !pkg.isEmpty() && id >= 0) pkgCache.put(id, pkg);
            return pkg;
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (root != null) {
                try {
                    //noinspection deprecation
                    root.recycle();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private void push(String pkg) {
        if (shouldIgnore(pkg)) return;
        lastPkg = pkg;
        foreground = pkg;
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
        pkgCache.clear();
        lastPkg = "";
        foreground = "";
        clearBoundAsync();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        connected = false;
        stopScreenWork();
        pkgCache.clear();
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
