package com.egsc.scheduler;

import android.Manifest;
import android.app.AppOpsManager;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;

/**
 * 权限检测与系统设置跳转。
 * 引导页（SetupActivity）与「权限」页（MainActivity）共用，避免两边各维护一份实现。
 */
final class Perms {

    private Perms() {}

    /** 使用情况访问（识别前台应用） */
    static boolean hasUsageAccess(Context c) {
        try {
            AppOpsManager ops = (AppOpsManager) c.getSystemService(Context.APP_OPS_SERVICE);
            if (ops == null) return false;
            int mode;
            if (Build.VERSION.SDK_INT >= 29) {
                mode = ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                        android.os.Process.myUid(), c.getPackageName());
            } else {
                mode = ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                        android.os.Process.myUid(), c.getPackageName());
            }
            if (mode == AppOpsManager.MODE_DEFAULT) {
                return c.checkCallingOrSelfPermission(Manifest.permission.PACKAGE_USAGE_STATS)
                        == PackageManager.PERMISSION_GRANTED;
            }
            return mode == AppOpsManager.MODE_ALLOWED;
        } catch (Exception e) {
            return false;
        }
    }

    static boolean notificationsEnabled(Context c) {
        try {
            NotificationManager nm =
                    (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            return nm == null || nm.areNotificationsEnabled();
        } catch (Exception e) {
            return false;
        }
    }

    static boolean ignoringBattery(Context c) {
        try {
            PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(c.getPackageName());
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 应用列表权限：Manifest 已声明 QUERY_ALL_PACKAGES（安装时权限）；
     * 但 ColorOS / HyperOS 等系统另有「读取应用列表」隐私开关，关闭后应用只能看到极少数包。
     * 这里声明检查外再做一次真实枚举探测（只看到自己/系统包即视为被限制）。
     */
    private static volatile boolean appListCached = false;
    private static volatile long appListCheckedAt = 0L;

    static boolean hasAppListAccess(Context c) {
        long now = System.currentTimeMillis();
        if (appListCheckedAt > 0 && now - appListCheckedAt < 10000L) return appListCached;
        boolean ok = false;
        try {
            if (c.checkCallingOrSelfPermission(Manifest.permission.QUERY_ALL_PACKAGES)
                    == PackageManager.PERMISSION_GRANTED) {
                ok = c.getPackageManager().getInstalledApplications(0).size() > 1;
            }
        } catch (Throwable ignored) {
        }
        appListCached = ok;
        appListCheckedAt = now;
        return ok;
    }

    /** 从系统设置返回后清掉应用列表探测缓存，立即重新检测 */
    static void invalidateAppListCache() {
        appListCheckedAt = 0L;
    }

    static void openUsageSettings(Context c) {
        try {
            c.startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
        } catch (Exception e) {
            try {
                c.startActivity(new Intent(Settings.ACTION_SETTINGS));
            } catch (Exception ignored) {
            }
        }
    }

    /** 打开本应用的通知设置；失败返回 false（调用方再决定是否申请 POST_NOTIFICATIONS） */
    static boolean openNotifSettings(Context c) {
        try {
            Intent i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
            i.putExtra(Settings.EXTRA_APP_PACKAGE, c.getPackageName());
            c.startActivity(i);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    static void openBatterySettings(Context c) {
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            i.setData(Uri.parse("package:" + c.getPackageName()));
            c.startActivity(i);
        } catch (Exception e) {
            try {
                c.startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Exception ignored) {
            }
        }
    }

    /** 打开本应用详情页（ColorOS 等系统在此页里管理「应用列表」等隐私权限） */
    static void openAppDetails(Context c) {
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(Uri.parse("package:" + c.getPackageName()));
            c.startActivity(i);
        } catch (Exception e) {
            try {
                c.startActivity(new Intent(Settings.ACTION_SETTINGS));
            } catch (Exception ignored) {
            }
        }
    }
}
