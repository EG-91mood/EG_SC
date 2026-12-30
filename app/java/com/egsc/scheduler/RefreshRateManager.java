package com.egsc.scheduler;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.view.Display;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 刷新率管理：与模块脚本 egsc_refresh.sh 交互（活动 / 闲置双档 + 常驻严格保持）。
 * 面板刷新率档位由系统 Display 支持模式自动识别，默认活动 120Hz、闲置 60Hz。
 */
public final class RefreshRateManager {

    private RefreshRateManager() {}

    public static class Info {
        public boolean available = false;
        public boolean enabled = false;
        public int activeHz = 120;
        public int idleHz = 60;
        public int gameHz = 120;
        public int factoryHz = 120;
        public int hz = 0;
        public String state = "off";
        public String pkg = "";
        public boolean overclock = false;
        public boolean daemon = false;
    }

    public static class Panel {
        public int[] rates = new int[]{60, 90, 120, 144};
        public int maxHz = 120;
        public int currentHz = 60;
        public int width = 0;
        public int height = 0;
    }

    private static String scriptCmd() {
        return "MOD=" + Module.DIR + ";"
                + "[ -f $MOD/egsc_refresh.sh ] || { echo ERR_NO_SCRIPT; exit 21; };"
                + "sh $MOD/egsc_refresh.sh ";
    }

    /** 读取模块刷新率状态（未刷入模块/脚本时 available=false，保持默认值） */
    public static Info status() {
        Info i = new Info();
        RootShell.Result r = RootShell.exec(scriptCmd() + "status 2>&1", 12);
        if (r.output == null || r.output.contains("ERR_NO_SCRIPT")) {
            return i;
        }
        boolean any = false;
        for (String line : r.output.split("\n")) {
            line = line.trim();
            int eq = line.indexOf('=');
            if (eq <= 0) continue;
            String k = line.substring(0, eq).trim();
            String v = line.substring(eq + 1).trim();
            if ("enabled".equals(k)) {
                i.enabled = "1".equals(v);
                any = true;
            } else if ("active_hz".equals(k)) {
                i.activeHz = parseHz(v, 120);
            } else if ("idle_hz".equals(k)) {
                i.idleHz = parseHz(v, 60);
            } else if ("game_hz".equals(k)) {
                i.gameHz = parseHz(v, 120);
            } else if ("factory_hz".equals(k)) {
                i.factoryHz = parseHz(v, 120);
            } else if ("state".equals(k)) {
                i.state = v.isEmpty() ? "off" : v;
                any = true;
            } else if ("hz".equals(k)) {
                i.hz = parseHz(v, 0);
            } else if ("pkg".equals(k)) {
                i.pkg = v;
            } else if ("overclock".equals(k)) {
                i.overclock = "1".equals(v);
            } else if ("daemon".equals(k)) {
                i.daemon = "1".equals(v);
            }
        }
        i.available = any;
        if (!i.enabled) {
            i.state = "off";
            i.hz = 0;
            i.pkg = "";
            i.overclock = false;
        } else if (i.hz > i.factoryHz) {
            i.overclock = true;
        }
        return i;
    }

    private static int parseHz(String v, int def) {
        try {
            int n = Integer.parseInt(v.trim());
            if (n >= 0 && n <= 300) return n;
        } catch (Exception ignored) {
        }
        return def;
    }

    /** 启用并立即按目标档下发（涉及超频会逐档升降）、拉起守护 */
    public static RootShell.Result on(int activeHz, int idleHz, int gameHz, int factoryHz) {
        return RootShell.exec(scriptCmd() + "on " + activeHz + " " + idleHz + " "
                + gameHz + " " + factoryHz + " 2>&1", 25);
    }

    /** App 开机接管：在 root 会话（su）环境重拉刷新率守护/触摸监听并整套下发一次 */
    public static RootShell.Result appBoot() {
        return RootShell.exec(scriptCmd() + "appboot 2>&1", 20);
    }

    /** 关闭并恢复系统自动刷新率 */
    public static RootShell.Result off() {
        return RootShell.exec(scriptCmd() + "off 2>&1", 15);
    }

    /** 保存全部档位配置（保持当前启停状态） */
    public static RootShell.Result save(int activeHz, int idleHz, int gameHz, int factoryHz) {
        return RootShell.exec(scriptCmd() + "save " + activeHz + " " + idleHz + " "
                + gameHz + " " + factoryHz + " 2>&1", 12);
    }

    /** 设置指定应用刷新率（hz=0 移除指定） */
    public static RootShell.Result setApp(String pkg, int hz) {
        if (pkg == null || pkg.isEmpty()) return new RootShell.Result(-3, "ERR pkg");
        return RootShell.exec(scriptCmd() + "app " + pkg + " " + hz + " 2>&1", 10);
    }

    /** 读取指定应用刷新率配置（pkg → hz），按文件顺序返回 */
    public static Map<String, Integer> readApps() {
        Map<String, Integer> out = new LinkedHashMap<>();
        RootShell.Result r = RootShell.exec("cat /data/adb/EG_SC/refresh.apps 2>/dev/null", 6);
        if (r.output == null || r.output.trim().isEmpty()) return out;
        for (String line : r.output.split("\n")) {
            line = line.trim();
            int eq = line.indexOf('=');
            if (eq <= 0) continue;
            String pkg = line.substring(0, eq).trim();
            int hz = parseHz(line.substring(eq + 1).trim(), 0);
            if (!pkg.isEmpty() && hz >= 20 && hz <= 300) out.put(pkg, hz);
        }
        return out;
    }

    /** 开机入口：配置为启用时确保守护在跑（已在运行则无操作） */
    public static RootShell.Result boot() {
        return RootShell.exec(scriptCmd() + "boot 2>&1", 10);
    }

    /** 从系统 Display 自动识别面板刷新率档位与当前分辨率/刷新率 */
    public static Panel panel(Context context) {
        Panel p = new Panel();
        try {
            DisplayManager dm = (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
            if (dm == null) return p;
            Display d = dm.getDisplay(Display.DEFAULT_DISPLAY);
            if (d == null) return p;
            Display.Mode cur = d.getMode();
            if (cur != null) {
                p.currentHz = normalizeHz(cur.getRefreshRate());
                p.width = cur.getPhysicalWidth();
                p.height = cur.getPhysicalHeight();
            }
            Display.Mode[] modes = d.getSupportedModes();
            Set<Integer> set = new TreeSet<>();
            if (modes != null) {
                for (Display.Mode m : modes) {
                    if (m == null) continue;
                    int hz = normalizeHz(m.getRefreshRate());
                    if (hz >= 48 && hz <= 300) set.add(hz);
                }
            }
            if (set.isEmpty()) {
                for (int v : new int[]{60, 90, 120, 144}) set.add(v);
            }
            if (p.currentHz >= 48 && p.currentHz <= 300) set.add(p.currentHz);
            p.rates = new int[set.size()];
            int n = 0;
            int max = 0;
            for (int v : set) {
                p.rates[n++] = v;
                if (v > max) max = v;
            }
            p.maxHz = max > 0 ? max : 120;
        } catch (Exception ignored) {
        }
        return p;
    }

    /** 把 59.94 / 119.88 / 143.8 之类归到整数档位 60 / 120 / 144 */
    private static int normalizeHz(float raw) {
        int r = Math.round(raw);
        if (r <= 0) r = 60;
        return r;
    }
}
