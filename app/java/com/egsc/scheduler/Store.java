package com.egsc.scheduler;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.provider.MediaStore;

import org.json.JSONObject;

import java.util.Collection;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** 本地状态与规则：全局默认、应用规则、接管开关、最近应用结果 */
public final class Store {
    public static final String[] MODES = {"powersave", "balance", "performance", "fast"};
    public static final String[] MODE_NAMES = {"省电", "均衡", "性能", "极速"};
    /** ColorOS 专用版游戏配置的独立档位名称（日用配置仍用标准名） */
    public static final String[] COLOROS_GAME_MODE_NAMES = {"限频风驰", "原版增强风驰", "原版 Walt调度", "性能拉满"};
    /** 通用版游戏配置档位名称：极速档显示为「性能拉满」（日用极速仍按标准名显示） */
    public static final String[] COMMON_GAME_MODE_NAMES = {"省电", "均衡", "性能", "性能拉满"};
    public static final String[] MODE_DESCS = {
            "日用省电 · 频率上限收紧",
            "日用均衡 · 兼顾流畅与功耗",
            "日用性能 · 更积极的频率响应",
            "日用极速 · 接近满频输出"
    };

    private static final String PREF = "egsc_ctrl";

    private Store() {}

    private static SharedPreferences sp(Context c) {
        Context app = c.getApplicationContext();
        if (app == null) app = c;
        return app.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    public static boolean isValidMode(String m) {
        for (String x : MODES) if (x.equals(m)) return true;
        return false;
    }

    public static String modeName(String m) {
        if (m == null) return "—";
        for (int i = 0; i < MODES.length; i++) {
            if (MODES[i].equals(m)) return MODE_NAMES[i];
        }
        return "—";
    }

    /**
     * 按配置类型与版本取模式显示名：
     *   game + ColorOS 专用版使用独立档位名（限频风驰 / 原版增强风驰 / 原版 Walt调度 / 性能拉满）；
     *   game + 通用版使用（省电 / 均衡 / 性能 / 性能拉满）；
     *   日用配置使用标准名（省电 / 均衡 / 性能 / 极速）。
     */
    public static String modeName(String profile, String base, String m) {
        if (m == null) return "—";
        for (int i = 0; i < MODES.length; i++) {
            if (MODES[i].equals(m)) {
                if ("game".equals(profile)) {
                    if ("coloros".equals(base)) return COLOROS_GAME_MODE_NAMES[i];
                    return COMMON_GAME_MODE_NAMES[i];
                }
                return MODE_NAMES[i];
            }
        }
        return "—";
    }

    public static String modeDesc(String m) {
        if (m == null) return "";
        for (int i = 0; i < MODES.length; i++) {
            if (MODES[i].equals(m)) return MODE_DESCS[i];
        }
        return "";
    }

    // ---------- 基础版本 / 调度器解析 ----------
    public static String baseOf(String variant) {
        if (variant == null) return "coloros";
        String v = variant.trim();
        if (v.startsWith("common")) return "common";
        return "coloros";
    }

    public static String govOf(String variant) {
        if (variant != null && variant.trim().endsWith("conservative")) return "conservative";
        return "walt";
    }

    public static String baseName(String base) {
        return "common".equals(base) ? "通用版" : "ColorOS 专用版";
    }

    /** 简短版本名，用于顶部状态徽章 */
    public static String baseShortName(String base) {
        return "common".equals(base) ? "通用版" : "ColorOS";
    }

    public static String govName(String gov) {
        return "conservative".equals(gov) ? "Conservative" : "WALT";
    }

    /** 王者荣耀：通用版默认均衡 / ColorOS 版默认省电，其余游戏默认性能 */
    private static final String[] SGAME_PKGS = {
            "com.tencent.tmgp.sgame",
            "com.tencent.tmgp.sgamece",
            "com.levelinfinite.sgameGlobal"
    };

    public static boolean isSGame(String pkg) {
        if (pkg == null) return false;
        for (String x : SGAME_PKGS) if (x.equals(pkg)) return true;
        return false;
    }

    /**
     * 日用全局默认模式：日用配置已统一，开放 省电 / 均衡 / 性能 / 极速 四档。
     */
    public static boolean globalAllowed(String base, String mode) {
        return isValidMode(mode);
    }

    public static String clampGlobal(String base, String mode) {
        if (globalAllowed(base, mode)) return mode;
        return "balance";
    }

    // ---------- 全局默认 ----------
    public static String getGlobal(Context c) {
        return sp(c).getString("global_mode", "balance");
    }

    public static void setGlobal(Context c, String mode) {
        sp(c).edit().putString("global_mode", mode).apply();
    }

    /** 检测到版本后修正非法值：日用全局默认支持四档模式 */
    public static void ensureDefaults(Context c, String base) {
        String g = getGlobal(c);
        if (!globalAllowed(base, g)) {
            sp(c).edit().putString("global_mode", "balance").apply();
        }
    }

    // ---------- 相机默认极速 ----------
    /** 常见厂商相机包名（已安装才生效；另会补系统默认拍照处理者） */
    private static final String[] CAMERA_PKGS = {
            "com.oplus.camera", "com.coloros.camera", "com.oneplus.camera", "com.oppo.camera",
            "com.android.camera", "com.android.camera2",
            "com.google.android.GoogleCamera", "com.google.android.GoogleCameraEng",
            "com.sec.android.app.camera", "com.huawei.camera", "com.hihonor.camera",
            "com.miui.camera", "com.vivo.camera", "com.iqoo.camera", "com.meizu.camera",
            "com.zte.camera", "com.lenovo.camera"
    };

    public static boolean isCameraPkg(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        for (String p : CAMERA_PKGS) if (p.equals(pkg)) return true;
        return false;
    }

    private static boolean pkgInstalled(PackageManager pm, String pkg) {
        try {
            pm.getApplicationInfo(pkg, 0);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 本机已安装的相机应用包名：内置常见相机 + 系统默认 IMAGE_CAPTURE 处理者 */
    public static Set<String> cameraPackages(Context c) {
        Set<String> out = new HashSet<>();
        if (c == null) return out;
        Context app = c.getApplicationContext();
        if (app == null) app = c;
        try {
            PackageManager pm = app.getPackageManager();
            for (String p : CAMERA_PKGS) {
                if (pkgInstalled(pm, p)) out.add(p);
            }
            try {
                ResolveInfo ri = pm.resolveActivity(new Intent(MediaStore.ACTION_IMAGE_CAPTURE),
                        PackageManager.MATCH_DEFAULT_ONLY);
                if (ri != null && ri.activityInfo != null && ri.activityInfo.packageName != null
                        && !ri.activityInfo.packageName.equals(app.getPackageName())) {
                    out.add(ri.activityInfo.packageName);
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static Set<String> getCameraRemoved(Context c) {
        return copySet(sp(c).getStringSet("camera_removed", null));
    }

    private static void markCameraRemoved(Context c, String pkg) {
        Set<String> removed = getCameraRemoved(c);
        if (removed.add(pkg)) sp(c).edit().putStringSet("camera_removed", removed).apply();
    }

    private static void clearCameraRemoved(Context c, String pkg) {
        Set<String> removed = getCameraRemoved(c);
        if (removed.remove(pkg)) sp(c).edit().putStringSet("camera_removed", removed).apply();
    }

    /**
     * 自动给已安装的相机应用写入默认「极速」规则（只补还没有规则且未标记移除的相机），
     * 写入后会在应用页「其他指定应用」分组里展示；用户手动改档或移除后不再自动补。
     */
    public static void ensureDefaultRules(Context c) {
        try {
            Set<String> cams = cameraPackages(c);
            if (cams.isEmpty()) return;
            Map<String, String> m = getRules(c);
            Set<String> removed = getCameraRemoved(c);
            boolean changed = false;
            for (String pkg : cams) {
                if (m.containsKey(pkg) || removed.contains(pkg)) continue;
                m.put(pkg, "fast");
                changed = true;
            }
            if (changed) saveRules(c, m);
        } catch (Throwable ignored) {
        }
    }

    // ---------- 规则 ----------
    public static Map<String, String> getRules(Context c) {
        Map<String, String> map = new LinkedHashMap<>();
        try {
            JSONObject o = new JSONObject(sp(c).getString("rules", "{}"));
            Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                String v = o.optString(k, "");
                if (isValidMode(v)) map.put(k, v);
            }
        } catch (Exception ignored) {
        }
        return map;
    }

    public static String getRule(Context c, String pkg) {
        if (pkg == null) return null;
        return getRules(c).get(pkg);
    }

    private static void saveRules(Context c, Map<String, String> m) {
        try {
            JSONObject o = new JSONObject();
            for (Map.Entry<String, String> e : m.entrySet()) o.put(e.getKey(), e.getValue());
            sp(c).edit().putString("rules", o.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    public static void setRule(Context c, String pkg, String mode) {
        if (pkg == null) return;
        Map<String, String> m = getRules(c);
        if (mode == null || !isValidMode(mode)) {
            m.remove(pkg);
            // 用户手动把相机改回“跟随默认/移除”：记下来，不再自动补极速
            if (isCameraPkg(pkg) || cameraPackages(c).contains(pkg)) markCameraRemoved(c, pkg);
        } else {
            m.put(pkg, mode);
            if (isCameraPkg(pkg)) clearCameraRemoved(c, pkg);
        }
        saveRules(c, m);
    }

    /**
     * 游戏配置默认模式（未单独指定规则时）：
     *   - ColorOS 版：王者荣耀 → 省电，其他游戏 → 性能
     *   - 通用版：    王者荣耀 → 均衡，其他游戏 → 性能
     */
    public static String defaultGameMode(String base, String pkg) {
        if ("coloros".equals(base)) {
            return isSGame(pkg) ? "powersave" : "performance";
        }
        return isSGame(pkg) ? "balance" : "performance";
    }

    /**
     * 解析前台应用应使用的模式：
     *  1. 应用单独指定的规则优先
     *  2. 识别到的游戏 → 按当前游戏配置版本的默认模式（见 defaultGameMode）
     *  3. 其余 → 跟随日用全局默认
     */
    public static String resolveMode(Context c, String pkg, String base) {
        String r = getRule(c, pkg);
        if (r != null) return r;
        // 相机默认极速（ensureDefaultRules 尚未跑或规则被清但未标记移除时兜底）
        if (isCameraPkg(pkg) && !getCameraRemoved(c).contains(pkg)) return "fast";
        if (Apps.isGame(c, pkg)) {
            return defaultGameMode(base, pkg);
        }
        return getGlobal(c);
    }

    public static String resolveMode(Context c, String pkg) {
        return resolveMode(c, pkg, "coloros");
    }

    /** 解析使用哪套配置：识别到的游戏统一走游戏配置，其余走日用配置 */
    public static String resolveProfile(Context c, String pkg) {
        return Apps.isGame(c, pkg) ? "game" : "daily";
    }

    // ---------- 最近一次应用结果 ----------
    public static String getApplied(Context c) {
        return sp(c).getString("applied_mode", "");
    }

    public static void setApplied(Context c, String mode) {
        sp(c).edit().putString("applied_mode", mode == null ? "" : mode).apply();
    }

    /** 最近一次应用的配置类型：daily / game（非 game 的统一按 daily 处理） */
    public static String getAppliedProfile(Context c) {
        String p = sp(c).getString("applied_profile", "daily");
        return "game".equals(p) ? "game" : "daily";
    }

    public static void setAppliedProfile(Context c, String profile) {
        sp(c).edit().putString("applied_profile", "game".equals(profile) ? "game" : "daily").apply();
    }

    public static String getAppliedApp(Context c) {
        return sp(c).getString("applied_app", "");
    }

    public static void setAppliedApp(Context c, String pkg) {
        sp(c).edit().putString("applied_app", pkg == null ? "" : pkg).apply();
    }

    // ---------- 后台保活 / 后台隐藏 ----------
    public static boolean isHideRecents(Context c) {
        return sp(c).getBoolean("hide_recents", false);
    }

    public static void setHideRecents(Context c, boolean v) {
        sp(c).edit().putBoolean("hide_recents", v).apply();
    }

    /** 用户开启过无障碍保活（以 App 内记录为准，用于自动守护判断） */
    public static boolean isKeepAliveWanted(Context c) {
        return sp(c).getBoolean("keepalive_wanted", false);
    }

    public static void setKeepAliveWanted(Context c, boolean v) {
        sp(c).edit().putBoolean("keepalive_wanted", v).apply();
    }

    public static void setKeepAliveEditing(Context c, long t) {
        sp(c).edit().putLong("keepalive_editing", t).apply();
    }

    // ---------- 游戏应用：手动添加 / 手动移除 ----------
    private static Set<String> copySet(Set<String> src) {
        return src == null ? new HashSet<String>() : new HashSet<String>(src);
    }

    public static Set<String> getManualGames(Context c) {
        return copySet(sp(c).getStringSet("manual_games", null));
    }

    public static Set<String> getExcludedGames(Context c) {
        return copySet(sp(c).getStringSet("excluded_games", null));
    }

    public static boolean isManualGame(Context c, String pkg) {
        return pkg != null && getManualGames(c).contains(pkg);
    }

    /** 被用户从游戏列表移除的应用：不再按游戏处理（不自动套用游戏配置） */
    public static boolean isExcludedGame(Context c, String pkg) {
        return pkg != null && getExcludedGames(c).contains(pkg);
    }

    /** 手动把应用加入游戏列表（同时撤销之前的移除标记） */
    public static void addManualGame(Context c, String pkg) {
        if (pkg == null || pkg.isEmpty()) return;
        Set<String> manual = getManualGames(c);
        Set<String> excluded = getExcludedGames(c);
        manual.add(pkg);
        excluded.remove(pkg);
        sp(c).edit().putStringSet("manual_games", manual)
                .putStringSet("excluded_games", excluded).apply();
    }

    /** 从游戏列表移除：清除手动添加记录，并标记为排除，避免被自动识别再次带回 */
    public static void removeGames(Context c, Collection<String> pkgs) {
        if (pkgs == null || pkgs.isEmpty()) return;
        Set<String> manual = getManualGames(c);
        Set<String> excluded = getExcludedGames(c);
        for (String pkg : pkgs) {
            if (pkg == null || pkg.isEmpty()) continue;
            manual.remove(pkg);
            excluded.add(pkg);
        }
        sp(c).edit().putStringSet("manual_games", manual)
                .putStringSet("excluded_games", excluded).apply();
    }

    // ---------- 接管方式：app = 本 App 自动接管；third = 第三方（Scene 等）接管 ----------
    public static final String TAKEOVER_APP = "app";
    public static final String TAKEOVER_THIRD = "third";

    public static String getTakeover(Context c) {
        String v = sp(c).getString("takeover", TAKEOVER_APP);
        return TAKEOVER_THIRD.equals(v) ? TAKEOVER_THIRD : TAKEOVER_APP;
    }

    public static void setTakeover(Context c, String v) {
        sp(c).edit().putString("takeover", TAKEOVER_THIRD.equals(v) ? TAKEOVER_THIRD : TAKEOVER_APP).apply();
    }

    public static boolean isThirdPartyTakeover(Context c) {
        return TAKEOVER_THIRD.equals(getTakeover(c));
    }

    // ---------- 主题：默认浅色 ----------
    public static boolean isDarkTheme(Context c) {
        return sp(c).getBoolean("theme_dark", false);
    }

    public static void setDarkTheme(Context c, boolean dark) {
        sp(c).edit().putBoolean("theme_dark", dark).apply();
    }

    // ---------- 首次初始化引导 ----------
    public static boolean isSetupDone(Context c) {
        return sp(c).getBoolean("setup_done", false);
    }

    public static void setSetupDone(Context c, boolean done) {
        sp(c).edit().putBoolean("setup_done", done).apply();
    }

    // ---------- 耗电统计 ----------
    /** 双电芯计算模式：1 单电芯（关）/ 2 双电芯 ×2（开），默认单电芯 */
    public static int getPowerDualMode(Context c) {
        return sp(c).getInt("power_dual", BatteryReader.DUAL_SINGLE);
    }

    public static void setPowerDualMode(Context c, int mode) {
        sp(c).edit().putInt("power_dual", mode).apply();
    }

    /** 电流单位判定缓存："" 未判定 / "ua" 微安 / "ma" 毫安（参考 Scene 的固定电流单位，避免低电流误判） */
    public static String getPowerCurrentUnit(Context c) {
        return sp(c).getString("power_cur_unit", "");
    }

    public static void setPowerCurrentUnit(Context c, String unit) {
        sp(c).edit().putString("power_cur_unit", unit == null ? "" : unit).apply();
    }

    /** 当前统计周期（session）标识：为该周期的起始毫秒时间戳，0 表示尚未开始 */
    public static long getPowerSession(Context c) {
        return sp(c).getLong("power_session", 0L);
    }

    public static void setPowerSession(Context c, long ts) {
        sp(c).edit().putLong("power_session", ts).apply();
    }

    /** 上次采样时的充电状态：-1 未知 / 0 放电 / 1 充电 */
    public static int getPowerLastCharging(Context c) {
        return sp(c).getInt("power_last_charging", -1);
    }

    public static void setPowerLastCharging(Context c, int v) {
        sp(c).edit().putInt("power_last_charging", v).apply();
    }

    public static long getPowerLastTs(Context c) {
        return sp(c).getLong("power_last_ts", 0L);
    }

    public static void setPowerLastTs(Context c, long ts) {
        sp(c).edit().putLong("power_last_ts", ts).apply();
    }

    // ---------- 耗电统计：模块守护（EG_D）采样文件增量读取进度 ----------
    /** 已读到的守护采样日期 yyyyMMdd（空表示尚未读取） */
    public static String getPowerDaemonDay(Context c) {
        return sp(c).getString("power_daemon_day", "");
    }

    public static void setPowerDaemonDay(Context c, String day) {
        sp(c).edit().putString("power_daemon_day", day == null ? "" : day).apply();
    }

    /** 当天采样文件已读取到的字节偏移 */
    public static long getPowerDaemonOff(Context c) {
        return sp(c).getLong("power_daemon_off", 0L);
    }

    public static void setPowerDaemonOff(Context c, long off) {
        sp(c).edit().putLong("power_daemon_off", off).apply();
    }

    /** 已导入守护样本的最大时间戳（毫秒），用于去重与手动重置后跳过旧样本 */
    public static long getPowerDaemonLastTs(Context c) {
        return sp(c).getLong("power_daemon_last_ts", 0L);
    }

    public static void setPowerDaemonLastTs(Context c, long ts) {
        sp(c).edit().putLong("power_daemon_last_ts", ts).apply();
    }

}
