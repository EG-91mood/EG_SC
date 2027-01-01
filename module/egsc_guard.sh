#!/system/bin/sh
# EG_SC 无障碍守护（模块端常驻 daemon）
#
# 职责（全部在守护里完成，App 不再做任何无障碍检测/重绑）：
#   1) 读取 App 写的开关文件 /data/adb/EG_SC/keepalive.on：
#        - 存在  → 保证无障碍组件在系统列表里、总开关打开，并持续检测服务是否真正连接；
#        - 不存在 → 把本组件从系统列表移除（只清理一次，之后待命零开销）。
#   2) 检测服务是否真正绑定（系统显示「此服务出现故障 / 无法运行」也算失效）：
#      App 的 KeepAliveService 在 onServiceConnected 时把当前进程 pid 写进
#      /data/adb/EG_SC/keepalive.bound，onUnbind/onDestroy 时删除；守护校验该文件里的
#      pid 是否仍存活且属于 com.egsc.scheduler。
#   3) 列表缺失 → 补写（不摘除，避免打断绑定）；
#      列表里有但未连接 → 自动完整重绑（先只摘本组件再写回；仍失败则关总开关再开，
#      等同于系统设置里手动关闭再开启），带退避冷却，失败最多 300s 重试一次。
#   4) 把状态写进 /data/adb/EG_SC/keepalive.state（供 App 界面显示）：
#        ok    已连接
#        fix   正在补写/等待绑定
#        fault 已连接失效，重绑中/重绑失败
#        off   保护未开启
#        noapp 未安装 EG_SC App
#
# 用法：sh egsc_guard.sh [daemon|once]
#   默认 daemon：常驻循环（service.sh 开机拉起，单实例由 guard.pid 保证）
#   once       只执行一轮检查后退出（自测用）

# 常驻进程以别名 EG_C 通过 stdin 方式执行本脚本（$0 为 EG_C），模块目录由 EGSC_MODDIR 传入
if [ -n "${EGSC_MODDIR:-}" ]; then
    MODDIR=$EGSC_MODDIR
