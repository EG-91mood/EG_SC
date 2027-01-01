package com.egsc.scheduler;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.KeyguardManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;

import java.util.Locale;

/**
 * 常驻前台服务：监听前台应用，按「应用规则 / 游戏配置 / 日用全局默认」调用模块脚本切换调度。
 *
 * 配置类型（profile）：
 *   - daily：日用配置（默认，跟随日用全局默认或应用规则）
 *   - game ：识别到的游戏统一走游戏配置
 *
 * 稳定性设计：
 *   - 不依赖 SCENE：本 App 就是唯一接管者
 *   - ColorOS 游戏极速周期重写：游戏配置极速进行中每 6 秒静默重写一次 fast 节点，
 *     抵消 gameopt / oiface / Horae 把节点改回去的情况
 */
public class AutoSwitchService extends Service {

    public static final String ACTION_STATE = "com.egsc.scheduler.STATE";
    public static final String ACTION_REEVAL = "com.egsc.scheduler.REEVAL";
    private static final String CHANNEL = "egsc_auto";
    private static final int NOTIF_ID = 1001;

    /** 游戏极速模式下周期重写的间隔（毫秒） */
    private static final long FAST_GUARD_MS = 6000;

    public static volatile boolean RUNNING = false;

    private volatile boolean alive = false;
    private Thread worker;
    private String lastPkg = null;
    private String lastVariant = null;
    private volatile String lastBase = "coloros";
    private String lastAppliedMode = null;
    private volatile String lastAppliedProfile = null;
    private long lastFastApply = 0;
    private long lastApplyTry = 0;
    /** 禁止 GPU Boost 保持：约 20 秒静默把 boost 开关写回 0（系统/ColorOS 可能自行改回） */
    private long lastGpuWatch = 0;
    private static final long GPU_GUARD_MS = 8000L;
    private volatile boolean forceApply = false;
    /** 模块刷入时选择 Scene 接管：停用本 App 的自动切档，档位由 /data/powercfg.sh 接收 Scene 切换 */
    private volatile boolean sceneTakeover = false;
    private long lastTakeoverCheckAt = 0L;
    private boolean bootSettleScheduled = false;
    /** 刷新率管理用：向前台状态文件发布当前应用（pid 无此类，仅包名 + 是否游戏） */
    private String lastFgPkg = null;
    private boolean lastFgGame = false;
    private long lastFgWriteAt = 0;
    /** 前台状态同步到模块目录（/data/adb/EG_SC/foreground.state） */
    private final Object fgRootLock = new Object();
    private String fgRootLine = null;
    private boolean fgRootSyncing = false;
    private long fgRootLastAt = 0;
    /** 耗电统计专用：真实前台（包含本 App），写入 files/power_fg.state 并同步模块目录 */
    private String lastPowerFgPkg = null;
    private boolean lastPowerFgGame = false;
    private long lastPowerFgAt = 0;
    private final Object pfgRootLock = new Object();
    private String pfgRootLine = null;
    private boolean pfgRootSyncing = false;
    private long pfgRootLastAt = 0;
    private volatile boolean lastApplyOk = true;
    private int applyFailCount = 0;
    private String lastFailNote = "";
    private final Handler main = new Handler(Looper.getMainLooper());
    /** 通知读数独立于 worker 循环更新：即使检测/Root 阻塞，通知读数也不会卡死 */
    private final Runnable notifTicker = new Runnable() {
        @Override
        public void run() {
            try {
                updateLiveNotification();
            } catch (Throwable ignored) {
            }
            main.removeCallbacks(this);
            if (alive) main.postDelayed(this, 1000L);
        }
    };

    /** 循环等待/唤醒用的锁：规则变更或 REEVAL 到达时立刻唤醒，无需等满一轮 500ms 轮询 */
    private final Object wakeLock = new Object();

    /** 模块信息短缓存：避免每次切换都额外起一次 root 查询 */
    private Module.Info cachedInfo;
    private long cachedInfoAt = 0;

