#!/system/bin/sh
# EG_SC 日用静止配置守护（进程别名 EG_F；触摸监听 EG_G）
#
# 功能：
#   - 直接监听 Linux 内核触摸屏（getevent 读取 /dev/input/event*，只认触摸事件）；
#   - 日用配置（applied_profile=daily）下，屏幕连续 2.5 秒没有触摸 → 调用
#     power_switch.sh idle daily 应用「日用静止配置」（只覆盖 min_freqs / max_freqs /
#     cpu_sets / uclamp_min / gpu_freqs 五组节点，按当前日用档位取 idle 配置里对应的
#     那一组参数，walt 与 conservative 共用一套）；
#   - 再次触摸 → 触摸监听（EG_G）立刻发 SIGUSR1 唤醒守护，按进入静止前保存的节点快照
#     直接写回原值（只写 idle 改过的五组节点，毫秒级恢复，不重跑完整调度）；
#     快照缺失或当前档位已经变化时再以当前日用档位完整重应用一次；
#   - 游戏配置（applied_profile=game）、未就绪或页面异常时不进入静止配置；切到游戏时
#     自动清除静止标记。
#
# 用法：
#   sh egsc_idle.sh daemon     常驻守护（默认）
#   sh egsc_idle.sh touchwatch 触摸监听（daemon 以 EG_G 拉起，更新 idle.touch 时间戳）
#   sh egsc_idle.sh ensure     未运行时拉起守护
#   sh egsc_idle.sh stop       停止并（若处于静止）恢复当前日用配置
#
# 可用环境变量：EGSC_IDLE_TIMEOUT_MS（默认 2500）/ EGSC_IDLE_POLL_S（默认 0.2）

PATH="/system/bin:/system/xbin:/vendor/bin:/system/sbin:/sbin:/data/adb/magisk:${PATH}"
export PATH

if [ -n "${EGSC_MODDIR:-}" ]; then
    MODDIR=$EGSC_MODDIR
