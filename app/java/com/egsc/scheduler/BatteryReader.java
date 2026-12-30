package com.egsc.scheduler;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.PowerManager;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;

/**
 * 统一的电池数据读取（实时功耗 / 电流 / 电压 / 电量 / 温度 / 屏幕状态）。
 * 兼容 ColorOS/OPPO 等非标准 sysfs 单位（mA/mV 与 µA/µV），并支持双电芯（串联）计算：
 * 双电芯时机型上报的 voltage_now 是单芯电压、current_now 是单芯电流，
 * 实际总功耗需要把电流 ×2（等价于 Scene 的「串联双电池」开关）。
 */
public final class BatteryReader {

    public static final int DUAL_SINGLE = 1;
    public static final int DUAL_DOUBLE = 2;

    private BatteryReader() {
    }

    public static final class Snapshot {
        /** 电量百分比，-1 未知 */
        public int level = -1;
        /** 温度（0.1℃），Integer.MIN_VALUE 未知 */
        public int tempTenths = Integer.MIN_VALUE;
        /** 电压（mV），-1 未知（双电芯时保持设备上报的单芯/总电压原值） */
        public int voltageMv = -1;
        /** 电流绝对值（µA，已按单位与双电芯倍率换算），MIN_VALUE 未知 */
        public long currentUa = Long.MIN_VALUE;
        /** 单芯原始电流绝对值（µA，未乘双电芯倍率），MIN_VALUE 未知 */
        public long rawCurrentUa = Long.MIN_VALUE;
        /** 功耗 W（已含双电芯倍率，非负），-1 未知 */
        public double watts = -1;
        /** 带符号功耗 W（Scene 风格：耗电/放电为负，充电为正），0 未知 */
        public double signedWatts = 0;
        /** BatteryManager.BATTERY_STATUS_*，-1 未知 */
        public int status = -1;
        public boolean charging = false;
        public boolean screenOn = false;
        /** 当前双电芯设置：1 单电芯 / 2 双电芯（开关关/开） */
        public int dualMode = DUAL_SINGLE;
        /** 本次读取是否按双电芯 ×2 计算 */
        public boolean dualApplied = false;
        /** 自动检测结果（供界面显示） */
        public boolean autoDual = false;
        /** 设计容量（mAh），-1 未知 */
        public int designMah = -1;
    }

    private static final String OPLUS_GAUGE =
            "/sys/devices/platform/soc/soc:oplus,mms_gauge/oplus_mms/gauge/battery/";
    /** 模块耗电采样守护（EG_D）判定的电流单位（ua / ma），App 与守护共用同一口径 */
    private static final String MODULE_UNIT_FILE = "/data/adb/EG_SC/power.unit";
    private static final String[] CUR_PATHS = {
            "/sys/class/power_supply/battery/current_now",
            "/sys/class/power_supply/battery/current_avg",
            "/sys/class/power_supply/bms/current_now",
            "/sys/class/power_supply/bms/current_avg",
            OPLUS_GAUGE + "current_now",
            "/sys/class/power_supply/battery/input_current_now"
    };
    private static final String[] VOLT_PATHS = {
            "/sys/class/power_supply/battery/voltage_now",
            "/sys/class/power_supply/bms/voltage_now",
            OPLUS_GAUGE + "voltage_now"
    };

    public static Snapshot read(Context context) {
        Snapshot s = new Snapshot();
        Context c = context.getApplicationContext();
        int intentVoltMv = -1;
        try {
            Intent bi = c.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (bi != null) {
                int level = bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = bi.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
                if (level >= 0 && scale > 0) s.level = Math.round(level * 100f / scale);
                s.tempTenths = bi.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
                intentVoltMv = bi.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1);
                s.status = bi.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            }
        } catch (Exception ignored) {
        }
        if (s.level < 0) {
            try {
                BatteryManager bm = (BatteryManager) c.getSystemService(Context.BATTERY_SERVICE);
                if (bm != null) s.level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
            } catch (Exception ignored) {
            }
        }
        if (s.status < 0) {
            String st = readSysText("/sys/class/power_supply/battery/status");
            if (st != null) {
                st = st.toLowerCase();
                // 注意顺序："discharging" / "not charging" 都包含 "charging"，必须先判断
                if (st.contains("discharging")) s.status = BatteryManager.BATTERY_STATUS_DISCHARGING;
                else if (st.contains("not")) s.status = BatteryManager.BATTERY_STATUS_NOT_CHARGING;
                else if (st.contains("charging")) s.status = BatteryManager.BATTERY_STATUS_CHARGING;
                else if (st.contains("full")) s.status = BatteryManager.BATTERY_STATUS_FULL;
            }
        }
        if (s.status < 0) {
            // 某些设备没有 sticky 广播状态，用电流符号兜底（Android 约定放电为负）
            long raw = readFirst(CUR_PATHS);
            if (raw != Long.MIN_VALUE) {
                s.status = raw < 0 ? BatteryManager.BATTERY_STATUS_DISCHARGING
                        : BatteryManager.BATTERY_STATUS_CHARGING;
            }
        }
        s.charging = s.status == BatteryManager.BATTERY_STATUS_CHARGING
                || s.status == BatteryManager.BATTERY_STATUS_FULL;
        try {
            PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
            s.screenOn = pm != null && pm.isInteractive();
        } catch (Exception ignored) {
        }
        if (s.tempTenths == Integer.MIN_VALUE) {
            long t = readFirst("/sys/class/power_supply/battery/temp",
                    "/sys/class/power_supply/bms/temp",
                    OPLUS_GAUGE + "temp");
            if (t != Long.MIN_VALUE) s.tempTenths = (int) t;
        }

