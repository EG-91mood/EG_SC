package com.egsc.scheduler;

import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;

import java.util.HashMap;
import java.util.Map;

/**
 * 前台主应用识别。
 *
 * 主路径：KeepAliveService（无障碍）按 Scene 窗口判定维护主应用缓存
 * （窗口类型过滤 + 焦点/面积规则 + 事件节流与 2 秒心跳，忽略小窗/画中画/输入法/系统窗口；
 * 下拉状态栏、锁屏、切换过渡时保持上一个主应用）。
 * 无障碍不可用时：Root 轻量焦点探测（dumpsys window visible-apps mFocusedApp）；
 * 再不可用才回退 UsageStats（只认 RESUMED，不做 PAUSED 粘滞保留）。
 */
public final class Foreground {
    private Foreground() {}

    private static final Object LOCK = new Object();
    /** 首次使用回看 24 小时，恢复各应用当前的前后台状态 */
    private static final long INIT_LOOKBACK_MS = 24L * 3600L * 1000L;

    private static final int ST_RESUMED = 1;
    private static final int ST_PAUSED = 2;

    private static final class Act {
        String pkg;
        int state;
        long resumedAt;
        long lastEventAt;
    }

    private static boolean inited = false;
    private static long lastEnd = 0L;
    /** key = 包名 + '\0' + Activity 类名 */
    private static final Map<String, Act> acts = new HashMap<>();

    public static String currentPackage(Context c) {
        // 1) 无障碍窗口识别缓存（Kin 逻辑：面积最大的应用窗口 = 全屏主应用）
        String a11y = KeepAliveService.foregroundPackage();
        if (a11y != null && !a11y.isEmpty() && !isIgnoredPkg(c, a11y)) {
            return a11y;
        }
        // 2) 无障碍未连接/未评估过时：单条轻量 Root 焦点探测
        String rootFb = rootTopPackage(c);
        if (rootFb != null && !rootFb.isEmpty()) {
            return rootFb;
        }
        // 3) 最后回退 UsageStats（只认 RESUMED）
        try {
            UsageStatsManager usm = (UsageStatsManager) c.getSystemService(Context.USAGE_STATS_SERVICE);
            if (usm == null) return null;
            long now = System.currentTimeMillis();
            synchronized (LOCK) {
                if (!inited) {
                    inited = true;
                    lastEnd = now - INIT_LOOKBACK_MS;
                }
                if (lastEnd > now || now - lastEnd > INIT_LOOKBACK_MS) {
                    acts.clear();
                    lastEnd = now - INIT_LOOKBACK_MS;
                }
                consume(usm, lastEnd, now);
                lastEnd = now;
                return pick();
            }
        } catch (Exception e) {
            return null;
        }
    }

    // ==================== Root 前台兜底（Kin focusProbe 单条轻量命令） ====================
    private static String rootTopPkg = null;
    private static long rootTopAt = 0L;

