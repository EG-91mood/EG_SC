package com.egsc.scheduler;

import java.util.ArrayList;
import java.util.List;

/**
 * 深度睡眠配置与守护交互（模块脚本 /data/adb/modules/EG_SC/egsc_deepsleep.sh，
 * 深睡逻辑复刻 Mess1on/Soc-Freqcap：熄屏 20 秒准备白名单、60 秒 force-idle deep、
 * 1/5/30/60 分钟复查、闹钟/媒体/游戏/投屏保护、快照账本还原）。
 * 配置存放在 /data/adb/EG_SC/dsleep.conf：
 *   enable=0|1      熄屏进入 Doze 总开关
 *   white=包名...   永久豁免（写入系统 Doze 白名单，关闭深睡也保留）
 *   push=包名...    推送白名单（深睡收口期间临时加白，退出自动撤销）
 */
public final class DeepSleep {

    public static final class Info {
        public boolean enable = false;
        public boolean running = false;
        public String state = "off";
        public String phase = "waiting";
        public String alarm = "unknown";
        public boolean idle = false;
        public boolean active = false;
        public boolean force = false;
        public List<String> white = new ArrayList<>();
        public List<String> push = new ArrayList<>();
    }

    private DeepSleep() {}

    private static String script() {
        return "sh " + Module.DIR + "/egsc_deepsleep.sh";
    }

    /** 读取配置与守护状态；失败返回默认（关闭） */
    public static Info get() {
        Info i = new Info();
        try {
            RootShell.Result r = RootShell.exec(script() + " get 2>/dev/null", 12);
            if (r == null || r.output == null) return i;
            for (String raw : r.output.split("\n")) {
                String line = raw.trim();
                if (line.startsWith("enable=")) {
                    i.enable = "1".equals(line.substring(7).trim());
                } else if (line.startsWith("running=")) {
                    i.running = "1".equals(line.substring(8).trim());
                } else if (line.startsWith("state=")) {
                    i.state = line.substring(6).trim();
                } else if (line.startsWith("phase=")) {
                    i.phase = line.substring(6).trim();
                } else if (line.startsWith("alarm=")) {
                    i.alarm = line.substring(6).trim();
                } else if (line.startsWith("idle=")) {
                    i.idle = "1".equals(line.substring(5).trim());
                } else if (line.startsWith("active=")) {
                    i.active = "1".equals(line.substring(7).trim());
                } else if (line.startsWith("force=")) {
                    i.force = "1".equals(line.substring(6).trim());
                } else if (line.startsWith("white=")) {
                    i.white = splitList(line.substring(6));
                } else if (line.startsWith("push=")) {
                    i.push = splitList(line.substring(5));
                }
            }
        } catch (Throwable ignored) {
        }
        return i;
    }

    private static List<String> splitList(String s) {
        List<String> out = new ArrayList<>();
        if (s == null) return out;
        for (String p : s.split(",")) {
            String t = p.trim();
            if (!t.isEmpty() && !out.contains(t)) out.add(t);
        }
        return out;
    }

    public static boolean setEnable(boolean on) {
        return ok(RootShell.exec(script() + " set enable " + (on ? "1" : "0") + " 2>&1", 25));
    }

    public static boolean add(String key, String pkg) {
        if (!"white".equals(key) && !"push".equals(key)) return false;
        return ok(RootShell.exec(script() + " add " + key + " '" + escape(pkg) + "' 2>&1", 20));
    }

    public static boolean del(String key, String pkg) {
        if (!"white".equals(key) && !"push".equals(key)) return false;
        return ok(RootShell.exec(script() + " del " + key + " '" + escape(pkg) + "' 2>&1", 20));
    }

    private static String escape(String s) {
        if (s == null) return "";
        return s.replace("'", "");
    }

    private static boolean ok(RootShell.Result r) {
        return r != null && r.ok() && r.output != null && r.output.contains("OK");
    }
}