else
    MODDIR=${0%/*}
fi
EGSC_DIR=${EGSC_DIR:-/data/adb/EG_SC}
PKG=com.egsc.scheduler
SVC1="$PKG/$PKG.KeepAliveService"
ON="$EGSC_DIR/keepalive.on"
BOUND="$EGSC_DIR/keepalive.bound"
STATE="$EGSC_DIR/keepalive.state"
PIDF="$EGSC_DIR/guard.pid"
INTERVAL=${EGSC_GUARD_INTERVAL:-5}
# 自适应轮询间隔：正常已连接时放慢唤醒；保护关闭待命时更长；异常/重绑中保持 5 秒
OK_INTERVAL=${EGSC_GUARD_OK_INTERVAL:-10}
OFF_INTERVAL=${EGSC_GUARD_OFF_INTERVAL:-30}
FIXED_INTERVAL=${EGSC_GUARD_INTERVAL:+1}
NEXT_SLEEP=$INTERVAL
# 自动接管服务保活：auto.on 存在表示自动接管/常驻通知在用，服务被系统清理时重新拉起
AUTO_ON="$EGSC_DIR/auto.on"
LAST_AUTO_CHECK=0
# 耗电采样守护保活（EG_D）
POWER_PIDF="$EGSC_DIR/power.pid"
LAST_POWER_CHECK=0

# 运行日志已按用户要求移除：glog 保留空实现，调用点无需改动且不写盘、不 fork
glog() {
    :
}

write_state() {
    # $1=状态词
    mkdir -p "$EGSC_DIR" 2>/dev/null
    echo "$1 $(date +%s)" > "$STATE.tmp" 2>/dev/null && mv "$STATE.tmp" "$STATE" 2>/dev/null
    chmod 644 "$STATE" 2>/dev/null
}

# 读取当前无障碍服务列表（去掉换行；null 归一为空串）
read_list() {
    _cur=$(settings get secure enabled_accessibility_services 2>/dev/null | tr -d '\r\n')
    [ "$_cur" = "null" ] && _cur=""
    CUR="$_cur"
}

# 列表里是否包含本组件（兼容 pkg/.Class 与 pkg/pkg.Class 两种写法）
list_has_ours() {
    case "$CUR" in
        *KeepAliveService*) return 0 ;;
    esac
    return 1
}

# 从列表里去掉本组件后剩下的其他无障碍服务（保持其他服务原样）
compute_rest() {
    REST=$(printf '%s' "$CUR" | tr ':' '\n' | grep -v 'KeepAliveService' | grep -v '^$' | tr '\n' ':' | sed 's/:$//')
}

# 写入「其他服务 + 本组件」并打开总开关
put_ours() {
    if [ -z "$REST" ]; then
        settings put secure enabled_accessibility_services "$SVC1" 2>/dev/null
    else
        settings put secure enabled_accessibility_services "${REST}:${SVC1}" 2>/dev/null
    fi
    settings put secure accessibility_enabled 1 2>/dev/null
}

# 只写入「其他服务」（没有其他服务就清空列表）
put_rest() {
    if [ -z "$REST" ]; then
        settings delete secure enabled_accessibility_services 2>/dev/null
    else
        settings put secure enabled_accessibility_services "$REST" 2>/dev/null
    fi
}

# 服务是否真正连接：bound 文件存在 + 记录的进程存活 + 确实属于本应用
bound_ok() {
    [ -f "$BOUND" ] || return 1
    # 内建 read 读取 pid 与 cmdline（遇到 NUL 截断即包名），正常路径不再 fork tr/cut
    IFS= read -r _pid < "$BOUND" 2>/dev/null
    case "$_pid" in ''|*[!0-9]*) return 1 ;; esac
    kill -0 "$_pid" 2>/dev/null || return 1
    IFS= read -r _cmd < "/proc/$_pid/cmdline" 2>/dev/null
    case "$_cmd" in
        *"$PKG"*) return 0 ;;
    esac
    # 兜底：cmdline 不可读时看 comm（Android 截断到 15 字符）
    IFS= read -r _comm < "/proc/$_pid/comm" 2>/dev/null
    case "$_comm" in com.egsc.schedu*) return 0 ;; esac
    return 1
}

# 等待服务连接：$1=等待次数（每次约 0.25s）
wait_bound() {
    _n=$1
    while [ "$_n" -gt 0 ]; do
        bound_ok && return 0
        sleep 0.25 2>/dev/null || sleep 1
        _n=$((_n - 1))
    done
    bound_ok
}

# 完整重绑（与系统设置里手动关闭再开启等效）
# 第一轮：只摘掉本组件（保留其他服务）→ 等系统解绑 → 写回 → 打开总开关
# 第二轮（第一轮仍未连上）：先关总开关 → 摘除 → 写回 → 开总开关
rebind() {
    read_list
    compute_rest
    if [ -z "$REST" ]; then
        settings delete secure enabled_accessibility_services 2>/dev/null
        settings put secure accessibility_enabled 0 2>/dev/null
    else
        settings put secure enabled_accessibility_services "$REST" 2>/dev/null
    fi
    sleep 0.8 2>/dev/null || sleep 1
    put_ours
    wait_bound 12 && return 0

    settings put secure accessibility_enabled 0 2>/dev/null
    read_list
    compute_rest
    put_rest
    sleep 1
    put_ours
    wait_bound 16
}

# 关闭保护时从列表移除本组件（只动自己，保留其他无障碍服务）
remove_ours() {
    read_list
    if list_has_ours; then
        compute_rest
        if [ -z "$REST" ]; then
            settings delete secure enabled_accessibility_services 2>/dev/null
            settings put secure accessibility_enabled 0 2>/dev/null
        else
            settings put secure enabled_accessibility_services "$REST" 2>/dev/null
            settings put secure accessibility_enabled 1 2>/dev/null
        fi
        glog "已关闭保护，从列表移除无障碍服务"
    fi
    rm -f "$BOUND" 2>/dev/null
}

# ---------- 风驰等待任务（ColorOS 游戏配置：限频风驰 / 原版增强风驰） ----------
# 由 power_switch.sh 写入 /data/adb/EG_SC/fengchi.wait：
#   "<mode> <startUptimeSec> <variant>"
# 60 秒内每秒检测 CPU 调速器是否已被官方风驰切到 scx 或 hmbird：
#   - 识别到 → 以 EGSC_FENGCHI_TAKEOVER=1 调用 power_switch.sh 应用该档配置正式接管；
#   - 60 秒内未切换 → 自动让「原版 Walt 调度」（ColorOS 游戏配置 performance 档）接管；
#   - 等待期间 run_daemon 会把轮询间隔压到 1 秒（每秒检查一次调速器）。
FENGCHI_WAIT="$EGSC_DIR/fengchi.wait"
FENGCHI_STATE="$EGSC_DIR/fengchi.state"
FENGCHI_TIMEOUT=60

fengchi_gov_ready() {
    for _gf in /sys/devices/system/cpu/cpufreq/policy*/scaling_governor; do
        [ -r "$_gf" ] || continue
        _gv=""
        IFS= read -r _gv < "$_gf" 2>/dev/null
        case "$_gv" in
            *scx*|*hmbird*) return 0 ;;
        esac
    done
    return 1
}

