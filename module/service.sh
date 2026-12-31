#!/system/bin/sh
MODDIR=${0%/*}
EGSC_DIR=/data/adb/EG_SC
export MODDIR EGSC_DIR
# 开机 service 环境可能缺少系统命令目录，统一补全，保证守护里的 getevent/settings/cmd 可用
PATH="/system/bin:/system/xbin:/vendor/bin:/system/sbin:/sbin:/data/adb/magisk:${PATH}"
export PATH
PKG=com.egsc.scheduler

# 常驻进程命名：EG_A=刷新率守护 / EG_B=触摸监听 / EG_C=无障碍守护 / EG_D=耗电采样 / EG_E=深度睡眠守护 / EG_F=日用静止守护
# 通过指向 /system/bin/sh 的符号链接以别名启动，进程列表直接显示别名
PROC_BIN_DIR=$EGSC_DIR/bin
prepare_proc_names() {
    mkdir -p "$PROC_BIN_DIR" 2>/dev/null || return 1
    _pn_sh=${EGSC_SH:-/system/bin/sh}
    if [ ! -x "$_pn_sh" ]; then
        _pn_sh=$(command -v sh 2>/dev/null)
    fi
    [ -n "$_pn_sh" ] && [ -x "$_pn_sh" ] || return 1
    ln -sf "$_pn_sh" "$PROC_BIN_DIR/EG_A" 2>/dev/null
    ln -sf "$_pn_sh" "$PROC_BIN_DIR/EG_B" 2>/dev/null
    ln -sf "$_pn_sh" "$PROC_BIN_DIR/EG_C" 2>/dev/null
    ln -sf "$_pn_sh" "$PROC_BIN_DIR/EG_D" 2>/dev/null
    ln -sf "$_pn_sh" "$PROC_BIN_DIR/EG_E" 2>/dev/null
    ln -sf "$_pn_sh" "$PROC_BIN_DIR/EG_F" 2>/dev/null
    case ":$PATH:" in
        *":$PROC_BIN_DIR:"*) ;;
        *) PATH="$PROC_BIN_DIR:$PATH"; export PATH ;;
    esac
    return 0
}

mkdir -p $EGSC_DIR 2>/dev/null
# 清理历史调试日志（模块目录旧版 debug.log 等）；保留 power-*.log 供 App 耗电统计导入
for _lf in "$EGSC_DIR"/*.log; do
    [ -f "$_lf" ] || continue
    case "${_lf##*/}" in power-*.log) continue ;; esac
    rm -f "$_lf" 2>/dev/null