    private static String rootTopPackage(Context c) {
        long now = System.currentTimeMillis();
        if (rootTopPkg != null && now - rootTopAt >= 0 && now - rootTopAt < 250L) {
            return rootTopPkg.isEmpty() ? null : rootTopPkg;
        }
        rootTopAt = now;
        rootTopPkg = "";
        try {
            if (!RootShell.isRoot()) return null;
            RootShell.Result r = RootShell.exec(
                    "dumpsys window visible-apps 2>/dev/null | grep -m1 'mFocusedApp='", 2);
            if (r != null && r.output != null) {
                for (String line : r.output.split("\n")) {
                    String pkg = parsePkgFromFocusLine(line);
                    if (pkg != null && !pkg.isEmpty() && !isIgnoredPkg(c, pkg)) {
                        rootTopPkg = pkg;
                        return pkg;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String parsePkgFromFocusLine(String line) {
        if (line == null) return null;
        String t = line.trim();
        if (t.isEmpty()) return null;
        try {
            // ActivityRecord{12345 u0 com.game/.MainActivity t12}
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("ActivityRecord\\{[^\\s]+\\s+(?:u\\d+\\s+)?([^ /}]+)/")
                    .matcher(t);
            if (m.find()) return m.group(1);
            // mCurrentFocus=Window{... u0 com.game/com.game.MainActivity}
            m = java.util.regex.Pattern.compile("\\b([A-Za-z][A-Za-z0-9_.]*)/[A-Za-z0-9_.$]+").matcher(t);
            if (m.find()) return m.group(1);
        } catch (Throwable ignored) {
        }
        return null;
    }

    // ==================== UsageStats 回退（只认 RESUMED） ====================
    private static String keyOf(String pkg, String cls) {
        return pkg + '\u0000' + (cls == null ? "" : cls);
    }

    private static void consume(UsageStatsManager usm, long from, long to) {
        try {
            UsageEvents events = usm.queryEvents(from, to);
            if (events == null) return;
            UsageEvents.Event e = new UsageEvents.Event();
            while (events.hasNextEvent()) {
                events.getNextEvent(e);
                int type = e.getEventType();
                String pkg = e.getPackageName();
                if (pkg == null || pkg.isEmpty()) continue;
                String cls = null;
                try {
                    cls = e.getClassName();
                } catch (Throwable ignored) {
                }
                String key = keyOf(pkg, cls);
                long ts = e.getTimeStamp();
                if (type == UsageEvents.Event.ACTIVITY_RESUMED) {
                    Act a = acts.get(key);
                    if (a == null) {
                        a = new Act();
                        a.pkg = pkg;
                        acts.put(key, a);
                    }
                    a.state = ST_RESUMED;
                    a.resumedAt = ts;
                    a.lastEventAt = ts;
                } else if (type == UsageEvents.Event.ACTIVITY_PAUSED) {
                    Act a = acts.get(key);
                    if (a != null) {
                        if (a.state == ST_RESUMED) a.state = ST_PAUSED;
                        a.lastEventAt = ts;
                    }
                } else if (type == UsageEvents.Event.ACTIVITY_STOPPED) {
                    Act removed = acts.remove(key);
                    if (removed == null && (cls == null || cls.isEmpty())) {
                        java.util.Iterator<Map.Entry<String, Act>> it = acts.entrySet().iterator();
                        while (it.hasNext()) {
                            Map.Entry<String, Act> en = it.next();
                            Act a = en.getValue();
                            if (pkg.equals(a.pkg) && a.state == ST_PAUSED) it.remove();
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static String pick() {
        String top = null;
        long topTs = Long.MIN_VALUE;
        for (Act a : acts.values()) {
            if (a.state != ST_RESUMED) continue;
            if (a.resumedAt > topTs) {
                topTs = a.resumedAt;
                top = a.pkg;
            }
        }
        if (top != null) return top;
        long latest = Long.MIN_VALUE;
        for (Act a : acts.values()) {
            if (a.lastEventAt > latest) {
                latest = a.lastEventAt;
                top = a.pkg;
            }
        }
        return top;
    }

    // ==================== 系统窗口/输入法过滤 ====================
    private static boolean isIgnoredPkg(Context c, String pkg) {
        if (pkg == null || pkg.isEmpty()) return true;
        if (pkg.indexOf('.') < 0) return true;
        switch (pkg) {
            case "android":
            case "com.android.systemui":
            case "com.oplus.systemui":
            case "com.coloros.systemui":
            case "com.android.intentresolver":
                return true;
            default:
                break;
        }
        return isImePackage(c, pkg);
    }

    private static final Object IME_LOCK = new Object();
    private static java.util.Set<String> imeCache = new java.util.HashSet<>();
    private static long imeCacheAt = 0L;

    private static boolean isImePackage(Context c, String pkg) {
        long now = System.currentTimeMillis();
        synchronized (IME_LOCK) {
            if (imeCacheAt == 0L || now - imeCacheAt > 60000L) {
                imeCacheAt = now;
                java.util.Set<String> s = new java.util.HashSet<>();
                try {
                    android.view.inputmethod.InputMethodManager imm =
                            (android.view.inputmethod.InputMethodManager) c.getSystemService(Context.INPUT_METHOD_SERVICE);
                    if (imm != null) {
                        for (android.view.inputmethod.InputMethodInfo info : imm.getInputMethodList()) {
                            if (info != null && info.getPackageName() != null) s.add(info.getPackageName());
                        }
                    }
                    String def = android.provider.Settings.Secure.getString(c.getContentResolver(),
                            android.provider.Settings.Secure.DEFAULT_INPUT_METHOD);
                    if (def != null && !def.isEmpty()) {
                        int i = def.indexOf('/');
                        s.add(i > 0 ? def.substring(0, i) : def);
                    }
                } catch (Throwable ignored) {
                }
                imeCache = s;
            }
            return imeCache.contains(pkg);
        }
    }
}