check_fengchi() {
    [ -f "$FENGCHI_WAIT" ] || return 0
    _fm=""; _fs=""; _fv=""
    IFS=' ' read -r _fm _fs _fv < "$FENGCHI_WAIT" 2>/dev/null
    case "$_fm" in
        powersave|balance) ;;
        *)
            rm -f "$FENGCHI_WAIT" 2>/dev/null
            return 0
            ;;
    esac
    _fup=""
    IFS= read -r _fup < /proc/uptime 2>/dev/null
    _fnow=${_fup%%.*}
    case "$_fnow" in ''|*[!0-9]*) _fnow=0 ;; esac
    case "$_fs" in ''|*[!0-9]*) _fs=$_fnow ;; esac
    _fage=$((_fnow - _fs))

    if fengchi_gov_ready; then
        # 已切到 scx / hmbird：按目标档位正式接管
        rm -f "$FENGCHI_WAIT" 2>/dev/null
        echo "taken $_fm $_fnow" > "$FENGCHI_STATE" 2>/dev/null
        chmod 644 "$FENGCHI_STATE" 2>/dev/null
        glog "风驰调速器已切换，接管模式=$_fm"
        EGSC_FENGCHI_TAKEOVER=1 EGSC_DIR="$EGSC_DIR" \
            sh "$MODDIR/power_switch.sh" "$_fm" game >/dev/null 2>&1
        return 0
    fi
    if [ "$_fage" -ge "$FENGCHI_TIMEOUT" ]; then
        # 60 秒内未识别到 scx / hmbird：自动回退「原版 Walt 调度」接管
        rm -f "$FENGCHI_WAIT" 2>/dev/null
        echo "timeout $_fm $_fnow walt" > "$FENGCHI_STATE" 2>/dev/null
        chmod 644 "$FENGCHI_STATE" 2>/dev/null
        glog "风驰超时未切换，回退原版 Walt 调度"
        EGSC_FENGCHI_TAKEOVER=1 EGSC_DIR="$EGSC_DIR" \
            sh "$MODDIR/power_switch.sh" performance game >/dev/null 2>&1
        return 0
    fi
    return 1
}

# ---------- 深度睡眠守护（EG_E）看护：按 dsleep.conf 的 enable 确保守护运行/停止 ----------
check_deepsleep() {
    [ -f "$MODDIR/egsc_deepsleep.sh" ] || return 0
    _dsc="$EGSC_DIR/dsleep.conf"
    [ -f "$_dsc" ] || return 0
    _dse=""
    while IFS= read -r _dsl; do
        case "$_dsl" in
            enable=*) _dse=${_dsl#enable=} ;;
        esac
    done < "$_dsc"
    _dsalive=0
    if [ -f "$EGSC_DIR/ds.pid" ]; then
        _dsp=""
        IFS= read -r _dsp < "$EGSC_DIR/ds.pid" 2>/dev/null
        case "$_dsp" in
            ''|*[!0-9]*) ;;
            *)
                if kill -0 "$_dsp" 2>/dev/null; then
                    _dscm=""
                    IFS= read -r _dscm < "/proc/$_dsp/comm" 2>/dev/null
                    case "$_dscm" in
                        EG_E) _dsalive=1 ;;
                        *)
                            _dscl=$(tr '\0' ' ' < "/proc/$_dsp/cmdline" 2>/dev/null)
                            case "$_dscl" in *egsc_deepsleep.sh*) _dsalive=1 ;; esac
                            ;;
                    esac
                fi
                ;;
        esac
    fi
    if [ "$_dse" = "1" ] && [ "$_dsalive" = "0" ]; then
        sh "$MODDIR/egsc_deepsleep.sh" ensure >/dev/null 2>&1
    elif [ "$_dse" != "1" ] && [ "$_dsalive" = "1" ]; then
        sh "$MODDIR/egsc_deepsleep.sh" stop >/dev/null 2>&1
    fi
}

