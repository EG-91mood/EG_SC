package com.egsc.scheduler;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 耗电统计（参考 Scene 的 PowerStat / Kin 的守护采样）：
 *   - 采样由模块守护 egsc_power.sh（EG_D）独立完成，不依赖 App 运行/前台：
 *     每 3 秒把 sysfs 电量、单芯电流、电压、温度、充电与亮屏状态及前台应用写入
 *     /data/adb/EG_SC/power-YYYYMMDD.log（保留 7 天）；
 *   - App 只负责增量导入：常驻服务或打开耗电页时把新样本搬进 SQLite，
 *     再按会话（session）聚合出「使用过程」曲线、平均功耗、理论续航、待机耗电、
 *     及按「游戏 / 应用」分组的耗电排行。
 *
 * 双电芯倍率在聚合时按当前开关动态换算（Scene 的「串联双电池」等价逻辑）。
 */
public final class PowerStats {

    private static final String DB_NAME = "power_stats.db";
    private static final int DB_VER = 3;
    private static final long KEEP_MS = 7L * 24 * 3600 * 1000;
    private static long lastPurgeAt = 0L;
    private static String cachedLabelPkg;
    private static String cachedLabel;

    private PowerStats() {
    }

    /** 汇总（同一会话内的放电数据） */
    public static final class Summary {
        public double mah;
        /** 消耗电量 Wh（电流 mA × 电压 V × 时长） */
        public double wh;
        /** 平均功耗 W（口径同 Scene：仅亮屏放电样本） */
        public double avgWatts;
        public double screenAvgWatts;
        /** 周期总时长（秒，含熄屏/充电） */
        public long sec;
        /** 亮屏放电时长（秒），页面「已使用」显示此项 */
        public long screenSec;
        public long dischargeSec;
        public long chargeSec;
        /** 亮屏放电平均电流 mA（用于理论续航） */
        public double avgCurMa;
        /** 加权平均温度（0.1℃），Integer.MIN_VALUE 表示无有效温度 */
        public int avgTempTenths = Integer.MIN_VALUE;
        public int maxTempTenths = Integer.MIN_VALUE;
        /** 放电期加权平均电压 V */
        public double avgVoltV;
        /** 待机（熄屏放电）平均电流 mA 与时长 */
        public double idleCurMa;
        public long idleSec;
        /** 待机（Scene 口径）：采样间隔 >10s 的休眠间隙总时长 ms 与期间电量下降（整数 %） */
        public long standbyGapMs;
        public int standbyDropPct;
        /** 放电记录（参考 BatteryRecorder）：亮屏 / 息屏消耗电量 Wh 与阶段电量下降（%） */
        public double screenWh;
        public double offWh;
        public int screenDropPct;
        public int offDropPct;
        public int startLevel = -1;
        public int endLevel = -1;
        public long startTs;
        public long endTs;
        /** 最后一条样本的充电状态：0 放电 / 1 充电 / -1 未知 */
        public int endCharging = -1;
        public int endStatus = -1;
        public int samples;
    }

    /** 单应用耗电条目（按「游戏 / 应用」分组展示） */
    public static final class AppRow {
        public String pkg;
        public String label;
        public double mah;
        public double watts;
        public double pct;
        public long sec;
        public long screenSec;
        /** 平均温度（℃），NaN 表示无数据 */
        public double avgTempC = Double.NaN;
        /** 最高温度（℃），NaN 表示无数据 */
        public double maxTempC = Double.NaN;
        public boolean game;
        /** 亮屏放电样本数（聚合「其他」时按样本数加权） */
        public int samples;
    }

    /** 历史记录（按会话聚合） */
    public static final class SessionInfo {
        public long session;
        public long startTs;
        public long endTs;
        public int samples;
        public long sec;
        public double wh;
        public double mah;
        public double avgWatts;
        public int startLevel = -1;
        public int endLevel = -1;
    }

    /** 「使用过程」曲线与时间轴的采样点 */
    public static final class Point {
        public long ts;
        public int level = -1;
        public String pkg;
        public boolean game;
        public boolean charging;
        public boolean screen;
    }

    private static final class Db extends SQLiteOpenHelper {
        Db(Context c) {
            super(c.getApplicationContext(), DB_NAME, null, DB_VER);
        }

