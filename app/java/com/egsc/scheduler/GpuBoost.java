package com.egsc.scheduler;

/**
 * 调度配置里的「禁止 GPU Boost」保持：日用配置 gpu_boost=0 时，把 dcvs_boost 与
 * min_pwrlevel 压低后周期性压回（抵消系统抬升）；游戏配置 gpu_boost=1 时脚本自动跳过。
 * 具体写入逻辑在模块脚本 egsc_gpuboost.sh，这里只负责触发。
 */
public final class GpuBoost {

    private GpuBoost() {}

    /** 按调度配置的 gpu_boost 当前值再同步一次（日用禁止 / 游戏放开） */
    public static RootShell.Result reapply() {
        String cmd = "MOD=" + Module.DIR + ";"
                + "[ -f $MOD/egsc_gpuboost.sh ] || exit 0;"
                + "sh $MOD/egsc_gpuboost.sh keep >/dev/null 2>&1";
        return RootShell.exec(cmd, 12);
    }
    /** 还原 GPU Boost 节点并放开（切到第三方接管 / 停用本 App 调度时清理） */
    public static RootShell.Result restore() {
        String cmd = "MOD=" + Module.DIR + ";"
                + "[ -f $MOD/egsc_gpuboost.sh ] || exit 0;"
                + " sh $MOD/egsc_gpuboost.sh restore >/dev/null 2>&1";
        return RootShell.exec(cmd, 12);
    }

}