else
    case "$0" in
        */*) MODDIR=${0%/*} ;;
        *)   MODDIR=$PWD ;;
    esac
fi
SELF="$MODDIR/egsc_idle.sh"
EGSC_DIR=${EGSC_DIR:-/data/adb/EG_SC}
PROC_BIN_DIR="$EGSC_DIR/bin"
PIDF="$EGSC_DIR/idle.pid"
TPIDF="$EGSC_DIR/idle_touch.pid"
GPIDF="$EGSC_DIR/idle_getevent.pid"
FIFO="$EGSC_DIR/.idle_touch.fifo"
TOUCHF="$EGSC_DIR/idle.touch"
ACTF="$EGSC_DIR/idle.active"
SINCEF="$EGSC_DIR/idle.since"
SNAPF="$EGSC_DIR/idle.snap"
MODEF="$MODDIR/mode"
PROFF="$MODDIR/applied_profile"
IDLE_MS=${EGSC_IDLE_TIMEOUT_MS:-2500}
POLL_S=${EGSC_IDLE_POLL_S:-0.2}

mkdir -p "$EGSC_DIR" 2>/dev/null

# 进程别名准备：EG_F / EG_G 指向 sh（与 service.sh 的 EG_A~EG_F 规则一致，触摸监听显示 EG_G）
prepare_proc_names() {
    mkdir -p "$PROC_BIN_DIR" 2>/dev/null || return 1
    _pn_sh=${EGSC_SH:-/system/bin/sh}
    [ -x "$_pn_sh" ] || _pn_sh=$(command -v sh 2>/dev/null)
    [ -n "$_pn_sh" ] && [ -x "$_pn_sh" ] || return 1
    ln -sf "$_pn_sh" "$PROC_BIN_DIR/EG_F" 2>/dev/null
    ln -sf "$_pn_sh" "$PROC_BIN_DIR/EG_G" 2>/dev/null
    case ":$PATH:" in
        *":$PROC_BIN_DIR:"*) ;;
        *) PATH="$PROC_BIN_DIR:$PATH"; export PATH ;;
    esac
    return 0
}

# 用 shell 内建读取 /proc/uptime（与 refresh.touch / 刷新率守护同源），避免 fork date
uptime_ms() {
    IFS=' .' read -r _us _uf _ud < /proc/uptime 2>/dev/null
    _uf=${_uf#0}
    [ -n "$_uf" ] || _uf=0
    case "$_uf" in *[!0-9]*) _uf=0 ;; esac
    case "${_us:-}" in ''|*[!0-9]*) _us=0 ;; esac
    UPTIME_MS=$((_us * 1000 + _uf * 10))
}

# 解析触摸屏设备：/proc/bus/input/devices 中 ABS 位图含 ABS_MT_POSITION_X(53) 的设备
touch_devices() {
    _td_pf=${EGSC_INPUT_DEVICES:-/proc/bus/input/devices}
    [ -r "$_td_pf" ] || return 1
    _td_res=""
    _td_abs=""
    _td_handlers=""

    _td_has_mt_x() {
        _td_hi=""
        _td_lo=""
        for _td_w in $1; do
            _td_hi=$_td_lo
            _td_lo=$_td_w
        done
        if [ -n "$_td_lo" ]; then
            case "$_td_lo" in
                *[!0-9a-fA-F]*) ;;
                *)
                    [ $((0x$_td_lo & 0x20000000000000)) -ne 0 ] && return 0
                    ;;
            esac
        fi
        if [ -n "$_td_hi" ]; then
            case "$_td_hi" in
                *[!0-9a-fA-F]*) ;;
                *)
                    [ $((0x$_td_hi & 0x200000)) -ne 0 ] && return 0
                    ;;
            esac
        fi
        return 1
    }

    _td_flush() {
        [ -n "$_td_abs" ] && [ -n "$_td_handlers" ] || return 0
        if _td_has_mt_x "$_td_abs"; then
            for _td_h in $_td_handlers; do
                case "$_td_h" in
                    event*)
                        case " $_td_res " in
                            *" /dev/input/$_td_h "*) ;;
                            *) _td_res="$_td_res /dev/input/$_td_h" ;;
                        esac
                        ;;
                esac
            done
        fi
        return 0
    }

    while IFS= read -r _td_ln; do
        case "$_td_ln" in
            "")
                _td_flush
                _td_abs=""
                _td_handlers=""
                ;;
            "B: ABS="*) _td_abs=${_td_ln#B: ABS=} ;;
            "H: Handlers="*) _td_handlers=${_td_ln#H: Handlers=} ;;
        esac
    done < "$_td_pf"
    _td_flush
    [ -n "$_td_res" ] || return 1
    echo "$_td_res"
    return 0
}

touch_alive() {
    [ -f "$TPIDF" ] || return 1
    _tp=""
    IFS= read -r _tp < "$TPIDF" 2>/dev/null
    case "$_tp" in ''|*[!0-9]*) return 1 ;; esac
    kill -0 "$_tp" 2>/dev/null
}

start_touchwatch() {
    stop_touchwatch
    rm -f "$TOUCHF" 2>/dev/null
    if prepare_proc_names && command -v EG_G >/dev/null 2>&1; then
        EGSC_SELF="$SELF" EGSC_MODDIR="$MODDIR" EGSC_DIR="$EGSC_DIR" \
            EGSC_GETEVENT="${EGSC_GETEVENT:-}" EG_G -s touchwatch < "$SELF" >/dev/null 2>&1 &
    else
        EGSC_MODDIR="$MODDIR" EGSC_DIR="$EGSC_DIR" EGSC_GETEVENT="${EGSC_GETEVENT:-}" \
            sh "$SELF" touchwatch </dev/null >/dev/null 2>&1 &
    fi
}

stop_touchwatch() {
    if [ -f "$GPIDF" ]; then
        IFS= read -r _gp < "$GPIDF" 2>/dev/null
        case "$_gp" in ''|*[!0-9]*) ;; *) kill "$_gp" 2>/dev/null ;; esac
    fi
    if [ -f "$TPIDF" ]; then
        IFS= read -r _tp < "$TPIDF" 2>/dev/null
        case "$_tp" in ''|*[!0-9]*) ;; *) kill "$_tp" 2>/dev/null ;; esac
    fi
    rm -f "$GPIDF" "$TPIDF" "$FIFO" 2>/dev/null
}

run_touchwatch() {
    mkdir -p "$EGSC_DIR" 2>/dev/null
    _ge=${EGSC_GETEVENT:-getevent}
    command -v "$_ge" >/dev/null 2>&1 || exit 1
    echo $$ > "$TPIDF" 2>/dev/null
    chmod 644 "$TPIDF" 2>/dev/null
    rm -f "$FIFO" 2>/dev/null
    mkfifo "$FIFO" 2>/dev/null || { rm -f "$TPIDF"; exit 1; }
    _tdevs=$(touch_devices 2>/dev/null)
    if [ -n "$_tdevs" ]; then
        "$_ge" $_tdevs > "$FIFO" 2>/dev/null &
    else
        # 拿不到设备能力表时退回全设备监听，事件码白名单仍会过滤非触摸事件
        "$_ge" > "$FIFO" 2>/dev/null &
    fi
    _gp=$!
    echo "$_gp" > "$GPIDF" 2>/dev/null
    _tw_last_ms=0
    while IFS= read -r _ln; do
        # 只认触摸类事件（EV_ABS 坐标/压力/追踪ID、EV_KEY BTN_TOUCH/TOOL_FINGER）
        case "$_ln" in
            *": 0003 0030 "*|*": 0003 0031 "*|*": 0003 0035 "*|*": 0003 0036 "*|*": 0003 0039 "*|*": 0003 003a "*|*": 0003 003A "*|*": 0001 014a "*|*": 0001 014A "*|*": 0001 0145 "*)
                ;;
            *) continue ;;
        esac
        uptime_ms
        if [ "$_tw_last_ms" -gt 0 ] && [ $((UPTIME_MS - _tw_last_ms)) -lt 120 ]; then
            continue
        fi
        _tw_last_ms=$UPTIME_MS
        echo "$UPTIME_MS" > "$TOUCHF" 2>/dev/null
        # 处于静止状态时立刻唤醒守护（SIGUSR1）：中断等待，立即按快照回写原配置
        if [ -f "$ACTF" ]; then
            _tw_dp=""
            [ -f "$PIDF" ] && IFS= read -r _tw_dp < "$PIDF" 2>/dev/null
            case "$_tw_dp" in
                ''|*[!0-9]*) ;;
                *) kill -USR1 "$_tw_dp" 2>/dev/null ;;
            esac
        fi
    done < "$FIFO"
    rm -f "$FIFO" "$TPIDF" "$GPIDF" 2>/dev/null
}

pid_is_idle() {
    _p="$1"
    case "$_p" in ''|*[!0-9]*) return 1 ;; esac
    kill -0 "$_p" 2>/dev/null || return 1
    _cm=""
    IFS= read -r _cm < "/proc/$_p/comm" 2>/dev/null
    case "$_cm" in EG_F) return 0 ;; esac
    _cl=$(tr '\0' ' ' < "/proc/$_p/cmdline" 2>/dev/null)
    case "$_cl" in *egsc_idle.sh*) return 0 ;; esac
    return 1
}

daemon_alive() {
    [ -f "$PIDF" ] || return 1
    _dp=""
    IFS= read -r _dp < "$PIDF" 2>/dev/null
    pid_is_idle "$_dp"
}

# 快速恢复：按进入静止前保存的节点快照直接写回（只写 idle 改过的节点，内建读写在毫秒级）
# 返回 0 已写回并清理静止标记；返回 1 表示快照缺失/档位或配置类型已变，需走完整重应用
fast_restore() {
    [ -f "$ACTF" ] || return 0
    [ -f "$SNAPF" ] || return 1
    _fr_im=""
    [ -f "$EGSC_DIR/idle.mode" ] && IFS= read -r _fr_im < "$EGSC_DIR/idle.mode" 2>/dev/null
    _fr_cm=""
    [ -f "$MODEF" ] && IFS= read -r _fr_cm < "$MODEF" 2>/dev/null
    _fr_pf=""
    [ -f "$PROFF" ] && IFS= read -r _fr_pf < "$PROFF" 2>/dev/null
    [ "$_fr_pf" = "daily" ] && [ -n "$_fr_im" ] && [ "$_fr_im" = "$_fr_cm" ] || return 1
    while IFS=' ' read -r _fr_p _fr_v; do
        case "$_fr_p" in /*) ;; *) continue ;; esac
        [ -n "$_fr_v" ] || continue
        if ! echo "$_fr_v" > "$_fr_p" 2>/dev/null; then
            chmod 666 "$_fr_p" 2>/dev/null
            echo "$_fr_v" > "$_fr_p" 2>/dev/null
        fi
    done < "$SNAPF"
    rm -f "$SNAPF" "$ACTF" "$SINCEF" "$EGSC_DIR/idle.mode" 2>/dev/null
    return 0
}

# 若处于静止状态：优先按快照快速恢复；快照不可用时按当前日用档位完整重应用
restore_if_idle() {
    [ -f "$ACTF" ] || return 0
    fast_restore && return 0
    _rm=""
    [ -f "$EGSC_DIR/idle.mode" ] && IFS= read -r _rm < "$EGSC_DIR/idle.mode" 2>/dev/null
    _rprof=""
    [ -f "$PROFF" ] && IFS= read -r _rprof < "$PROFF" 2>/dev/null
    case "$_rm" in powersave|balance|performance|fast) ;; *) _rm="" ;; esac
    if [ -z "$_rm" ]; then
        IFS= read -r _rm < "$MODEF" 2>/dev/null
        case "$_rm" in powersave|balance|performance|fast) ;; *) _rm="" ;; esac
    fi
    if [ "$_rprof" = "daily" ] && [ -n "$_rm" ] && [ -f "$MODDIR/power_switch.sh" ]; then
        EGSC_FORCE_APPLY=1 EGSC_DIR="$EGSC_DIR" sh "$MODDIR/power_switch.sh" "$_rm" daily >/dev/null 2>&1
    fi
    rm -f "$SNAPF" "$ACTF" "$SINCEF" "$EGSC_DIR/idle.mode" 2>/dev/null
}

cmd_stop() {
    if daemon_alive; then
        _dp=""
        IFS= read -r _dp < "$PIDF" 2>/dev/null
        kill "$_dp" 2>/dev/null
        _n=0
        while [ "$_n" -lt 20 ] && kill -0 "$_dp" 2>/dev/null; do
            sleep 0.1 2>/dev/null || sleep 1
            _n=$((_n + 1))
        done
        kill -0 "$_dp" 2>/dev/null && kill -9 "$_dp" 2>/dev/null
    fi
    stop_touchwatch
    restore_if_idle
    rm -f "$PIDF" "$TOUCHF" "$SINCEF" "$SNAPF" 2>/dev/null
    return 0
}

run_daemon() {
    if daemon_alive; then
        exit 0
    fi
    mkdir -p "$EGSC_DIR" 2>/dev/null
    echo $$ > "$PIDF" 2>/dev/null
    chmod 644 "$PIDF" 2>/dev/null
    trap 'cleanup' 0 1 2 3 15
    trap 'touch_wake=1' USR1
    touch_wake=0
    start_touchwatch
    # 等触摸监听就绪（getevent 可用时很快写出 TPIDF）
    _tw_wait=0
    while [ "$_tw_wait" -lt 5 ] && ! touch_alive; do
        sleep 0.1 2>/dev/null || sleep 1
        _tw_wait=$((_tw_wait + 1))
    done
    uptime_ms
    _start_ms=$UPTIME_MS
    _tw_fail_ms=0
    _last_touch=$_start_ms
    _idle_since=0
    if [ -f "$ACTF" ] && [ -f "$SINCEF" ]; then
        _is=""
        IFS= read -r _is < "$SINCEF" 2>/dev/null
        case "$_is" in ''|*[!0-9]*) _is=$_start_ms ;; esac
        _idle_since=$_is
    fi

    while [ -d "$MODDIR" ]; do
        # 第三方接管：退出守护（trap cleanup 会停止触摸监听并恢复静止前配置）
        if [ -f "$EGSC_DIR/takeover" ]; then
            _tk=""
            IFS= read -r _tk < "$EGSC_DIR/takeover" 2>/dev/null
            [ "$_tk" = "third" ] && exit 0
        fi
        uptime_ms
        _now=$UPTIME_MS
        # 触摸监听必须存活；异常退出时重启并重置计时（监听不可用时不进入静止配置）
        if ! touch_alive; then
            if [ $((_now - _tw_fail_ms)) -ge 5000 ]; then
                _tw_fail_ms=$_now
                start_touchwatch
            fi
            _last_touch=$_now
            sleep "$POLL_S"
            continue
        fi
        if [ -f "$TOUCHF" ]; then
            _raw=""
            IFS= read -r _raw < "$TOUCHF" 2>/dev/null
            case "$_raw" in
                ''|*[!0-9]*) ;;
                *)
                    if [ "$_raw" -le "$_now" ] && [ "$_raw" -ge $((_now - 600000)) ]; then
                        [ "$_raw" -gt "$_last_touch" ] && _last_touch=$_raw
                    fi
                    ;;
            esac
        fi

        _prof=""
        [ -f "$PROFF" ] && IFS= read -r _prof < "$PROFF" 2>/dev/null
        _mode=""
        [ -f "$MODEF" ] && IFS= read -r _mode < "$MODEF" 2>/dev/null
        _valid=0
        case "$_mode" in powersave|balance|performance|fast) _valid=1 ;; esac

        if [ "$_prof" = "daily" ] && [ "$_valid" = "1" ]; then
            if [ -f "$ACTF" ]; then
                if [ "$_idle_since" -le 0 ]; then
                    _idle_since=$_now
                    echo "$_now" > "$SINCEF" 2>/dev/null
                fi
                if [ "$_last_touch" -gt "$_idle_since" ]; then
                    # 有新的触摸：先按快照快速写回五组节点；快照缺失或档位已变再重读当前配置处理
                    if ! fast_restore; then
                        _fm=""
                        [ -f "$MODEF" ] && IFS= read -r _fm < "$MODEF" 2>/dev/null
                        _fp=""
                        [ -f "$PROFF" ] && IFS= read -r _fp < "$PROFF" 2>/dev/null
                        case "$_fm" in powersave|balance|performance|fast) _fv=1 ;; *) _fv=0 ;; esac
                        # 避免与 App 正在切换的配置竞争：仅当仍是 daily 且档位有效才完整重应用
                        if [ "$_fp" = "daily" ] && [ "$_fv" = "1" ]; then
                            EGSC_FORCE_APPLY=1 EGSC_DIR="$EGSC_DIR" \
                                sh "$MODDIR/power_switch.sh" "$_fm" daily >/dev/null 2>&1
                        fi
                        rm -f "$SNAPF" "$ACTF" "$SINCEF" "$EGSC_DIR/idle.mode" 2>/dev/null
                    fi
                    _idle_since=0
                fi
            else
                _idle_since=0
                if [ $((_now - _last_touch)) -ge "$IDLE_MS" ] && [ -f "$MODDIR/power_switch.sh" ]; then
                    _res=$(EGSC_DIR="$EGSC_DIR" sh "$MODDIR/power_switch.sh" idle daily 2>/dev/null)
                    case "$_res" in
                        *"RESULT mode=idle"*)
                            # 以进入前最后一次触摸时间作为分界：应用期间或之后的新触摸都会触发恢复
                            _idle_since=$_last_touch
                            echo "$_last_touch" > "$SINCEF" 2>/dev/null
                            chmod 644 "$SINCEF" 2>/dev/null
                            ;;
                    esac
                fi
            fi
        else
            # 游戏配置 / 未就绪：不进入静止配置，清掉残留静止标记
            if [ -f "$ACTF" ]; then
                rm -f "$SNAPF" "$ACTF" "$SINCEF" "$EGSC_DIR/idle.mode" 2>/dev/null
            fi
            _idle_since=0
        fi
        # 可被 SIGUSR1（触摸监听唤醒）中断的等待：后台 sleep + wait，收到信号立即进入下一轮。
        # 静止态用 0.5s 兜底轮询（触摸时监听立刻发 USR1 唤醒），非静止用 POLL_S 精细判断进入时机
        if [ -f "$ACTF" ]; then _slp_s=0.5; else _slp_s=$POLL_S; fi
        sleep "$_slp_s" &
        _slp=$!
        wait "$_slp" 2>/dev/null
        kill "$_slp" 2>/dev/null
    done
}

cleanup() {
    stop_touchwatch
    restore_if_idle
    rm -f "$PIDF" "$TOUCHF" "$SINCEF" "$SNAPF" 2>/dev/null
    exit 0
}

ensure_daemon() {
    if [ -f "$EGSC_DIR/takeover" ]; then
        _tk=""
        IFS= read -r _tk < "$EGSC_DIR/takeover" 2>/dev/null
        [ "$_tk" = "third" ] && return 0
    fi
    daemon_alive && return 0
    mkdir -p "$EGSC_DIR" 2>/dev/null
    if prepare_proc_names && command -v EG_F >/dev/null 2>&1; then
        EGSC_SELF="$SELF" EGSC_MODDIR="$MODDIR" EGSC_DIR="$EGSC_DIR" \
            EGSC_GETEVENT="${EGSC_GETEVENT:-}" EG_F -s daemon < "$SELF" >/dev/null 2>&1 &
    else
        EGSC_MODDIR="$MODDIR" EGSC_DIR="$EGSC_DIR" EGSC_GETEVENT="${EGSC_GETEVENT:-}" \
            sh "$SELF" daemon </dev/null >/dev/null 2>&1 &
    fi
    return 0
}

case "${1:-daemon}" in
    daemon) run_daemon ;;
    touchwatch) run_touchwatch ;;
    ensure|start) ensure_daemon ;;
    stop) cmd_stop ;;
    *)
        echo "usage: $0 daemon|touchwatch|ensure|stop"
        exit 2
        ;;
esac
exit 0