        s.designMah = toMah(readFirst(
                "/sys/class/power_supply/battery/charge_full_design",
                "/sys/class/power_supply/bms/charge_full_design",
                OPLUS_GAUGE + "charge_full_design"));

        // 电压：优先 sysfs（与 Scene 同源，自适应 µV / mV），缺失再用系统广播 mV
        int voltMv = -1;
        long v = readFirst(VOLT_PATHS);
        if (v > 0) voltMv = unitToMv(v);
        if (voltMv <= 0) voltMv = intentVoltMv;
        s.voltageMv = voltMv;

        // 电流：与 Scene 一致优先 BatteryManager.CURRENT_NOW，再读 sysfs 兜底
        // 单位判定与模块守护 egsc_power.sh 保持一致（设备固定上报 µA 或 mA；优先复用守护写下的
        // power.unit，没有才自己判定并缓存），避免待机小电流跨过 20mA 阈值时 1000 倍跳变
        long rawCur = Long.MIN_VALUE;
        try {
            BatteryManager bm = (BatteryManager) c.getSystemService(Context.BATTERY_SERVICE);
            if (bm != null) {
                long cur = bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
                if (cur != Long.MIN_VALUE && cur != 0) rawCur = cur;
            }
        } catch (Exception ignored) {
        }
        if (rawCur == Long.MIN_VALUE) rawCur = readFirst(CUR_PATHS);
        long curUa = Long.MIN_VALUE;
        if (rawCur != Long.MIN_VALUE && rawCur != 0) {
            long a = Math.abs(rawCur);
            String modUnit = readSysText(MODULE_UNIT_FILE);
            if (!"ua".equals(modUnit) && !"ma".equals(modUnit)) modUnit = null;
            String unit = modUnit != null ? modUnit : Store.getPowerCurrentUnit(c);
            boolean unitUa;
            if ("ua".equals(unit)) {
                unitUa = true;
            } else if ("ma".equals(unit)) {
                if (a >= 20000L) {
                    unitUa = true;
                    Store.setPowerCurrentUnit(c, "ua");
                } else {
                    unitUa = false;
                }
            } else if (a >= 20000L) {
                unitUa = true;
                Store.setPowerCurrentUnit(c, "ua");
            } else if (s.screenOn || s.charging) {
                // 亮屏/充电真实电流通常 >20mA：<20000 即 mA 设备
                unitUa = false;
                Store.setPowerCurrentUnit(c, "ma");
            } else {
                // 熄屏未充电的模糊小电流：按 µA 显示但不固化，避免把 µA 设备误缓存成 mA
                unitUa = true;
            }
            curUa = unitUa ? a : a * 1000L;
            // 合理性兜底：单位缓存错误导致 >12A 的离谱读数时按 µA 重新解释并修正本地缓存
            if (curUa > 12000000L) {
                curUa = a;
                if (modUnit == null) Store.setPowerCurrentUnit(c, "ua");
            }
        }
        if (curUa != Long.MIN_VALUE && curUa > 0) {
            // 个别节点数值异常小时（如单位换算后仍为 0）不视为有效
            if (curUa < 100L) curUa = Long.MIN_VALUE;
        }
        s.rawCurrentUa = curUa;
        s.autoDual = detectDual(c, s);
        s.dualMode = Store.getPowerDualMode(c);
        // 与 Scene 一致：仅开关开启（DUAL_DOUBLE）时电流 ×2；电压保持单芯电压
        boolean dual = s.dualMode == DUAL_DOUBLE;
        // Scene 中电压 > 5.0V 视为已上报串联总压（或整机电流），此时不再 ×2
        if (dual && voltMv > 5000) dual = false;
        s.dualApplied = dual;
        if (dual && curUa != Long.MIN_VALUE) curUa *= 2L;
        // 对外只提供非负功耗（放电电流在系统里为负，统一取绝对值）；异常/未知置 -1
        curUa = Math.abs(curUa);
        s.currentUa = curUa;
        if (curUa != Long.MIN_VALUE && curUa > 0 && voltMv > 0) {
            // 与 Scene 相同：W = |mA| × V / 1000
            double w = Math.abs((curUa / 1000.0) * (voltMv / 1000.0) / 1000.0);
            w = (w > 0 && !Double.isNaN(w) && !Double.isInfinite(w)) ? w : -1;
            s.watts = w;
            if (w > 0) {
                // 通知等界面按 Scene 风格显示带符号功耗：耗电（放电/未充电）为负，充电为正
                s.signedWatts = s.charging ? w : -w;
            }
        }
        return s;
    }

    /**
     * 双电芯自动检测：
     * 1) 明确标志文件 / uevent 中的 cells / dual 信息；
     * 2) 设计容量为单芯容量（≤3500mAh）且当前电压为单芯电压（<6V）视为串联双芯。
     * 现在由耗电统计页「双电芯」开关决定：开 = ×2，关 = 单电芯（自动检测仅保留作参考）。
     */
    private static boolean detectDual(Context c, Snapshot s) {
        String cells = readSysText("/sys/class/power_supply/battery/cells");
        if (cells != null) {
            try {
                if (Integer.parseInt(cells.trim()) >= 2) return true;
            } catch (Exception ignored) {
            }
        }
        String dual = readSysText("/sys/class/power_supply/battery/dual_battery");
        if ("1".equals(dual)) return true;
        File ue = new File("/sys/class/power_supply/battery/uevent");
        if (ue.exists()) {
            try {
                BufferedReader br = new BufferedReader(new FileReader(ue));
                try {
                    String line;
                    while ((line = br.readLine()) != null) {
                        String u = line.toUpperCase();
                        if (u.contains("CELLS=") && !u.contains("CELLS=1")) return true;
                        if (u.contains("DUAL_BATTERY=") && !u.contains("DUAL_BATTERY=0")) return true;
                        if (u.contains("MULTI_BATTERY") && !u.contains("=0")) return true;
                    }
                } finally {
                    br.close();
                }
            } catch (Exception ignored) {
            }
        }
        if (s.designMah > 0 && s.designMah <= 3500 && s.voltageMv > 0 && s.voltageMv < 6000) {
            return true;
        }
        return false;
    }

    /** 电量容量节点换算为 mAh：>20000 视为 µAh，否则已是 mAh */
    private static int toMah(long raw) {
        if (raw <= 0) return -1;
        long mah = raw > 20000L ? raw / 1000L : raw;
        if (mah > 30000L) return -1;
        return (int) mah;
    }

    private static int unitToMv(long v) {
        if (v <= 0) return -1;
        if (v > 100000L) return (int) (v / 1000L);
        return (int) v;
    }

    private static long readFirst(String... paths) {
        for (String p : paths) {
            long v = readLong(p);
            if (v != Long.MIN_VALUE && v != 0) return v;
        }
        return Long.MIN_VALUE;
    }

    /** 读取 sysfs 数值，兼容小数与单位后缀，失败返回 MIN_VALUE */
    public static long readLong(String path) {
        try {
            BufferedReader br = new BufferedReader(new FileReader(path));
            try {
                String s = br.readLine();
                if (s != null) {
                    s = s.trim();
                    if (!s.isEmpty()) {
                        try {
                            return Math.round(Double.parseDouble(s));
                        } catch (Exception ignored) {
                            int i = 0;
                            if (i < s.length() && (s.charAt(i) == '-' || s.charAt(i) == '+')) i++;
                            int st = i;
                            while (i < s.length() && (Character.isDigit(s.charAt(i)) || s.charAt(i) == '.')) i++;
                            if (i > st) {
                                try {
                                    return Math.round(Double.parseDouble(s.substring(0, i)));
                                } catch (Exception ignored2) {
                                }
                            }
                        }
                    }
                }
            } finally {
                br.close();
            }
        } catch (Exception ignored) {
        }
        return Long.MIN_VALUE;
    }

    /** 读取 sysfs 文本（单行），失败返回 null */
    public static String readSysText(String path) {
        try {
            BufferedReader br = new BufferedReader(new FileReader(path));
            try {
                String s = br.readLine();
                return s == null ? null : s.trim();
            } finally {
                br.close();
            }
        } catch (Exception ignored) {
            return null;
        }
    }
}