# ---------- 日用静止配置守护（EG_F）看护：异常退出自动补拉 ----------
check_idle() {
    [ -f "$MODDIR/egsc_idle.sh" ] || return 0
    if [ -f "$EGSC_DIR/idle.pid" ]; then
        _ip=""
        IFS= read -r _ip < "$EGSC_DIR/idle.pid" 2>/dev/null
        case "$_ip" in
            ''|*[!0-9]*) ;;
            *)
                if kill -0 "$_ip" 2>/dev/null; then
                    _icm=""
                    IFS= read -r _icm < "/proc/$_ip/comm" 2>/dev/null
                    case "$_icm" in EG_F) return 0 ;; esac
                    _icl=$(tr '\0' ' ' < "/proc/$_ip/cmdline" 2>/dev/null)
                    case "$_icl" in *egsc_idle.sh*) return 0 ;; esac
                fi
                ;;
        esac
    fi
    sh "$MODDIR/egsc_idle.sh" ensure >/dev/null 2>&1
}

# 自动接管服务（AutoSwitchService）保活：每 30 秒检查一次，服务被杀后拉起，
# 恢复常驻通知、前台状态发布（刷新率/耗电归属）与耗电样本导入。
check_auto_service() {
    [ -f "$AUTO_ON" ] || return 0
    _anow=$(date +%s)
    [ $((_anow - LAST_AUTO_CHECK)) -lt 30 ] && return 0
    LAST_AUTO_CHECK=$_anow
    if dumpsys activity services "$PKG" 2>/dev/null | grep -q "AutoSwitchService"; then
        return 0
    fi
    if pm path "$PKG" >/dev/null 2>&1; then
        am start-foreground-service -n "$PKG/.AutoSwitchService" >/dev/null 2>&1 \
            || am startservice -n "$PKG/.AutoSwitchService" >/dev/null 2>&1
    fi
    return 0
}

# 耗电采样守护（EG_D）保活：每 30 秒检查一次 pid，守护异常退出后重新拉起，
# 避免 Scene 接管或系统清理期间耗电日志停止记录。
check_power_daemon() {
    [ -f "$MODDIR/egsc_power.sh" ] || return 0
    _pnow=$(date +%s)
    [ $((_pnow - LAST_POWER_CHECK)) -lt 30 ] && return 0
    LAST_POWER_CHECK=$_pnow
    _ppid=""
    [ -f "$POWER_PIDF" ] && IFS= read -r _ppid < "$POWER_PIDF" 2>/dev/null
    case "$_ppid" in ''|*[!0-9]*) _ppid="" ;; esac
    if [ -n "$_ppid" ] && kill -0 "$_ppid" 2>/dev/null; then
        return 0
    fi
    if [ -x "$EGSC_DIR/bin/EG_D" ]; then
        EGSC_MODDIR="$MODDIR" "$EGSC_DIR/bin/EG_D" -s daemon < "$MODDIR/egsc_power.sh" >/dev/null 2>&1 &
    else
        EGSC_MODDIR="$MODDIR" sh "$MODDIR/egsc_power.sh" daemon >/dev/null 2>&1 &
    fi
    return 0
}