done
rm -f $EGSC_DIR/*.log.tmp $MODDIR/debug.log $MODDIR/debug.log.tmp 2>/dev/null

# 把 EG_SC 加入系统省电白名单并放开后台运行，减少 ColorOS / 系统冻结进程导致
# 无障碍服务绑定失效（系统设置里显示「此服务出现故障 / 无法运行」）
dumpsys deviceidle whitelist +$PKG >/dev/null 2>&1
cmd appops set $PKG RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1
cmd appops set $PKG RUN_IN_BACKGROUND allow >/dev/null 2>&1

# 接管方式：/data/adb/EG_SC/takeover = scene 时为 Scene 接管（保留/补写 powercfg 入口），
# 否则为本 App 接管（清理旧入口，避免 Scene 与 App 同时切档）
TAKEOVER=app
if [ -f "$EGSC_DIR/takeover" ]; then
    TAKEOVER=$(cat "$EGSC_DIR/takeover" 2>/dev/null | tr -d ' \r\n')
fi
[ "$TAKEOVER" = "scene" ] || TAKEOVER=app
if [ "$TAKEOVER" = "scene" ] && [ -f "$MODDIR/powercfg.sh" ]; then
    command -v chattr >/dev/null 2>&1 && chattr -i /data/powercfg.sh /data/powercfg.json 2>/dev/null
    cp -f "$MODDIR/powercfg.sh" /data/powercfg.sh 2>/dev/null
    cp -f "$MODDIR/powercfg.json" /data/powercfg.json 2>/dev/null
    chmod 755 /data/powercfg.sh 2>/dev/null
    chmod 644 /data/powercfg.json 2>/dev/null
else
    rm -f /data/powercfg.sh /data/powercfg.json 2>/dev/null
fi

# 开机清空运行态缓存，确保第一轮必然重新写入节点
rm -f $MODDIR/mode $MODDIR/applied_variant $MODDIR/applied_profile
# 开机 sysfs 已回到默认：清掉上次运行残留的风驰等待/状态（避免守护按旧时间误回退）
rm -f $EGSC_DIR/fengchi.wait $EGSC_DIR/fengchi.wait.tmp $EGSC_DIR/fengchi.state 2>/dev/null
# 开机 sysfs 重置：清掉日用静止配置的残留状态（避免按旧静止标记判断）
rm -f $EGSC_DIR/idle.active $EGSC_DIR/idle.since $EGSC_DIR/idle.mode $EGSC_DIR/idle.touch $EGSC_DIR/idle.snap $EGSC_DIR/idle.snap.tmp 2>/dev/null

# 从旧版升级时补写 variant（持久化副本在 /data/adb/EG_SC/variant）
if [ ! -f $MODDIR/variant ]; then
    if [ -f $EGSC_DIR/variant ]; then
        cp $EGSC_DIR/variant $MODDIR/variant
    else
        echo coloros_walt > $MODDIR/variant
    fi
fi

# 开机一次性任务（不轮询调度，省电）：
#   1) 拉起无障碍保护守护（常驻，内部按 keepalive.on 决定是否维护；App 不再做任何无障碍检测）；
#   2) 拉起自动接管前台服务（强制开启）。若暂未起来，最多重试 24 次（每 5 秒），
#      一旦服务已在运行立即退出。全部做完子进程结束，不留在后台。
(
    _n=0
    while [ "$(getprop sys.boot_completed 2>/dev/null | tr -d ' \r\n')" != "1" ] && [ $_n -lt 90 ]; do
        sleep 2
        _n=$((_n + 1))
    done
    sleep 3

    # 无障碍守护：常驻检测/自愈（列表补写、故障重绑、关闭时清理），单实例由 guard.pid 保证
    if [ -f "$MODDIR/egsc_guard.sh" ]; then
        if prepare_proc_names && command -v EG_C >/dev/null 2>&1; then
            EGSC_MODDIR="$MODDIR" EG_C -s daemon < "$MODDIR/egsc_guard.sh" >/dev/null 2>&1 &
        else
            sh $MODDIR/egsc_guard.sh daemon >/dev/null 2>&1 &
        fi
    fi

    # 耗电统计采样守护（EG_D）：独立于 App 运行，每 3 秒采样电池并写 power-YYYYMMDD.log
    if [ -f "$MODDIR/egsc_power.sh" ]; then
        if prepare_proc_names && command -v EG_D >/dev/null 2>&1; then
            EGSC_MODDIR="$MODDIR" EG_D -s daemon < "$MODDIR/egsc_power.sh" >/dev/null 2>&1 &
        else
            sh $MODDIR/egsc_power.sh daemon >/dev/null 2>&1 &
        fi
    fi

    # 深度睡眠守护（EG_E）：按 dsleep.conf（默认开启）拉起；首次自动生成配置并写入永久豁免白名单
    if [ -f "$MODDIR/egsc_deepsleep.sh" ]; then
        sh $MODDIR/egsc_deepsleep.sh boot >/dev/null 2>&1
    fi

    # GPU Boost：按上次调度配置的值恢复（日用 gpu_boost=0 禁止 / 游戏 =1 放开）
    if [ -f "$MODDIR/egsc_gpuboost.sh" ]; then
        sh $MODDIR/egsc_gpuboost.sh keep >/dev/null 2>&1
    fi

    # 日用静止配置守护（EG_F）：监听触摸屏，日用模式下 2.5 秒无触摸切静止配置（触摸监听 EG_G）
    if [ -f "$MODDIR/egsc_idle.sh" ]; then
        sh "$MODDIR/egsc_idle.sh" ensure >/dev/null 2>&1
    fi

    # 刷新率管理：配置为启用时拉起常驻守护（活动/闲置双档 + 严格重复下发）
    if [ -f "$MODDIR/egsc_refresh.sh" ]; then
        sh $MODDIR/egsc_refresh.sh boot >/dev/null 2>&1
        # 开机满 60 秒的复核由常驻守护静默完成（不重启、不额外写日志）；App 的 AutoSwitchService
        # 启动后调 appboot 在 su 环境重拉守护与触摸监听（早期环境 getevent 可能读不到输入导致锁 60）
    fi

    _i=0
    while [ $_i -lt 24 ]; do
        if dumpsys activity services $PKG 2>/dev/null | grep -q "AutoSwitchService"; then
            break
        fi
        if pm path $PKG >/dev/null 2>&1; then
            am start-foreground-service -n "$PKG/.AutoSwitchService" >/dev/null 2>&1 \
                || am startservice -n "$PKG/.AutoSwitchService" >/dev/null 2>&1
        fi
        _i=$((_i + 1))
        sleep 5
    done

    # 开机稳定后补写调度：开机早期个别 cluster（超大核）可能尚未就绪导致首轮漏写频率，
    # 系统稳定后按已生效的 mode/profile 强制重写两次（25s / 55s），无需用户手动切换档位
    (
        sleep 25
        _n=0
        while [ $_n -lt 2 ]; do
            _m=$(cat "$MODDIR/mode" 2>/dev/null | tr -d '\r\n')
            _p=$(cat "$MODDIR/applied_profile" 2>/dev/null | tr -d '\r\n')
            case "$_m" in powersave|balance|performance|fast) ;; *) _m="" ;; esac
            case "$_p" in daily|game) ;; *) _p="" ;; esac
            if [ -n "$_m" ] && [ -n "$_p" ]; then
                EGSC_FORCE_APPLY=1 EGSC_QUIET=1 sh "$MODDIR/power_switch.sh" "$_m" "$_p" >/dev/null 2>&1
            fi
            _n=$((_n + 1))
            [ $_n -lt 2 ] && sleep 30
        done
    ) &
) >/dev/null 2>&1 &

# 开机后补装 / 更新内置 App（刷入阶段未装成功，或模块带了新 APK 时）
(
    APK=$MODDIR/EG_SC.apk
    [ -f "$APK" ] || exit 0
    _md5=$(md5sum "$APK" 2>/dev/null | awk '{print $1}')
    [ -n "$_md5" ] || exit 0
    _old=$(cat $EGSC_DIR/.apk_md5 2>/dev/null | tr -d ' \r\n')
    _n=0
    while [ "$(getprop sys.boot_completed 2>/dev/null | tr -d ' \r\n')" != "1" ] && [ $_n -lt 120 ]; do
        sleep 2
        _n=$((_n + 1))
    done
    sleep 2
    _pkg=$(pm path com.egsc.scheduler 2>/dev/null)
    if [ "$_md5" != "$_old" ] || [ -z "$_pkg" ]; then
        if pm install -r -d "$APK" >/dev/null 2>&1 || cmd package install -r -d "$APK" >/dev/null 2>&1; then
            echo "$_md5" > $EGSC_DIR/.apk_md5
            chmod 644 $EGSC_DIR/.apk_md5 2>/dev/null
        fi
    fi
) >/dev/null 2>&1 &