    /** 是否已经在本进程成功调用过 startForeground（之后只更新通知，不再重复挂载） */
    private volatile boolean foregroundStarted = false;
    private final Object notifLock = new Object();
    private volatile String fgNotifyPkg = null;
    private String labelPkg = null;
    private String labelCache = null;
    private String lastNotifTitle = null;
    private String lastNotifText = null;
    /** 仅功耗/温度/电量等数值变化时的最小刷新间隔：避免每秒 notify 引起通知闪烁 */
    private long lastNotifBodyAt = 0L;

    /** 耗电统计：采样由模块守护 EG_D 独立完成（不依赖 App 前台），服务在跑时周期把守护样本增量导入统计库 */
    private static final long POWER_SYNC_MS = 10000L;
    private long lastPowerSyncAt = 0L;
    private long lastUnitSyncAt = 0L;

    public static void start(Context c) {
        try {
            Intent i = new Intent(c, AutoSwitchService.class);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Exception ignored) {
        }
    }

    /** 规则或日用全局默认改变后，让服务立刻重新评估一次前台应用 */
    public static void reevaluate(Context c) {
        if (!RUNNING) return;
        try {
            Intent i = new Intent(c, AutoSwitchService.class).setAction(ACTION_REEVAL);
            c.startService(i);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        ensureChannel();
        // 相机默认极速规则：服务先于 App 界面启动时也先写入，保证前台接管直接走极速
        try {
            Store.ensureDefaultRules(this);
        } catch (Throwable ignored) {
        }
        publishGameList();
        // 开机后由 App 的 root 会话（su）接管刷新率守护与触摸监听：service.sh 早期环境启动的
        // getevent 可能读不到输入导致活动档锁 60，这里改在 su 环境重拉并下发一次
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    RefreshRateManager.appBoot();
                } catch (Exception ignored) {
                }
            }
        }, "egsc-refresh-appboot").start();
    }

    private void ensureChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(CHANNEL) == null) {
                NotificationChannel ch = new NotificationChannel(CHANNEL, "自动接管",
                        NotificationManager.IMPORTANCE_LOW);
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
            }
        }
    }

    private String currentMode() {
        String a = Store.getApplied(this);
        if (Store.isValidMode(a)) return a;
        return Store.getGlobal(this);
    }

    private String notifTitleLocked() {
        String pkg = fgNotifyPkg;
        if (pkg == null || pkg.isEmpty()) return "EG_SC";
        if (!pkg.equals(labelPkg)) {
            labelPkg = pkg;
            labelCache = Apps.labelOf(this, pkg);
        }
        String lbl = labelCache;
        if (lbl == null || lbl.isEmpty() || lbl.equals(pkg)) return pkg;
        return lbl;
    }

    /** 追加「功耗 电量 温度」到通知副标题，格式与画圈卡片一致：3.04W 80% 26.4°C */
    private void appendLiveStatsLocked(StringBuilder sb) {
        BatteryReader.Snapshot s = BatteryReader.read(this);
        // 按 Scene 风格显示带符号功耗：耗电（放电）显示负数如 -3.19W，充电显示正数
        double w = s.signedWatts;
        if (Math.abs(w) > 0.005 && !Double.isNaN(w) && !Double.isInfinite(w)) {
            sb.append(' ').append(String.format(Locale.US, "%.2fW", w));
        }
        if (s.level >= 0) sb.append(' ').append(s.level).append('%');
        if (s.tempTenths != Integer.MIN_VALUE) {
            sb.append(' ').append(String.format(Locale.US, "%.1f°C", s.tempTenths / 10.0));
        }
    }

    private String liveTextLocked(String mode, String profile) {
        String mn;
        try {
            mn = Store.modeName(profile, lastBase, mode);
        } catch (Exception e) {
            mn = Store.modeName(mode);
        }
        if (mn == null || mn.isEmpty() || "—".equals(mn)) mn = "全局默认";
        if (sceneTakeover) mn = "Scene 接管";
        StringBuilder sb = new StringBuilder(mn);
        appendLiveStatsLocked(sb);
        return sb.toString();
    }

    private Notification buildNotificationLocked(String mode, String profile) {
        String title = notifTitleLocked();
        String text = liveTextLocked(mode, profile);
        lastNotifTitle = title;
        lastNotifText = text;
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(pi)
                .setOngoing(true)
                .setAutoCancel(false)
                .setOnlyAlertOnce(true)
                .setShowWhen(true)
                .setCategory(Notification.CATEGORY_SERVICE);
        if (Build.VERSION.SDK_INT >= 31) {
            // 立即展示前台服务通知，避免系统延迟/收起后再补回造成“掉了又恢复”
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        Notification n = b.build();
        // FLAG_NO_CLEAR：不允许被系统“清除全部通知”清掉；被单独划掉时由保活检查重建
        n.flags |= Notification.FLAG_NO_CLEAR | Notification.FLAG_ONGOING_EVENT;
        return n;
    }

    private void ensureForeground(String mode, String profile) {
        Notification n;
        synchronized (notifLock) {
            n = buildNotificationLocked(mode, profile);
        }
        if (!foregroundStarted) {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(NOTIF_ID, n);
            }
            foregroundStarted = true;
        } else {
            // 已被系统杀掉后重建或重复 onStartCommand：只更新同 ID 通知，不再重复 startForeground
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_ID, n);
        }
    }

    /** 周期刷新常驻通知：内容没变不发 notify；仅数值变化时最多每 2 秒刷新一次，标题变化立即刷新 */
    private void updateLiveNotification() {
        try {
            String mode = lastAppliedMode != null ? lastAppliedMode : currentMode();
            String profile = lastAppliedProfile != null ? lastAppliedProfile : Store.getAppliedProfile(this);
            Notification n;
            synchronized (notifLock) {
                String title = notifTitleLocked();
                String text = liveTextLocked(mode, profile);
                boolean titleChanged = !title.equals(lastNotifTitle);
                boolean textChanged = !text.equals(lastNotifText);
                if (!titleChanged && !textChanged) return;
                long now = SystemClock.elapsedRealtime();
                if (!titleChanged && lastNotifBodyAt > 0 && now - lastNotifBodyAt < 2000L) return;
                lastNotifBodyAt = now;
                n = buildNotificationLocked(mode, profile);
            }
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_ID, n);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        ensureForeground(currentMode(), Store.getAppliedProfile(this));
        if (intent != null && ACTION_REEVAL.equals(intent.getAction())) {
            // 不清 lastPkg：用户停留在本 App 内改全局默认/规则时，循环用最近真实前台应用立即重评
            cachedInfo = null;
            publishGameList();
        }
        // 每次被显式启动都强制重新评估一次，避免「应用没切换就永远不再套用」的僵局
        forceApply = true;
        // 规则/默认模式刚改完时立即唤醒循环，不用等下一次 500ms 轮询
        wake();
        scheduleBootSettleReapply();
        if (!alive) {
            alive = true;
            RUNNING = true;
            main.removeCallbacks(notifTicker);
            main.post(notifTicker);
            // 给模块守护留标记：自动接管开启中，进程不在时由守护拉起
            writeAutoFlag();
            worker = new Thread(new Runnable() {
                @Override
                public void run() {
                    loop();
                }
            }, "egsc-auto");
            worker.start();
        }
        return START_STICKY;
    }

    /**
     * 把游戏包名清单写入 /data/adb/EG_SC/games.list，供模块刷新率/耗电脚本在
     * foreground.state 短暂过期时仍能识别游戏（避免游戏中误回落闲置档 / 耗电分组误判）。
     * 仅在服务创建与规则变化（REEVAL）时写，低频。
     */
    private void publishGameList() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    java.util.Set<String> games = Apps.moduleGamePackages(AutoSwitchService.this);
                    StringBuilder sb = new StringBuilder();
                    for (String g : games) {
                        if (g != null && !g.isEmpty()) sb.append(g).append('\n');
                    }
                    String cmd = "mkdir -p /data/adb/EG_SC; printf '%s' '" + sb.toString()
                            + "' > /data/adb/EG_SC/games.list.tmp 2>/dev/null;"
                            + " mv -f /data/adb/EG_SC/games.list.tmp /data/adb/EG_SC/games.list 2>/dev/null;"
                            + " chmod 644 /data/adb/EG_SC/games.list 2>/dev/null";
                    RootShell.exec(cmd, 8);
                } catch (Throwable ignored) {
                }
            }
        }, "egsc-gamelist").start();
    }

    /** 标记自动接管运行中（模块守护据此在服务被杀后拉起）；服务异常退出不会清除 */
    private void writeAutoFlag() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    RootShell.exec("mkdir -p /data/adb/EG_SC; touch /data/adb/EG_SC/auto.on; "
                            + "chmod 644 /data/adb/EG_SC/auto.on", 6);
                } catch (Exception ignored) {
                }
            }
        }, "egsc-autoflag").start();
    }

    /**
     * 向 App 私有文件目录写前台状态，供模块刷新率守护（root 读取）识别游戏默认与指定应用刷新率：
     * 格式 "<wallClockMs> <pkg> <game 0/1>"（墙钟毫秒，模块端按同源墙钟判断新鲜度）；停留在本 App 时沿用上一个真实前台应用；
     * 每 2 秒刷新时间戳（守护超过 15 秒未刷新则忽略覆盖逻辑）。
     */
    private void publishForeground(String pkg) {
        if (pkg == null || pkg.isEmpty()) return;
        // 耗电统计要的是「真实前台」（包含本 App）；调度/刷新率用的 foreground.state 在本 App
        // 前台时仍沿用上一个真实应用，避免切回调度。两份状态分别发布、互不影响。
        try {
            publishPowerForeground(pkg);
        } catch (Exception ignored) {
        }
        String eff = pkg;
        if (eff.equals(getPackageName())) {
            eff = lastFgPkg;
            if (eff == null || eff.isEmpty()) return;
        }
        boolean game = eff.equals(lastFgPkg) ? lastFgGame : Apps.isGame(this, eff);
        // 使用墙钟毫秒（与模块守护的 wall_ms 同源），避免 elapsedRealtime 与 /proc/uptime
        // 在深睡后出现偏差导致前台状态被判过期、指定应用/游戏默认失效
        long now = System.currentTimeMillis();
        boolean changed = !eff.equals(lastFgPkg) || game != lastFgGame || lastFgWriteAt == 0;
        // 心跳从 2s 放宽到 5s（模块侧前台状态 TTL 为 15s），减少无变化的重复写盘
        if (!changed && now - lastFgWriteAt < 5000L) return;
        final String line = now + " " + eff + " " + (game ? "1" : "0");
        try {
            java.io.File dir = getFilesDir();
            java.io.File tmp = new java.io.File(dir, "foreground.state.tmp");
            java.io.File dst = new java.io.File(dir, "foreground.state");
            java.io.FileOutputStream os = new java.io.FileOutputStream(tmp);
            try {
                os.write((line + "\n").getBytes("UTF-8"));
            } finally {
                os.close();
            }
            if (!tmp.renameTo(dst)) {
                // 极少数文件系统 rename 失败时直接覆盖
                java.io.FileOutputStream os2 = new java.io.FileOutputStream(dst);
                try {
                    os2.write((line + "\n").getBytes("UTF-8"));
                } finally {
                    os2.close();
                }
            }
            lastFgPkg = eff;
            lastFgGame = game;
            lastFgWriteAt = now;
        } catch (Exception ignored) {
        }
        // 同步一份到模块目录，避免 App 私有目录受 SELinux 限制时刷新率守护读不到指定应用/游戏状态
        syncForegroundToModule(line, changed);
    }

    /**
     * 耗电统计专用真实前台：保留本 App 自身（用户在耗电页/设置页停留的时长归本 App），
     * 供模块守护 EG_D 读取以准确记录每个应用的使用时长。
     * App 私有文件 + 模块目录副本各写一份；变化立即写，平时 5 秒心跳。
     */
    private void publishPowerForeground(String realPkg) {
        if (realPkg == null || realPkg.isEmpty()) return;
        boolean self = realPkg.equals(getPackageName());
        // 锁屏界面不计入任何应用（屏幕点亮但未解锁的时长会误算给熄屏前最后一个应用）
        boolean locked = false;
        try {
            KeyguardManager km = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
            locked = km != null && km.isKeyguardLocked();
        } catch (Exception ignored) {
        }
        String pkgOut = locked ? "unknown" : realPkg;
        boolean game;
        if (pkgOut.equals(lastPowerFgPkg)) {
            game = lastPowerFgGame;
        } else {
            game = !locked && !self && Apps.isGame(this, realPkg);
        }
        long now = System.currentTimeMillis();
        boolean changed = !pkgOut.equals(lastPowerFgPkg) || game != lastPowerFgGame
                || lastPowerFgAt == 0;
        if (!changed && now - lastPowerFgAt < 5000L) return;
        final String line = now + " " + pkgOut + " " + (game ? "1" : "0");
        try {
            java.io.File dir = getFilesDir();
            java.io.File tmp = new java.io.File(dir, "power_fg.state.tmp");
            java.io.File dst = new java.io.File(dir, "power_fg.state");
            java.io.FileOutputStream os = new java.io.FileOutputStream(tmp);
            try {
                os.write((line + "\n").getBytes("UTF-8"));
            } finally {
                os.close();
            }
            if (!tmp.renameTo(dst)) {
                java.io.FileOutputStream os2 = new java.io.FileOutputStream(dst);
                try {
                    os2.write((line + "\n").getBytes("UTF-8"));
                } finally {
                    os2.close();
                }
            }
            lastPowerFgPkg = realPkg;
            lastPowerFgGame = game;
            lastPowerFgAt = now;
        } catch (Exception ignored) {
        }
        syncPowerForegroundToModule(line, changed);
    }

    /** 把耗电统计前台状态同步到 /data/adb/EG_SC/power_fg.state（变化立即写，平时 5 秒心跳） */
    private void syncPowerForegroundToModule(String line, boolean changed) {
        synchronized (pfgRootLock) {
            pfgRootLine = line;
            long now = System.currentTimeMillis();
            if (pfgRootSyncing) return;
            if (!changed && now - pfgRootLastAt < 5000L) return;
            pfgRootSyncing = true;
            pfgRootLastAt = now;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    while (true) {
                        String l;
                        synchronized (pfgRootLock) {
                            l = pfgRootLine;
                        }
                        if (l == null) break;
                        RootShell.exec("mkdir -p /data/adb/EG_SC; echo '" + l
                                + "' > /data/adb/EG_SC/power_fg.state.tmp 2>/dev/null;"
                                + " mv /data/adb/EG_SC/power_fg.state.tmp /data/adb/EG_SC/power_fg.state 2>/dev/null;"
                                + " chmod 644 /data/adb/EG_SC/power_fg.state 2>/dev/null", 6);
                        synchronized (pfgRootLock) {
                            if (l.equals(pfgRootLine)) break;
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    synchronized (pfgRootLock) {
                        pfgRootSyncing = false;
                    }
                }
            }
        }, "egsc-pfgsync").start();
    }

    /** 把前台状态同步到 /data/adb/EG_SC/foreground.state：状态变化立即写，平时 5 秒心跳 */
    private void syncForegroundToModule(String line, boolean changed) {
        synchronized (fgRootLock) {
            fgRootLine = line;
            long now = System.currentTimeMillis();
            if (fgRootSyncing) return;
            if (!changed && now - fgRootLastAt < 5000L) return;
            fgRootSyncing = true;
            fgRootLastAt = now;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    while (true) {
                        String l;
                        synchronized (fgRootLock) {
                            l = fgRootLine;
                        }
                        if (l == null) break;
                        RootShell.exec("mkdir -p /data/adb/EG_SC; echo '" + l
                                + "' > /data/adb/EG_SC/foreground.state.tmp 2>/dev/null;"
                                + " mv /data/adb/EG_SC/foreground.state.tmp /data/adb/EG_SC/foreground.state 2>/dev/null;"
                                + " chmod 644 /data/adb/EG_SC/foreground.state 2>/dev/null", 6);
                        synchronized (fgRootLock) {
                            if (l.equals(fgRootLine)) break;
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    synchronized (fgRootLock) {
                        fgRootSyncing = false;
                    }
                }
            }
        }, "egsc-fgsync").start();
    }

    private void loop() {
        while (alive) {
            try {
                String pkg = Foreground.currentPackage(this);
                try {
                    publishForeground(pkg);
                } catch (Exception ignored) {
                }
                if (pkg != null && !pkg.equals(getPackageName()) && !pkg.equals(fgNotifyPkg)) {
                    fgNotifyPkg = pkg;
                }
                long nowTakeover = SystemClock.elapsedRealtime();
                if (lastTakeoverCheckAt == 0L || nowTakeover - lastTakeoverCheckAt >= 60000L) {
                    lastTakeoverCheckAt = nowTakeover;
                    Module.Info loopInfo = getInfo();
                    sceneTakeover = Module.TAKEOVER_SCENE.equals(loopInfo.takeover);
                }
                boolean scene = sceneTakeover;
                if (scene) {
                    // Scene 接管：本 App 不再按前台应用/规则/游戏配置自动切档，档位由 Scene 调 /data/powercfg.sh
                    if (pkg != null && !pkg.equals(getPackageName())) lastPkg = pkg;
                    forceApply = false;
                } else if (pkg != null && !pkg.equals(getPackageName())) {
                    boolean changed = !pkg.equals(lastPkg);
                    if (changed || forceApply) {
                        boolean hard = forceApply;
                        lastPkg = pkg;
                        applyFor(pkg, hard);
                    } else if (!lastApplyOk
                            && System.currentTimeMillis() - lastApplyTry >= retryDelay()) {
                        // 上一轮应用失败（如 Root 暂时不可用 / 模块未就绪）：退避重试，成功后停止
                        applyFor(pkg, true);
                    } else if (lastApplyOk && "game".equals(lastAppliedProfile)
                            && "fast".equals(lastAppliedMode)
                            && System.currentTimeMillis() - lastFastApply >= FAST_GUARD_MS) {
                        // 游戏配置极速：周期静默重写，抵消系统把节点改回
                        reapplyFast();
                    }
                } else if (pkg != null && pkg.equals(getPackageName()) && forceApply && lastPkg != null) {
                    // 用户停留在本 App 内修改全局默认 / 应用规则 / 版本时，前台是本 App 会被跳过；
                    // 用最近的真实前台应用立即重新评估并应用，避免当前生效模式停留在旧档位
                    applyFor(lastPkg, true);
                }
                // 常驻通知读数由独立的 notifTicker（主线程每 1 秒）更新，不阻塞在 worker 的前台检测/root 调用里
                // 无障碍保护的检测/自愈由模块端守护 egsc_guard.sh 负责，App 不再参与
                long nowWatch = SystemClock.elapsedRealtime();
                // GPU Boost 跟随调度配置：日用 gpu_boost=0 时周期压回（抵消系统把 min_pwrlevel 抬高），
                // 游戏配置 gpu_boost=1 时脚本 keep 自动跳过
                if (lastApplyOk && nowWatch - lastGpuWatch >= GPU_GUARD_MS) {
                    lastGpuWatch = nowWatch;
                    GpuBoost.reapply();
                }
                // 耗电统计：模块守护 EG_D 每 3 秒独立采样并写文件，这里约每 10 秒把新增样本导入统计库
                long nowP = SystemClock.elapsedRealtime();
                if (nowP - lastPowerSyncAt >= POWER_SYNC_MS) {
                    lastPowerSyncAt = nowP;
                    try {
                        PowerStats.syncFromDaemon(this, false);
                    } catch (Exception ignored) {
                    }
                }
                // 每分钟把模块采样守护判定的电流单位（ua/ma）同步到本地缓存，App 实时功耗与耗电统计共用同一口径
                if (nowP - lastUnitSyncAt >= 60000L) {
                    lastUnitSyncAt = nowP;
                    syncPowerUnit();
                }
                pause(500L);
            } catch (InterruptedException e) {
                break;
            } catch (Throwable e) {
                try {
                    pause(800L);
                } catch (InterruptedException ie) {
                    break;
                }
            }
        }
    }

    /** 读取 /data/adb/EG_SC/power.unit（需 root）并缓存到 Store，供 BatteryReader 使用 */
    private void syncPowerUnit() {
        try {
            RootShell.Result r = RootShell.exec("cat /data/adb/EG_SC/power.unit 2>/dev/null", 3);
            if (r == null || r.output == null) return;
            String u = r.output.trim();
            if ("ua".equals(u) || "ma".equals(u)) Store.setPowerCurrentUnit(this, u);
        } catch (Exception ignored) {
        }
    }

    /** 可被规则变更/REEVAL 立即唤醒的等待（替代固定 sleep，切换不必等满一轮轮询） */
    private void pause(long ms) throws InterruptedException {
        synchronized (wakeLock) {
            wakeLock.wait(ms);
        }
    }

    private void wake() {
        synchronized (wakeLock) {
            wakeLock.notifyAll();
        }
    }

    /** 读取模块信息（3 秒内复用缓存；规则/版本切换会通过 REEVAL 清缓存） */
    private Module.Info getInfo() {
        long now = SystemClock.elapsedRealtime();
        if (cachedInfo == null || now - cachedInfoAt > 3000L) {
            cachedInfo = Module.loadInfo();
            cachedInfoAt = now;
        }
        return cachedInfo;
    }

    /** 失败重试间隔：5s → 15s → 60s 封顶，避免模块异常时空转耗电 */
    private long retryDelay() {
        if (applyFailCount >= 4) return 60000L;
        if (applyFailCount >= 2) return 15000L;
        return 5000L;
    }

    private void reapplyFast() {
        lastFastApply = System.currentTimeMillis();
        try {
            RootShell.Result r = Module.applyMode("fast", "game", true);
            if (!r.ok()) {
                String note = "reapply-game rc=" + r.code;
                if (!note.equals(lastFailNote)) {
                    lastFailNote = note;
                }
            } else {
                lastFailNote = "";
            }
        } catch (Exception ignored) {
        }
    }

    private void applyFor(String pkg, boolean force) {
        if (sceneTakeover) {
            forceApply = false;
            return;
        }
        if (force) forceApply = false;

        // 零 root 快速通道：未强制重评、上次应用成功时，先用已知的 base 直接算目标模式。
        // 在多个「跟随全局默认」的日用应用之间切换时模式与配置类型都不变，直接返回，
        // 连读取模块状态的 root 查询都不发起。
        if (!force && lastApplyOk && lastAppliedMode != null && lastAppliedProfile != null) {
            Store.ensureDefaults(this, lastBase);
            String fastMode = Store.resolveMode(this, pkg, lastBase);
            String fastProfile = Store.resolveProfile(this, pkg);
            if (fastMode.equals(lastAppliedMode) && fastProfile.equals(lastAppliedProfile)) {
                Store.setAppliedApp(this, pkg);
                broadcastState();
                return;
            }
        }

        Module.Info info = getInfo();
        if (!info.present || info.disabled) {
            lastApplyOk = false;
            applyFailCount++;
            lastApplyTry = System.currentTimeMillis();
            return;
        }

        if (info.base != null && !info.base.isEmpty()) lastBase = info.base;
        Store.ensureDefaults(this, info.base);
        String desired = Store.resolveMode(this, pkg, info.base);
        String desiredProfile = Store.resolveProfile(this, pkg);
        boolean variantChanged = lastVariant == null || !lastVariant.equals(info.variant);
        boolean changedMode = lastAppliedMode == null || !desired.equals(lastAppliedMode);
        boolean changedProfile = lastAppliedProfile == null || !desiredProfile.equals(lastAppliedProfile);

        // 模式 / 配置类型 / 版本都没变时直接跳过：例如在多个「跟随全局默认」的日用应用间切换，
        // 不再发起 root、不再重写节点；只有切到单独指定了模式的应用、切到游戏配置或规则变更
        // （force）时才真正执行一次调度。上次应用失败（lastApplyOk=false）时也重试。
        if (!force && lastApplyOk && !variantChanged && !changedMode && !changedProfile) {
            Store.setAppliedApp(this, pkg);
            broadcastState();
            return;
        }

        lastApplyTry = System.currentTimeMillis();
        RootShell.Result r = Module.applyMode(desired, desiredProfile, false);
        boolean ok = r.ok() && !r.output.contains("NO_MODULE");
        if (!ok) {
            lastApplyOk = false;
            applyFailCount++;
            lastFailNote = "apply-fail rc=" + r.code;
            return;
        }

        lastApplyOk = true;
        applyFailCount = 0;
        lastFailNote = "";
        lastVariant = info.variant;
        lastAppliedMode = desired;
        lastAppliedProfile = desiredProfile;
        lastFastApply = System.currentTimeMillis();
        Store.setApplied(this, desired);
        Store.setAppliedProfile(this, desiredProfile);
        Store.setAppliedApp(this, pkg);

        main.post(new Runnable() {
            @Override
            public void run() {
                ensureForeground(lastAppliedMode, lastAppliedProfile);
                broadcastState();
            }
        });
    }

    /**
     * 开机早期部分 cpufreq cluster（超大核）可能还没建立 policy，首轮应用会漏写频率；
     * 开机后 20 秒 / 60 秒各强制重评一次，系统就绪后补写，无需用户手动切档。
     */
    private void scheduleBootSettleReapply() {
        if (bootSettleScheduled) return;
        if (sceneTakeover) return;
        if (SystemClock.elapsedRealtime() > 10L * 60L * 1000L) return;
        bootSettleScheduled = true;
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (sceneTakeover) return;
                forceApply = true;
                wake();
            }
        }, 20000L);
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (sceneTakeover) return;
                forceApply = true;
                wake();
            }
        }, 60000L);
    }

    private String firstLine(String s) {
        if (s == null) return "";
        String t = s.trim();
        int i = t.indexOf('\n');
        return i < 0 ? t : t.substring(0, i);
    }

    private void broadcastState() {
        try {
            Intent i = new Intent(ACTION_STATE);
            i.setPackage(getPackageName());
            sendBroadcast(i);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        super.onTaskRemoved(rootIntent);
        // 最近任务被划掉时确保前台服务与通知继续存活（ColorOS 部分版本会顺带清理服务）
        try {
            Intent i = new Intent(getApplicationContext(), AutoSwitchService.class);
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
            else startService(i);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onDestroy() {
        alive = false;
        RUNNING = false;
        main.removeCallbacks(notifTicker);
        wake();
        // Service 被系统杀掉时不会走 onDestroy，auto.on 标记保留供守护拉起
        if (worker != null) {
            worker.interrupt();
            worker = null;
        }
        try {
            // 保留通知（不随服务销毁立即移除），避免系统回收服务时通知“掉一下又出现”；
            // 服务重启后会复用同一通知 ID 继续更新，真正停用/卸载 App 时系统会清除通知
            stopForeground(STOP_FOREGROUND_DETACH);
        } catch (Exception ignored) {
        }
        foregroundStarted = false;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
