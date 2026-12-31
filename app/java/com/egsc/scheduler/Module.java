package com.egsc.scheduler;

/**
 * 与已刷入的 EG_SC 模块交互。
 * 模块目录 /data/adb/modules/EG_SC 下：
 *   variant —— 四值之一 common_walt / common_conservative / coloros_walt / coloros_conservative
 *   mode    —— 最近一次应用的模式（powersave/balance/performance/fast）
 *   power_switch.sh —— 接收模式参数并应用配置
 * App 只通过 Root 调用模块自带脚本，不内置调度引擎。
 */
public final class Module {
    public static final String DIR = "/data/adb/modules/EG_SC";

    public static class Info {
        public boolean present = false;
        public boolean disabled = false;
        public String variant = "coloros_walt";
        public String base = "coloros";
        public String gov = "walt";
        public String soc = "";
        public String modeFile = "";
    }

    private Module() {}

    private static String validVariant(String v) {
        if (v == null) return "coloros_walt";
        v = v.trim();
        if (v.equals("common")) v = "common_walt";
        if (v.equals("coloros")) v = "coloros_walt";
        if (v.equals("common_walt") || v.equals("common_conservative")
                || v.equals("coloros_walt") || v.equals("coloros_conservative")) {
            return v;
        }
        return "coloros_walt";
    }

    /** 读取模块状态；命令极简（仅 test/cat/grep/cut），避免复杂 shell 兼容问题 */
    public static Info loadInfo() {
        Info i = new Info();
        String cmd =
                "echo P=$([ -f " + DIR + "/power_switch.sh ] && echo 1 || echo 0);"
                + "echo D=$([ -f " + DIR + "/disable ] && echo 1 || echo 0);"
                + "echo V=$(cat " + DIR + "/variant 2>/dev/null);"
                + "echo S=$(getprop ro.soc.model 2>/dev/null | tr -d '\\r\\n');"
                + "echo M=$(cat " + DIR + "/mode 2>/dev/null)";
        RootShell.Result r = RootShell.exec(cmd, 12);
        if (r.code < 0) {
            // Root 不可用或超时：保持默认
            i.variant = "coloros_walt";
            i.base = "coloros";
            i.gov = "walt";
            return i;
        }
        for (String line : r.output.split("\n")) {
            line = line.trim();
            if (line.startsWith("P=")) {
                i.present = line.substring(2).trim().equals("1");
            } else if (line.startsWith("D=")) {
                i.disabled = line.substring(2).trim().equals("1");
            } else if (line.startsWith("V=")) {
                i.variant = validVariant(line.substring(2));
            } else if (line.startsWith("S=")) {
                i.soc = line.substring(2).trim();
            } else if (line.startsWith("M=")) {
                i.modeFile = line.substring(2).trim();
            }
        }
        i.base = Store.baseOf(i.variant);
        i.gov = Store.govOf(i.variant);
        if (!i.present) {
            i.variant = "coloros_walt";
            i.base = "coloros";
            i.gov = "walt";
        }
        return i;
    }

    /** 强制应用某个模式（日用配置）：先写 none 到 mode 绕过同模式早退，再执行脚本 */
    public static RootShell.Result applyMode(String mode) {
        return applyMode(mode, "daily", false);
    }

    public static RootShell.Result applyMode(String mode, boolean quiet) {
        return applyMode(mode, "daily", quiet);
    }

    public static RootShell.Result applyMode(String mode, String profile) {
        return applyMode(mode, profile, false);
    }

    /**
     * @param profile daily（日用）| game（游戏配置）
     * @param quiet   true 时传 EGSC_QUIET=1（周期重写用，不逐条写 OK 日志）
     */
    public static RootShell.Result applyMode(String mode, String profile, boolean quiet) {
        if (!Store.isValidMode(mode)) {
            return new RootShell.Result(-3, "无效的模式: " + mode);
        }
        if (!"game".equals(profile)) profile = "daily";
        String cmd = "MOD=" + DIR + ";"
                + "[ -f $MOD/power_switch.sh ] || { echo NO_MODULE; exit 21; };"
                + "echo none > $MOD/mode;"
                + (quiet ? "EGSC_QUIET=1 " : "")
                + "sh $MOD/power_switch.sh " + mode + " " + profile + " 2>&1;"
                + "rc=$?; echo __RC__$rc;"
                + "exit $rc";
        return RootShell.exec(cmd, 25);
    }

    /** 切换版本组合（variant = 游戏配置 base + 调速器 gov），并按当前前台类型立即应用模式 */
    public static RootShell.Result switchGovernor(String base, String gov, String mode, String profile) {
        String b = "common".equals(base) ? "common" : "coloros";
        String variant = b + ("conservative".equals(gov) ? "_conservative" : "_walt");
        String m = Store.isValidMode(mode) ? mode : Store.clampGlobal(b, mode);
        String pf = "game".equals(profile) ? "game" : "daily";
        String cmd = "MOD=" + DIR + ";"
                + "[ -f $MOD/power_switch.sh ] || { echo NO_MODULE; exit 21; };"
                + "printf '%s' '" + variant + "' > $MOD/variant;"
                + "echo none > $MOD/mode;"
                + "sh $MOD/power_switch.sh " + m + " " + pf + " 2>&1;"
                + "rc=$?; echo __RC__$rc;"
                + "exit $rc";
        return RootShell.exec(cmd, 25);
    }

    /** 同步接管方式到模块目录：third = 第三方接管，app = 本 App；供守护/开机脚本跳过自动调度 */
    public static RootShell.Result setTakeoverFlag(String takeover) {
        String v = "third".equals(takeover) ? "third" : "app";
        String cmd = "mkdir -p /data/adb/EG_SC;"
                + " echo '" + v + "' > /data/adb/EG_SC/takeover.tmp 2>/dev/null;"
                + " mv -f /data/adb/EG_SC/takeover.tmp /data/adb/EG_SC/takeover 2>/dev/null;"
                + " chmod 644 /data/adb/EG_SC/takeover 2>/dev/null";
        return RootShell.exec(cmd, 8);
    }

    /** 第三方接管时停止日用静止守护（若正在静止会先恢复当前日用配置） */
    public static RootShell.Result stopIdle() {
        String cmd = "MOD=" + DIR + ";"
                + " [ -f $MOD/egsc_idle.sh ] || exit 0;"
                + " sh $MOD/egsc_idle.sh stop >/dev/null 2>&1";
        return RootShell.exec(cmd, 12);
    }

}
