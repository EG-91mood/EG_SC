package com.egsc.scheduler;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 开机后如果用户开启过自动接管，则恢复前台服务（无障碍检测/自愈由模块守护 egsc_guard.sh 负责） */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        // 自动接管强制开启：开机后恢复前台接管服务（start 内部已捕获异常并记日志）
        AutoSwitchService.start(context);
    }
}