        @Override
        public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE records("
                    + "_id INTEGER PRIMARY KEY AUTOINCREMENT,"
                    + "ts INTEGER NOT NULL,"
                    + "pkg TEXT,"
                    + "label TEXT,"
                    + "level INTEGER,"
                    + "cur_ma REAL,"
                    + "volt_v REAL,"
                    + "temp INTEGER,"
                    + "status INTEGER,"
                    + "charging INTEGER,"
                    + "screen INTEGER,"
                    + "dt INTEGER,"
                    + "session INTEGER,"
                    + "game INTEGER DEFAULT 0,"
                    + "raw_ma REAL)");
            db.execSQL("CREATE INDEX idx_power_session ON records(session)");
            db.execSQL("CREATE INDEX idx_power_ts ON records(ts)");
        }

        @Override
        public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            if (oldVersion < 2) {
                try {
                    db.execSQL("ALTER TABLE records ADD COLUMN game INTEGER DEFAULT 0");
                } catch (Exception ignored) {
                }
            }
            if (oldVersion < 3) {
                try {
                    db.execSQL("ALTER TABLE records ADD COLUMN raw_ma REAL");
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static String labelOfCached(Context c, String pkg) {
        if (pkg == null || pkg.isEmpty()) return "未知";
        if (pkg.equals(cachedLabelPkg) && cachedLabel != null) return cachedLabel;
        String l = null;
        try {
            l = Apps.labelOf(c, pkg);
        } catch (Exception ignored) {
        }
        if (l == null || l.isEmpty()) l = pkg;
        cachedLabelPkg = pkg;
        cachedLabel = l;
        return l;
    }

    /**
     * 当前双电芯开关对应的电流 SQL 表达式：
     * raw_ma 存在时按「当前开关」重算（开=单芯电流 ×2，关=单芯电流；电压 >5V 视为总压直报不再 ×2），
     * 旧数据（raw_ma 为空）沿用写入时的 cur_ma。
     */
    private static String curExpr(Context c) {
        boolean dual = Store.getPowerDualMode(c) == BatteryReader.DUAL_DOUBLE;
        if (dual) {
            return "(CASE WHEN raw_ma IS NOT NULL"
                    + " THEN raw_ma * (CASE WHEN volt_v>0 AND volt_v<=5.0 THEN 2 ELSE 1 END)"
                    + " ELSE cur_ma END)";
        }
        return "(CASE WHEN raw_ma IS NOT NULL THEN raw_ma ELSE cur_ma END)";
    }

    private static final long SYNC_GAP_MS = 5000L;
    private static long lastSyncAt = 0L;

    private static String nextDay(String day) {
        try {
            SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd", Locale.US);
            f.setLenient(false);
            Date d = f.parse(day);
            if (d == null) return null;
            Calendar cal = Calendar.getInstance();
            cal.setTime(d);
            cal.add(Calendar.DAY_OF_YEAR, 1);
            return f.format(cal.getTime());
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 从模块守护（EG_D）的采样文件增量导入样本到统计库。
     * 守护独立于 App 运行，App 长时间没开时样本仍在文件中累积，下次同步会补齐。
     *
     * @param force true 忽略节流（进入耗电页时立即读取）
     * @return 是否实际发起了读取
     */
    public static synchronized boolean syncFromDaemon(Context context, boolean force) {
        Context c = context.getApplicationContext();
        long now = System.currentTimeMillis();
        if (!force && now - lastSyncAt < SYNC_GAP_MS) return false;
        lastSyncAt = now;

        // 未来时间戳自愈（v1.68 事故遗留 / 系统时钟回拨）：导入进度或会话若远大于当前时间，
        // 后续新样本会被 tsMs <= curMaxTs 永久跳过；异常行在事务里清理。
        long futureLimit = now + 24L * 3600L * 1000L;
        long healFloor = now - 120000L;
        if (Store.getPowerDaemonLastTs(c) > futureLimit) Store.setPowerDaemonLastTs(c, healFloor);
        if (Store.getPowerLastTs(c) > futureLimit) Store.setPowerLastTs(c, healFloor);
        if (Store.getPowerSession(c) > futureLimit) Store.setPowerSession(c, healFloor);

        String today = new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date(now));
        String lastDay = Store.getPowerDaemonDay(c);
        long lastOff = Store.getPowerDaemonOff(c);
        List<String> days = new ArrayList<>();
        List<Long> starts = new ArrayList<>();
        if (lastDay != null && !lastDay.isEmpty() && lastDay.compareTo(today) <= 0) {
            String d = lastDay;
            for (int i = 0; i < 10; i++) {
                days.add(d);
                starts.add(i == 0 ? lastOff : 0L);
                if (d.equals(today)) break;
                String nd = nextDay(d);
                if (nd == null || nd.compareTo(today) > 0) break;
                d = nd;
            }
            if (days.isEmpty() || !today.equals(days.get(days.size() - 1))) {
                days.add(today);
                starts.add(0L);
            }
        } else {
            // 首次同步 / 时钟回拨：从今天文件头开始
            days.add(today);
            starts.add(0L);
        }

        long importedMaxTs = Store.getPowerDaemonLastTs(c);
        long session = Store.getPowerSession(c);
        int lastCharging = Store.getPowerLastCharging(c);
        long lastDtTs = Store.getPowerLastTs(c);
        boolean sessionDirty = false, chargingDirty = false, dtTsDirty = false;
        boolean anyRead = false;
        String outDay = lastDay == null ? "" : lastDay;
        long outOff = lastOff;

        Db helper = new Db(c);
        SQLiteDatabase db = null;
        try {
            for (int idx = 0; idx < days.size(); idx++) {
                String day = days.get(idx);
                long start = starts.get(idx);
                String path = "/data/adb/EG_SC/power-" + day + ".log";
                String cmd = "f=" + path + "; s=0; if [ -f \"$f\" ]; then s=$(stat -c %s \"$f\" 2>/dev/null); fi;"
                        + "case \"$s\" in ''|*[!0-9]*) s=0 ;; esac;"
                        + "echo \"#SIZE $s\";"
                        + "if [ \"$s\" -gt 0 ]; then"
                        + " if [ " + start + " -le \"$s\" ]; then o=" + start + "; else o=0; fi;"
                        + " if [ \"$o\" -gt 0 ]; then tail -c +$((o + 1)) \"$f\"; else cat \"$f\"; fi;"
                        + " fi; exit 0";
                RootShell.Result r = RootShell.exec(cmd, 30);
                if (r == null || !r.ok() || r.output == null) {
                    // 读取失败（Root 暂不可用等）：保留进度下次再试
                    break;
                }
                int hs = r.output.indexOf("#SIZE ");
                if (hs < 0) break;
                String[] lines = r.output.substring(hs).split("\n", -1);
                long size = 0;
                try {
                    size = Long.parseLong(lines[0].substring(6).trim());
                } catch (Exception ignored) {
                }
                long curMaxTs = importedMaxTs;
                long curSession = session;
                int curCharging = lastCharging;
                long curDtTs = lastDtTs;
                boolean curSessionDirty = false, curChargingDirty = false, curDtDirty = false;
                boolean committed = false;

                if (lines.length > 1) {
                    try {
                        if (db == null) {
                            db = helper.getWritableDatabase();
                            try {
                                db.delete("records", "ts > ?", new String[]{String.valueOf(futureLimit)});
                            } catch (Exception ignored) {
                            }
                        }
                        db.beginTransaction();
                        Map<String, String> labels = new HashMap<>();
                        for (int li = 1; li < lines.length; li++) {
                            String line = lines[li].trim();
                            if (line.isEmpty()) continue;
                            String[] p = line.split(",", -1);
                            if (p.length < 9) continue;
                            long tsSec;
                            try {
                                tsSec = Long.parseLong(p[0].trim());
                            } catch (Exception e) {
                                continue;
                            }
                            long tsMs = tsSec * 1000L;
                            if (tsMs > futureLimit) continue; // 异常未来样本丢弃，不推进进度
                            if (tsMs <= curMaxTs) continue; // 已导入 / 手动重置前的旧样本
                            String pkg = p[1].trim();
                            if (pkg.isEmpty() || "-".equals(pkg)) pkg = "unknown";
                            boolean game = "1".equals(p[2].trim());
                            int level = -1;
                            try {
                                level = Integer.parseInt(p[3].trim());
                            } catch (Exception ignored) {
                            }
                            double rawMa = 0;
                            try {
                                rawMa = Double.parseDouble(p[4].trim());
                            } catch (Exception ignored) {
                            }
                            if (rawMa < 0) rawMa = 0;
                            double voltV = 0;
                            try {
                                voltV = Double.parseDouble(p[5].trim()) / 1000.0;
                            } catch (Exception ignored) {
                            }
                            int temp = Integer.MIN_VALUE;
                            try {
                                temp = Integer.parseInt(p[6].trim());
                            } catch (Exception ignored) {
                            }
                            int charging = "1".equals(p[7].trim()) ? 1 : 0;
                            int screen = "1".equals(p[8].trim()) ? 1 : 0;
                            long dt = 3000L;
                            long prevDtTs = curDtTs;
                            boolean hasPrev = prevDtTs > 0;
                            if (hasPrev) {
                                long d = tsMs - prevDtTs;
                                if (d >= 0 && d <= 15000L) dt = d;
                                // 间隔过大（守护被休眠等）：保持默认 3000，避免把空档全算给某个应用
                            }
                            // 首次或充放电切换时开启新周期（与旧实时采样逻辑一致）
                            if (curSession <= 0 || (curCharging != -1 && curCharging != charging)) {
                                curSession = tsMs;
                                curSessionDirty = true;
                            }
                            if (curCharging != charging) {
                                curCharging = charging;
                                curChargingDirty = true;
                            }
                            String label = labels.get(pkg);
                            if (label == null) {
                                label = labelOfCached(c, pkg);
                                labels.put(pkg, label);
                            }
                            // 区间归属前一样本（BatteryRecorder 口径）：从上一行到本行的时长属于
                            // 上一行的前台应用/状态；上一条可能已在上轮同步入库，需就地更新它的 dt。
                            if (hasPrev) {
                                db.execSQL("UPDATE records SET dt=? WHERE _id="
                                                + "(SELECT _id FROM records WHERE ts=? ORDER BY _id DESC LIMIT 1)",
                                        new Object[]{dt, prevDtTs});
                            }
                            ContentValues v = new ContentValues();
                            v.put("ts", tsMs);
                            v.put("pkg", pkg);
                            v.put("label", label);
                            v.put("level", level);
                            v.put("cur_ma", rawMa);
                            v.put("raw_ma", rawMa);
                            v.put("volt_v", voltV);
                            v.put("temp", temp);
                            v.put("status", charging == 1 ? 2 : 3);
                            v.put("charging", charging);
                            v.put("screen", screen);
                            // 新行先占位 3000ms；下一条样本到达时按实际差值回填（最后一条保持占位）
                            v.put("dt", 3000L);
                            v.put("session", curSession);
                            v.put("game", game ? 1 : 0);
                            db.insert("records", null, v);
                            curMaxTs = tsMs;
                            curDtTs = tsMs;
                            curDtDirty = true;
                        }
                        if (now - lastPurgeAt > 3600000L) {
                            lastPurgeAt = now;
                            db.delete("records", "ts < ?", new String[]{String.valueOf(now - KEEP_MS)});
                        }
                        db.setTransactionSuccessful();
                        committed = true;
                    } catch (Exception ignored) {
                    } finally {
                        try {
                            db.endTransaction();
                        } catch (Exception ignored) {
                        }
                    }
                }
                if (committed || lines.length <= 1) {
                    importedMaxTs = curMaxTs;
                    session = curSession;
                    lastCharging = curCharging;
                    lastDtTs = curDtTs;
                    if (curSessionDirty) sessionDirty = true;
                    if (curChargingDirty) chargingDirty = true;
                    if (curDtDirty) dtTsDirty = true;
                    anyRead = true;
                    outDay = day;
                    outOff = size;
                } else {
                    break;
                }
            }
        } catch (Exception ignored) {
        } finally {
            try {
                if (db != null) db.close();
            } catch (Exception ignored) {
            }
            try {
                helper.close();
            } catch (Exception ignored) {
            }
        }

        if (anyRead) {
            Store.setPowerDaemonDay(c, outDay);
            Store.setPowerDaemonOff(c, outOff);
            Store.setPowerDaemonLastTs(c, importedMaxTs);
            if (sessionDirty) Store.setPowerSession(c, session);
            if (chargingDirty) Store.setPowerLastCharging(c, lastCharging);
            if (dtTsDirty) Store.setPowerLastTs(c, lastDtTs);
        }
        return anyRead;
    }

    /** 重置统计：开启新周期（历史数据按 7 天保留策略自动清理），并跳过守护文件中已有的旧样本 */
    public static void resetSession(Context c) {
        long now = System.currentTimeMillis();
        Store.setPowerSession(c, now);
        Store.setPowerLastTs(c, 0L);
        Store.setPowerLastCharging(c, -1);
        Store.setPowerDaemonLastTs(c, now);
        lastSyncAt = 0L;
    }

    /** 当前周期汇总（只统计非充电样本的耗电） */
    public static Summary summary(Context c, long session) {
        Summary out = new Summary();
        Db helper = new Db(c);
        try {
            SQLiteDatabase db = helper.getReadableDatabase();
            String cur = curExpr(c);
            Cursor cu = db.rawQuery(
                    "SELECT COUNT(*),"
                            + " SUM(dt),"
                            + " SUM(CASE WHEN screen=1 AND charging=0 THEN dt ELSE 0 END),"
                            + " SUM(CASE WHEN charging=0 THEN " + cur + "*dt/3600000.0 ELSE 0 END),"
                            + " SUM(CASE WHEN charging=0 THEN " + cur + "*volt_v*dt ELSE 0 END),"
                            + " SUM(CASE WHEN charging=0 THEN dt ELSE 0 END),"
                            + " SUM(CASE WHEN charging=0 AND screen=1 THEN " + cur + "*volt_v*dt ELSE 0 END),"
                            + " SUM(CASE WHEN charging=0 AND screen=1 THEN dt ELSE 0 END),"
                            + " SUM(CASE WHEN charging=1 THEN dt ELSE 0 END),"
                            + " SUM(CASE WHEN charging=0 THEN " + cur + "*dt ELSE 0 END),"
                            + " SUM(CASE WHEN charging=0 AND temp>0 AND temp<1500 THEN temp*dt ELSE 0 END),"
                            + " SUM(CASE WHEN charging=0 AND temp>0 AND temp<1500 THEN dt ELSE 0 END),"
                            + " MAX(CASE WHEN charging=0 AND temp>0 AND temp<1500 THEN temp ELSE NULL END),"
                            + " SUM(CASE WHEN charging=0 AND volt_v>0 THEN volt_v*dt ELSE 0 END),"
                            + " SUM(CASE WHEN charging=0 AND volt_v>0 THEN dt ELSE 0 END),"
                            + " MIN(ts), MAX(ts),"
                            + " SUM(CASE WHEN screen=0 AND charging=0 THEN " + cur + "*dt ELSE 0 END),"
                            + " SUM(CASE WHEN screen=0 AND charging=0 THEN dt ELSE 0 END),"
                            + " SUM(CASE WHEN charging=0 AND screen=1 THEN " + cur + "*dt ELSE 0 END),"
                            + " AVG(CASE WHEN charging=0 AND screen=1 THEN " + cur + "*volt_v ELSE NULL END)"
                            + " FROM records WHERE session=?",
                    new String[]{String.valueOf(session)});
            try {
                if (cu.moveToFirst()) {
                    out.samples = cu.getInt(0);
                    out.sec = cu.getLong(1) / 1000L;
                    out.screenSec = cu.getLong(2) / 1000L;
                    out.mah = cu.getDouble(3);
                    // mW·ms → Wh：除以 1000(mW/W) 再除以 3,600,000(ms/h)
                    out.wh = cu.getDouble(4) / 3.6e9;
                    long disMs = cu.getLong(5);
                    out.dischargeSec = disMs / 1000L;
                    long scrMs = cu.getLong(7);
                    if (scrMs > 0) {
                        // 与 Scene 一致：平均功耗 = 亮屏放电样本的 mean(current×voltage)（毫瓦→瓦）
                        out.avgWatts = cu.getDouble(20) / 1000.0;
                        out.screenAvgWatts = out.avgWatts;
                        out.avgCurMa = cu.getDouble(19) / scrMs;
                    }
                    // 亮屏 / 息屏放电电量（Wh）：总放电电量中按 screen 状态拆分
                    out.screenWh = cu.getDouble(6) / 3.6e9;
                    out.offWh = Math.max(0.0, (cu.getDouble(4) - cu.getDouble(6)) / 3.6e9);
                    out.chargeSec = cu.getLong(8) / 1000L;
                    long tempDt = cu.getLong(11);
                    if (tempDt > 0) out.avgTempTenths = (int) Math.round(cu.getDouble(10) / tempDt);
                    if (!cu.isNull(12)) out.maxTempTenths = cu.getInt(12);
                    long voltDt = cu.getLong(14);
                    if (voltDt > 0) out.avgVoltV = cu.getDouble(13) / voltDt;
                    out.startTs = cu.getLong(15);
                    out.endTs = cu.getLong(16);
                    long idleMs = cu.getLong(18);
                    out.idleSec = idleMs / 1000L;
                    if (idleMs > 0) out.idleCurMa = cu.getDouble(17) / idleMs;
                }
            } finally {
                cu.close();
            }
            if (out.samples > 0) {
                Cursor c1 = db.rawQuery(
                        "SELECT level FROM records WHERE session=? ORDER BY ts ASC LIMIT 1",
                        new String[]{String.valueOf(session)});
                try {
                    if (c1.moveToFirst()) out.startLevel = c1.getInt(0);
                } finally {
                    c1.close();
                }
                Cursor c2 = db.rawQuery(
                        "SELECT level, charging, status FROM records WHERE session=? ORDER BY ts DESC LIMIT 1",
                        new String[]{String.valueOf(session)});
                try {
                    if (c2.moveToFirst()) {
                        out.endLevel = c2.getInt(0);
                        out.endCharging = c2.getInt(1);
                        out.endStatus = c2.getInt(2);
                    }
                } finally {
                    c2.close();
                }
            }
            // 放电记录（BatteryRecorder 口径）：按相邻采样点电量下降归属到亮屏/息屏阶段
            if (out.samples > 0) {
                Cursor dr = db.rawQuery(
                        "SELECT level, screen, charging FROM records WHERE session=? ORDER BY ts ASC",
                        new String[]{String.valueOf(session)});
                try {
                    int prevLv = -1;
                    int prevChg = -1;
                    int scrDrop = 0, offDrop = 0;
                    while (dr.moveToNext()) {
                        int lv = dr.getInt(0);
                        int scr = dr.getInt(1);
                        int chg = dr.getInt(2);
                        if (prevLv >= 0 && lv >= 0 && lv < prevLv
                                && prevChg == 0 && chg == 0) {
                            int drop = prevLv - lv;
                            if (drop > 100) drop = 100;
                            if (scr == 1) scrDrop += drop;
                            else offDrop += drop;
                        }
                        prevLv = lv;
                        prevChg = chg;
                    }
                    if (scrDrop > 100) scrDrop = 100;
                    if (offDrop > 100) offDrop = 100;
                    out.screenDropPct = scrDrop;
                    out.offDropPct = offDrop;
                } finally {
                    dr.close();
                }
            }
            // 待机耗电（Scene 口径）：相邻样本间隔 >10s 视为休眠间隙，累计间隙时长与期间电量下降
            if (out.samples > 0) {
                Cursor sb = db.rawQuery(
                        "SELECT ts, level FROM records WHERE session=? ORDER BY ts ASC",
                        new String[]{String.valueOf(session)});
                try {
                    long prevTs = -1;
                    int prevLv = -1;
                    while (sb.moveToNext()) {
                        long ts = sb.getLong(0);
                        int lv = sb.getInt(1);
                        if (prevTs > 0) {
                            long gap = ts - prevTs;
                            if (gap > 10000L) {
                                out.standbyGapMs += gap;
                                if (prevLv >= 0 && lv >= 0 && lv < prevLv) {
                                    out.standbyDropPct += prevLv - lv;
                                }
                            }
                        }
                        prevTs = ts;
                        prevLv = lv;
                    }
                } finally {
                    sb.close();
                }
            }
        } catch (Exception ignored) {
        } finally {
            try {
                helper.close();
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    /** 同一会话内按应用聚合的耗电排行（仅放电状态） */
    public static List<AppRow> apps(Context c, long session) {
        List<AppRow> list = new ArrayList<>();
        Db helper = new Db(c);
        try {
            SQLiteDatabase db = helper.getReadableDatabase();
            String cur = curExpr(c);
            Cursor cu = db.rawQuery(
                    "SELECT pkg, label, SUM(dt) AS dur_ms,"
                            + " SUM(CASE WHEN screen=1 THEN dt ELSE 0 END),"
                            + " SUM(" + cur + "*dt/3600000.0),"
                            + " AVG(" + cur + "*volt_v),"
                            + " COUNT(*),"
                            + " MAX(game),"
                            + " SUM(CASE WHEN temp>0 AND temp<1500 THEN temp*dt ELSE 0 END),"
                            + " SUM(CASE WHEN temp>0 AND temp<1500 THEN dt ELSE 0 END),"
                            + " MAX(CASE WHEN temp>0 AND temp<1500 THEN temp ELSE NULL END)"
                            + " FROM records WHERE session=? AND charging=0 AND screen=1"
                            + " AND pkg IS NOT NULL AND pkg<>'' AND pkg<>'unknown'"
                            + " GROUP BY pkg ORDER BY dur_ms DESC",
                    new String[]{String.valueOf(session)});
            try {
                while (cu.moveToNext()) {
                    AppRow a = new AppRow();
                    a.pkg = cu.getString(0);
                    a.label = cu.getString(1);
                    if (a.label == null || a.label.isEmpty()) a.label = a.pkg;
                    long totalMs = cu.getLong(2);
                    a.sec = totalMs / 1000L;
                    a.screenSec = cu.getLong(3) / 1000L;
                    a.mah = cu.getDouble(4);
                    // 与 Scene 一致：应用平均功耗 = mean(current×voltage)（毫瓦→瓦）
                    a.watts = cu.getDouble(5) / 1000.0;
                    a.samples = cu.getInt(6);
                    a.game = cu.getInt(7) > 0;
                    long tempDt = cu.getLong(9);
                    if (tempDt > 0) a.avgTempC = (cu.getDouble(8) / tempDt) / 10.0;
                    if (!cu.isNull(10)) a.maxTempC = cu.getInt(10) / 10.0;
                    list.add(a);
                }
            } finally {
                cu.close();
            }
        } catch (Exception ignored) {
        } finally {
            try {
                helper.close();
            } catch (Exception ignored) {
            }
        }
        // 不再把不足 1 分钟的应用并入「其他」，也不再截断 30 项；按时长降序
        // （用户反馈短应用被合并/隐藏后看不到自己的使用时长，也无法判断识别是否准确）
        Collections.sort(list, new Comparator<AppRow>() {
            @Override
            public int compare(AppRow a, AppRow b) {
                int byDur = Long.compare(b.sec, a.sec);
                return byDur != 0 ? byDur : Double.compare(b.watts, a.watts);
            }
        });
        // 占比
        double total = 0;
        for (AppRow a : list) total += a.mah;
        if (total > 0) {
            for (AppRow a : list) a.pct = a.mah / total;
        }
        return list;
    }

    /** 历史记录列表：按会话倒序（最多 60 条） */
    public static List<SessionInfo> sessions(Context c) {
        List<SessionInfo> list = new ArrayList<>();
        Db helper = new Db(c);
        try {
            SQLiteDatabase db = helper.getReadableDatabase();
            String cur = curExpr(c);
            Cursor cu = db.rawQuery(
                    "SELECT session, MIN(ts), MAX(ts), COUNT(*), SUM(dt),"
                            + " SUM(CASE WHEN charging=0 AND screen=1 THEN " + cur + "*volt_v*dt ELSE 0 END),"
                            + " SUM(CASE WHEN charging=0 AND screen=1 THEN dt ELSE 0 END),"
                            + " SUM(CASE WHEN charging=0 THEN " + cur + "*dt/3600000.0 ELSE 0 END),"
                            + " AVG(CASE WHEN charging=0 AND screen=1 THEN " + cur + "*volt_v ELSE NULL END)"
                            + " FROM records GROUP BY session"
                            // 历史记录只展示放电（使用）会话；纯充电会话（含充电停止后的那段）不进历史
                            + " HAVING SUM(CASE WHEN charging=0 THEN 1 ELSE 0 END) > 0"
                            + " ORDER BY session DESC LIMIT 60",
                    null);
            try {
                while (cu.moveToNext()) {
                    SessionInfo s = new SessionInfo();
                    s.session = cu.getLong(0);
                    s.startTs = cu.getLong(1);
                    s.endTs = cu.getLong(2);
                    s.samples = cu.getInt(3);
                    long dtMs = cu.getLong(4);
                    s.sec = dtMs / 1000L;
                    s.wh = cu.getDouble(5) / 3.6e9;
                    s.avgWatts = cu.getDouble(8) / 1000.0;
                    s.mah = cu.getDouble(7);
                    list.add(s);
                }
            } finally {
                cu.close();
            }
            // 首尾电量
            for (SessionInfo s : list) {
                Cursor c1 = db.rawQuery(
                        "SELECT level FROM records WHERE session=? ORDER BY ts ASC LIMIT 1",
                        new String[]{String.valueOf(s.session)});
                try {
                    if (c1.moveToFirst()) s.startLevel = c1.getInt(0);
                } finally {
                    c1.close();
                }
                Cursor c2 = db.rawQuery(
                        "SELECT level FROM records WHERE session=? ORDER BY ts DESC LIMIT 1",
                        new String[]{String.valueOf(s.session)});
                try {
                    if (c2.moveToFirst()) s.endLevel = c2.getInt(0);
                } finally {
                    c2.close();
                }
            }
        } catch (Exception ignored) {
        } finally {
            try {
                helper.close();
            } catch (Exception ignored) {
            }
        }
        return list;
    }

    /**
     * 同一会话的原始采样点，用于绘制「使用过程」电量曲线与应用时间轴。
     * 超长会话（例如一直没充电跨天累计）按等间隔抽取，最多保留约 3000 个点并始终保留首尾，
     * 避免旧实现 LIMIT 12000 只取最早 16 小时、后半段曲线被截断。
     */
    public static List<Point> timeline(Context c, long session) {
        final int maxPoints = 3000;
        List<Point> list = new ArrayList<>();
        Db helper = new Db(c);
        try {
            SQLiteDatabase db = helper.getReadableDatabase();
            int total = 0;
            Cursor cnt = db.rawQuery("SELECT COUNT(*) FROM records WHERE session=?",
                    new String[]{String.valueOf(session)});
            try {
                if (cnt.moveToFirst()) total = cnt.getInt(0);
            } finally {
                cnt.close();
            }
            if (total <= 0) return list;
            int step = total > maxPoints ? (int) Math.ceil(total / (double) maxPoints) : 1;
            Cursor cu = db.rawQuery(
                    "SELECT ts, level, pkg, game, charging, screen FROM records"
                            + " WHERE session=? ORDER BY ts ASC",
                    new String[]{String.valueOf(session)});
            try {
                int idx = 0;
                while (cu.moveToNext()) {
                    boolean keep = (idx % step) == 0 || idx == total - 1;
                    if (keep) {
                        Point p = new Point();
                        p.ts = cu.getLong(0);
                        p.level = cu.getInt(1);
                        p.pkg = cu.getString(2);
                        p.game = cu.getInt(3) > 0;
                        p.charging = cu.getInt(4) == 1;
                        p.screen = cu.getInt(5) == 1;
                        list.add(p);
                    }
                    idx++;
                }
            } finally {
                cu.close();
            }
        } catch (Exception ignored) {
        } finally {
            try {
                helper.close();
            } catch (Exception ignored) {
            }
        }
        return list;
    }

    /** 删除一条历史记录 */
    public static void deleteSession(Context c, long session) {
        Db helper = new Db(c);
        try {
            SQLiteDatabase db = helper.getWritableDatabase();
            db.delete("records", "session=?", new String[]{String.valueOf(session)});
        } catch (Exception ignored) {
        } finally {
            try {
                helper.close();
            } catch (Exception ignored) {
            }
        }
    }
}