# 一轮检查（所有检测与修复逻辑都在这里；状态变化才写文件/记日志）
check_once() {
    NEXT_SLEEP=$INTERVAL
    check_fengchi
    check_deepsleep
    check_idle
    # 开机 30 秒内系统可能还在解锁/绑定，先不干预（内建 read 读 /proc/uptime，不 fork cut）
    IFS=' .' read -r _up _upf < /proc/uptime 2>/dev/null
    case "${_up:-}" in ''|*[!0-9]*) _up=999 ;; esac
    [ "$_up" -lt 30 ] && return 0

    # 无论无障碍保护开关状态如何，自动接管服务与耗电采样守护都需要保活
    # （通知 / 前台状态 / 耗电导入 / 耗电日志采样）
    check_auto_service
    check_power_daemon

    if [ ! -f "$ON" ]; then
        [ "$LAST_STATE" = "on" ] && OFF_CHECKED=0
        if [ "$OFF_CHECKED" != "1" ]; then
            remove_ours
            OFF_CHECKED=1
        fi
        FAIL_STREAK=0
        LAST_HEAL=0
        if [ "$LAST_STATE" != "off" ]; then
            write_state off
            LAST_STATE=off
            glog "保护未开启，守护待命"
        fi
        LAST_STATE_TXT=off
        [ "$FIXED_INTERVAL" = "1" ] || NEXT_SLEEP=$OFF_INTERVAL
        return 0
    fi
    OFF_CHECKED=0
    if [ "$LAST_STATE" = "off" ] || [ -z "$LAST_STATE" ]; then
        LAST_STATE=on
        glog "检测到无障碍保护已开启，开始维护"
    fi

    # 快速通道：bound 有效即认为已连接，无需读系统设置，也不调用 pm（正常状态零额外进程开销）
    if bound_ok; then
        if [ "$LAST_STATE_TXT" != "ok" ]; then
            write_state ok
            LAST_STATE_TXT=ok
            glog "无障碍服务已连接"
        fi
        FAIL_STREAK=0
        LAST_HEAL=0
        [ "$FIXED_INTERVAL" = "1" ] || NEXT_SLEEP=$OK_INTERVAL
        return 0
    fi

    # 包未安装：只报状态，不反复操作（bound 失效后才检查，避免正常状态每轮起一次 pm 进程）
    if ! pm path "$PKG" >/dev/null 2>&1; then
        if [ "$LAST_STATE_TXT" != "noapp" ]; then
            write_state noapp
            LAST_STATE_TXT=noapp
        fi
        return 0
    fi

    read_list
    if ! list_has_ours; then
        # 列表缺失：补写，不摘除，避免打断系统正在进行的绑定
        if [ "$LAST_STATE_TXT" != "fix" ]; then
            write_state fix
            LAST_STATE_TXT=fix
            glog "系统列表缺少无障碍服务，补写"
        fi
        compute_rest
        put_ours
        wait_bound 12 || true
        return 0
    fi

    # 列表里有本组件但实际未连接 → 系统显示「此服务出现故障」状态，按退避冷却重绑
    _now=$(date +%s)
    if [ "$FAIL_STREAK" -le 0 ]; then
        _cd=15
    else
        _ns=$FAIL_STREAK
        [ "$_ns" -gt 4 ] && _ns=4
        _cd=$((20 << _ns))
        [ "$_cd" -gt 300 ] && _cd=300
    fi
    if [ "$LAST_HEAL" -gt 0 ] && [ $((_now - LAST_HEAL)) -lt "$_cd" ]; then
        return 0
    fi
    LAST_HEAL=$_now
    if [ "$LAST_STATE_TXT" != "fault" ]; then
        write_state fault
        LAST_STATE_TXT=fault
    fi
    glog "无障碍服务未连接（疑似故障），开始重绑 streak=$FAIL_STREAK"
    if rebind; then
        FAIL_STREAK=0
        LAST_HEAL=0
        write_state ok
        LAST_STATE_TXT=ok
        glog "重绑成功，无障碍服务已恢复连接"
    else
        FAIL_STREAK=$((FAIL_STREAK + 1))
        [ "$FAIL_STREAK" -gt 5 ] && FAIL_STREAK=5
        glog "重绑失败 streak=$FAIL_STREAK"
    fi
}

run_daemon() {
    # 单实例：已有同名守护（EG_C）在跑就直接退出；旧版 sh egsc_guard.sh 进程则替换为新命名进程
    if [ -f "$PIDF" ]; then
        IFS= read -r _old < "$PIDF" 2>/dev/null
        case "$_old" in ''|*[!0-9]*) _old="" ;; esac
        if [ -n "$_old" ] && [ "$_old" != "$$" ] && kill -0 "$_old" 2>/dev/null; then
            IFS= read -r _ocm < "/proc/$_old/comm" 2>/dev/null
            case "$_ocm" in
                EG_C) exit 0 ;;
            esac
            _c=$(tr '\0' ' ' < "/proc/$_old/cmdline" 2>/dev/null)
            case "$_c" in
                *egsc_guard.sh*)
                    kill "$_old" 2>/dev/null
                    sleep 0.2 2>/dev/null || sleep 1
                    ;;
            esac
        fi
    fi
    mkdir -p "$EGSC_DIR" 2>/dev/null
    echo "$$" > "$PIDF" 2>/dev/null
    chmod 644 "$PIDF" 2>/dev/null
    glog "守护启动 pid=$$ interval=${INTERVAL}s"

    LAST_STATE=""
    LAST_STATE_TXT=""
    OFF_CHECKED=0
    FAIL_STREAK=0
    LAST_HEAL=0
    LAST_AUTO_CHECK=0
    LAST_POWER_CHECK=0
    while [ -d "$MODDIR" ]; do
        check_once
        # 风驰等待窗口内每秒检测一次调速器（正常轮询间隔不动）
        if [ -f "$FENGCHI_WAIT" ]; then
            NEXT_SLEEP=1
        fi
        sleep "$NEXT_SLEEP"
    done
    glog "模块目录不存在，守护退出"
}

case "${1:-daemon}" in
    once) check_once ;;
    *) run_daemon ;;
esac
exit 0
