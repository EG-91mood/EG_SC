package com.egsc.scheduler;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

/**
 * 无障碍保护（App 端）。
 *
 * 检测与自愈已全部移植到模块端常驻守护 egsc_guard.sh，App 里不做任何无障碍检测/重绑：
 *   - 开关：App 只写/删 /data/adb/EG_SC/keepalive.on（markWanted）；
 *   - 服务上报：KeepAliveService 在 onServiceConnected 时被动写入当前进程 pid 到
 *     /data/adb/EG_SC/keepalive.bound，onUnbind/onDestroy 删除；
 *   - 守护：读取开关与连接标记，负责补写列表、检测失效（含「此服务出现故障」）并自动重绑；
 *     把结果写入 /data/adb/EG_SC/keepalive.state（ok / fix / fault / off / noapp）；
 *   - 界面显示：queryState() 只读取守护写出的状态文件，不做检测判断。
 */
public final class KeepAlive {

    public static final String STATE_OK = "ok";
    public static final String STATE_FIX = "fix";
    public static final String STATE_FAULT = "fault";
    public static final String STATE_OFF = "off";
    public static final String STATE_NOAPP = "noapp";

    public interface StateCallback {
        void done(String state);
    }

    private KeepAlive() {}

    /** 记录保护开关，并写/删开关文件；激活、检测、重绑由模块守护接管 */
    public static void markWanted(Context c, boolean on) {
        Store.setKeepAliveWanted(c, on);
        final String cmd = on
                ? "mkdir -p /data/adb/EG_SC; touch /data/adb/EG_SC/keepalive.on; chmod 644 /data/adb/EG_SC/keepalive.on 2>/dev/null"
                : "rm -f /data/adb/EG_SC/keepalive.on /data/adb/EG_SC/keepalive.bound";
        try {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        RootShell.exec(cmd, 8);
                    } catch (Exception ignored) {
                    }
                }
            }, "egsc-keepflag").start();
        } catch (Exception ignored) {
        }
    }

    /** 读取模块守护写出的状态文件（只用于界面显示，App 自己不做检测） */
    public static void queryState(final StateCallback cb) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                String state = "";
                try {
                    RootShell.Result r = RootShell.exec(
                            "cat /data/adb/EG_SC/keepalive.state 2>/dev/null | head -1", 6);
                    if (r.ok() && r.output != null) {
                        String t = r.output.trim();
                        int i = t.indexOf(' ');
                        if (i < 0) i = t.length();
                        if (i > 0) state = t.substring(0, i);
                    }
                } catch (Exception ignored) {
                }
                final String res = state;
                if (cb != null) {
                    new Handler(Looper.getMainLooper()).post(new Runnable() {
                        @Override
                        public void run() {
                            cb.done(res);
                        }
                    });
                }
            }
        }, "egsc-keepstate").start();
    }
}
