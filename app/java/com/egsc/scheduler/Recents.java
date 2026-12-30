package com.egsc.scheduler;

import android.app.ActivityManager;
import android.content.Context;

import java.util.List;

/** 最近任务卡片显隐：AppTask.setExcludeFromRecents（设置页开关与首次引导共用） */
final class Recents {

    private Recents() {}

    /** 按当前保存的开关应用一次 */
    static void apply(Context c) {
        apply(c, Store.isHideRecents(c));
    }

    /** 切换并立即生效 */
    static void set(Context c, boolean hide) {
        Store.setHideRecents(c, hide);
        apply(c, hide);
    }

    private static void apply(Context c, boolean hide) {
        try {
            ActivityManager am = (ActivityManager) c.getApplicationContext()
                    .getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return;
            List<ActivityManager.AppTask> tasks = am.getAppTasks();
            if (tasks == null) return;
            for (ActivityManager.AppTask t : tasks) {
                try {
                    t.setExcludeFromRecents(hide);
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        }
    }
}
