#!/system/bin/sh
# EG_SC 耗电统计采样守护（进程别名 EG_D，开机由 service.sh 拉起、与 App 状态无关）
#
# 参考 Kin 守护采样 + Scene 采样节奏：不依赖 App 前台/进程，每 1 秒轻量监视前台与亮屏，
# 稳态每 3 秒、前台/亮屏变化时 1 秒内立即写入一行，追加到 /data/adb/EG_SC/power-YYYYMMDD.log，
# 按天轮转保留 7 天；日志保持 9 列格式不变（向后兼容旧版 App）：
#   ts_sec,pkg,game,level,raw_ma,volt_mv,temp_dc,charging,screen
#   - ts_sec 永远是秒级时间戳（绝不改成毫秒）；同一秒最多写一行
#   - raw_ma 为单芯原始电流绝对值（mA），双电芯倍率由 App 统计时按当前开关动态换算
#   - pkg/game 优先取 App 写入的 power_fg.state（真实前台，含本 App），
#     兼容旧版 App 的 foreground.state（本 App 在前台时是上一个真实应用）
#   - 文件超过 15s 未刷新则回退 dumpsys（window focus + topResumedActivity 多格式）与
#     cpuset top-app 兜底；非应用窗口（systemui/输入法等）沿用上一个真实应用
# App 打开耗电页或常驻服务运行时增量读取该文件导入统计库，App 没开期间采样不会中断。
#
# 子命令：daemon（默认，常驻采样） / once（采样一次后退出，调试用）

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
EGSC_DIR=${EGSC_DIR:-/data/adb/EG_SC}
PIDF="$EGSC_DIR/power.pid"
UNITF="$EGSC_DIR/power.unit"
SIGNF="$EGSC_DIR/power.sign"
INTERVAL=${EGSC_POWER_INTERVAL:-3}
FG_TTL_MS=${EGSC_POWER_FG_TTL_MS:-15000}

mkdir -p "$EGSC_DIR" 2>/dev/null

# 读取单个 sysfs 数值到 NUM；失败返回非 0
read_num() {
    NUM=""
    [ -r "$1" ] || return 1
    IFS= read -r NUM < "$1" 2>/dev/null
    case "$NUM" in ''|*[!0-9-]*) NUM=""; return 1 ;; esac
    return 0
}

# 读取 /proc/uptime（秒），用于状态切换后的瞬态过滤（不 fork）
uptime_s() {
    UP_S=0
    [ -r /proc/uptime ] || return 0
    _up=""
    IFS=' .' read -r _up _uf _ur < /proc/uptime 2>/dev/null
    case "$_up" in ''|*[!0-9]*) _up=0 ;; esac
    UP_S=$_up
}

# 非应用窗口包名（通知栏/状态栏/系统弹窗/键盘等）：不作为前台应用，沿用上一个真实应用
is_window_pkg() {
    case "${1:-}" in
        android|com.android.systemui|com.oplus.systemui|com.coloros.systemui|com.android.intentresolver) return 0 ;;
    esac
    return 1
}

# 兜底解析结果写入 P/G（为空则沿用上一个真实应用；包名变化时重新查游戏列表）
_fg_from_pkg() {
    if [ -n "${_fpkg:-}" ]; then
        P=$_fpkg
        if [ "$P" = "${_pg_pkg:-}" ]; then
            G=${_pg_game:-0}
        else
            G=0
            for _gf in "$EGSC_DIR/games.list" "$EGSC_DIR/refresh.games"; do
                [ -f "$_gf" ] && grep -qxF -- "$P" "$_gf" 2>/dev/null && { G=1; break; }
            done
        fi
        _pg_pkg=$P
        _pg_game=$G
    elif [ -n "${_pg_pkg:-}" ] && [ "$_pg_pkg" != "unknown" ]; then
        P=$_pg_pkg
        G=${_pg_game:-0}
    fi
}

# 读取 App 写入的前台状态：<wallMs> <pkg> <game>
# 优先 power_fg.state（新版 App 写真实前台，含本 App），回退 foreground.state（旧版 App）
# 熄屏（$1 != 1）不做处理：熄屏样本不计入应用排行，统一记 unknown（灰色待机段），
# 省掉熄屏期间的无用开销。
read_fg_pkg() {
    P="unknown"
    G=0
    [ "${1:-1}" = "1" ] || return 0
    # 依次尝试：测试/外部指定文件 → App 私有文件（Java 同步写，最新）
    # → /data/user/0 别名（与 /data/data 同一目录）→ 模块目录同步副本（root 异步写，兜底）
    for _ff in "${EGSC_FG_FILE:-}" \
               /data/data/com.egsc.scheduler/files/power_fg.state \
               /data/user/0/com.egsc.scheduler/files/power_fg.state \
               /data/data/com.egsc.scheduler/files/foreground.state \
               /data/user/0/com.egsc.scheduler/files/foreground.state \
               "$EGSC_DIR/power_fg.state" \
               "$EGSC_DIR/foreground.state"; do
        [ -n "$_ff" ] && [ -r "$_ff" ] || continue
        _fts=""
        _fp=""
        _fg=""
        IFS=' ' read -r _fts _fp _fg < "$_ff" 2>/dev/null
        case "$_fts" in ''|*[!0-9]*) continue ;; esac
        case "$_fp" in ''|*[!A-Za-z0-9_.]*) continue ;; esac
        _nowms=$((${_ts:-0} * 1000))
        _age=$((_nowms - _fts))
        if [ "$_age" -ge -3000 ] && [ "$_age" -le "$FG_TTL_MS" ]; then
            if is_window_pkg "$_fp"; then
                # 系统窗口（通知栏/锁屏等）不作为应用计时；显式记 unknown 防止误算给上一个应用
                P="unknown"
                G=0
            else
                P=$_fp
                case "$_fg" in 1) G=1 ;; *) G=0 ;; esac
                if [ "$P" != "unknown" ]; then
                    _pg_pkg=$P
                    _pg_game=$G
                fi
            fi
            return 0
        fi
    done
    # 状态文件缺失/过期：dumpsys（window focus + topResumedActivity 多格式）与 cpuset 兜底；
    # 3 秒内复用兜底结果，避免 1 秒 tick 频繁起进程
    uptime_s
    if [ "${_fg_fb_at:-0}" -gt 0 ] && [ $((UP_S - ${_fg_fb_at:-0})) -lt 3 ]; then
        _fpkg=${_fg_fb_pkg:-}
        if [ -z "$_fpkg" ] && [ "${_fg_fb_win:-0}" = "1" ]; then
            P="unknown"
            G=0
        else
            _fg_from_pkg
        fi
        return 0
    fi
    _fg_fb_at=$UP_S
    _saw_win=0
    _all=$( (dumpsys window 2>/dev/null | grep -E 'mCurrentFocus|mFocusedApp'; \
             dumpsys activity activities 2>/dev/null | grep -E 'topResumedActivity=|mResumedActivity:') 2>/dev/null \
            | sed -nE 's/.*[^A-Za-z0-9_.]([A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+)\/[A-Za-z0-9_.$]+.*/\1/p')
    _raw=""
    for _cand in $_all; do
        if is_window_pkg "$_cand"; then
            _saw_win=1
            continue
        fi
        _raw=$_cand
        break
    done
    case "$_raw" in ''|*[!A-Za-z0-9_.]*) _raw="" ;; esac
    if [ -z "$_raw" ] && [ "${_saw_win:-0}" = "0" ]; then
        # cpuset top-app 直读（参考 Kin ForegroundDetector）：取 cmdline 带包名的最后一个进程
        _cand=$(for _p in $(cat /dev/cpuset/top-app/tasks 2>/dev/null); do
            _c=$(tr '\0' ' ' < "/proc/$_p/cmdline" 2>/dev/null | awk '{print $1}')
            case "$_c" in *.*) printf '%s\n' "${_c%%:*}" ;; esac
        done | tail -n 1)
        case "$_cand" in ''|*[!A-Za-z0-9_.]*) _cand="" ;; esac
        if [ -n "$_cand" ]; then
            if is_window_pkg "$_cand"; then
                _saw_win=1
            else
                _raw=$_cand
            fi
        fi
    fi
    _fg_fb_pkg=$_raw
    _fg_fb_win=$_saw_win
    if [ -n "$_raw" ]; then
        _fpkg=$_raw
        _fg_from_pkg
    elif [ "$_saw_win" = "1" ]; then
        P="unknown"
        G=0
    else
        # 探测命令失败：沿用上一个真实应用，避免把这段时间记成 unknown
        _fpkg=""
        _fg_from_pkg
    fi
    return 0
}

# 亮屏判断（独立函数：1 秒 tick 与采样共用）
read_screen() {
    _screen=""
    if [ -r /sys/class/graphics/fb0/blank ]; then
        _fbv=""
        IFS= read -r _fbv < /sys/class/graphics/fb0/blank 2>/dev/null
        case "$_fbv" in
            0) _screen=1 ;;
            1|2|3|4) _screen=0 ;;
        esac
    fi
    if [ "$_screen" != "1" ]; then
        for _p in \
            /sys/class/backlight/*/brightness \
            /sys/class/backlight/*/actual_brightness \
            /sys/class/leds/lcd-backlight/brightness \
            /sys/class/leds/lcd_backlight/brightness; do
            if read_num "$_p"; then
                if [ "$NUM" -gt 0 ]; then _screen=1; break; else _screen=0; fi
            fi
        done
    fi
    [ -n "$_screen" ] || _screen=1
}

sample_once() {
    # 一次 fork 同时取 unix 秒与本地日期
    _dt=$(date '+%s %Y%m%d' 2>/dev/null)
    _ts=${_dt%% *}
    _day=${_dt#* }
    case "$_ts" in ''|*[!0-9]*) _ts="" ;; esac
    case "$_day" in ''|*[!0-9]*) _day="" ;; esac
    if [ -z "$_ts" ] || [ -z "$_day" ]; then
        _ns=$(cat /proc/uptime 2>/dev/null | cut -d. -f1)
        case "$_ns" in ''|*[!0-9]*) _ns=0 ;; esac
        _ts=$_ns
        _day=19700101
    fi

    # 电量
    _level=""
    for _p in \
        /sys/class/power_supply/battery/capacity \
        /sys/class/power_supply/bms/capacity \
        /sys/devices/platform/soc/soc:oplus,mms_gauge/oplus_mms/gauge/battery/capacity; do
        if read_num "$_p"; then
            [ "$NUM" -ge 0 ] && [ "$NUM" -le 100 ] && { _level=$NUM; break; }
        fi
    done

    # 单芯原始电流（取绝对值；单位判定见下方「电流单位稳定判定」，不与单次幅值硬绑定）
    _rawc=""
    for _p in \
        /sys/class/power_supply/battery/current_now \
        /sys/class/power_supply/battery/current_avg \
        /sys/class/power_supply/bms/current_now \
        /sys/class/power_supply/bms/current_avg \
        /sys/devices/platform/soc/soc:oplus,mms_gauge/oplus_mms/gauge/battery/current_now \
        /sys/class/power_supply/battery/input_current_now; do
        [ -r "$_p" ] || continue
        IFS= read -r _raw < "$_p" 2>/dev/null
        case "$_raw" in ''|*[!0-9.-]*) continue ;; esac
        _int=${_raw%%.*}
        case "$_int" in ''|'-'|*[!0-9-]*) continue ;; esac
        [ "$_int" = "0" ] && continue
        _rawc=$_int
        break
    done
    _rawma=0

    # 电压（mV）：>100000 视为 µV
    _volt=0
    for _p in \
        /sys/class/power_supply/battery/voltage_now \
        /sys/class/power_supply/bms/voltage_now \
        /sys/devices/platform/soc/soc:oplus,mms_gauge/oplus_mms/gauge/battery/voltage_now; do
        if read_num "$_p"; then
            [ "$NUM" -gt 0 ] || continue
            if [ "$NUM" -gt 100000 ]; then
                _volt=$((NUM / 1000))
            else
                _volt=$NUM
            fi
            break
        fi
    done

    # 温度（0.1℃）
    _temp=""
    for _p in \
        /sys/class/power_supply/battery/temp \
        /sys/class/power_supply/bms/temp \
        /sys/devices/platform/soc/soc:oplus,mms_gauge/oplus_mms/gauge/battery/temp; do
        if read_num "$_p"; then
            _temp=$NUM
            break
        fi
    done

    # 电流方向约定（参考 BatteryRecorder 的电流校准）：1=充电为正/放电为负（Android 默认），
    # -1=设备方向相反（稳态下会自动校准并写入 power.sign）
    _signn=1
    [ -r "$SIGNF" ] && IFS= read -r _signn < "$SIGNF" 2>/dev/null
    case "$_signn" in -1) ;; *) _signn=1 ;; esac

    # 充电状态：优先 status 节点；"Not charging"（插电但充电保护停止）交给电流方向判定，
    # 读不到 status 时同样按电流符号兜底（Android 约定放电为负、充电为正）
    _chg=""
    for _p in /sys/class/power_supply/battery/status /sys/class/power_supply/bms/status; do
        [ -r "$_p" ] || continue
        _st=""
        IFS= read -r _st < "$_p" 2>/dev/null
        case "$_st" in
            *[Nn]ot*charging*|*[Nn]ot*Charging*) _chg=""; break ;;
            *[Dd]ischarging*) _chg=0; break ;;
            *[Cc]harging*|*[Ff]ull*) _chg=1; break ;;
        esac
    done
    if [ -z "$_chg" ]; then
        case "$_rawc" in
            -*) [ "$_signn" = "-1" ] && _chg=1 || _chg=0 ;;
            *)  [ "$_signn" = "-1" ] && _chg=0 || _chg=1 ;;
        esac
    fi

    # 状态切换瞬态过滤（参考 BatteryRecorder）：状态切换（插电/拔电）后 2 秒内，
    # 电流方向与电池状态矛盾的样本直接丢弃——避免插拔电瞬间的瞬态被误判成一次
    # 充放电切换（会截断会话、在统计里产生充电碎片或错误的放电记录）。
    # 稳态下若方向持续与约定相反，自动翻转约定并持久化（兼容电流符号相反的设备）。
    _skip_sample=0
    if [ -n "$_rawc" ]; then
        _sgn=1
        case "$_rawc" in -*) _sgn=-1 ;; esac
        _exp=1
        [ "$_chg" = "1" ] || _exp=-1
        [ "$_signn" = "-1" ] && _exp=$((-_exp))
        uptime_s
        if [ "$_last_chg" != "$_chg" ]; then
            _last_chg=$_chg
            _chg_chg_s=$UP_S
        fi
        _since=$((UP_S - ${_chg_chg_s:-0}))
        # 采样间隔 3s：切换后 5s 内（覆盖紧随其后的 1~2 个样本）做方向一致性校验；
        # 稳态 8s 后仍持续相反则判定为设备电流方向约定相反，翻转并持久化
        if [ "$_since" -lt 5 ]; then
            [ "$_sgn" = "$_exp" ] || _skip_sample=1
        elif [ "$_since" -ge 8 ] && [ "$_sgn" != "$_exp" ]; then
            if [ "$_signn" = "1" ]; then _signn=-1; else _signn=1; fi
            printf '%s\n' "$_signn" > "$SIGNF.tmp" 2>/dev/null \
                && mv -f "$SIGNF.tmp" "$SIGNF" 2>/dev/null
            chmod 644 "$SIGNF" 2>/dev/null
        fi
    fi
    if [ "$_skip_sample" = "1" ]; then
        return 1
    fi

    # 同一秒最多写一行（保证秒级时间戳唯一，旧 App 导入时不会重复/跳行）
    if [ "$_ts" = "${_last_written_ts:-}" ]; then
        return 1
    fi

    # 亮屏判断：优先 fb0 blank（0=亮屏），再看背光亮度（任意背光节点 >0 视为亮屏）；
    # 都没有时默认亮屏（避免统计全落进待机）
    read_screen

    # 电流单位稳定判定（参考 Scene 电流单位机制）：设备固定上报 µA 或 mA；
    # 逐样本按幅值猜测会在待机小电流跨过 20mA 阈值时 1000 倍跳变，判定后缓存到 power.unit：
    #   ua = µA / ma = mA；>=20000 必为 µA；亮屏/充电时真实电流 >20mA，<20000 必为 mA；
    #   熄屏未充电且 <20000 难以分辨（待机 5~20mA 可能是 µA），先用 µA 显示但不写缓存，待遇到确定样本再固化。
    #   µA 时按 0.1mA 精度输出（避免低电流被截成 0）。
    if [ -n "$_rawc" ]; then
        _abs=${_rawc#-}
        case "$_abs" in ''|*[!0-9]*) _abs=0 ;; esac
        if [ "$_abs" -gt 0 ]; then
            _cu=""
            [ -r "$UNITF" ] && IFS= read -r _cu < "$UNITF" 2>/dev/null
            case "$_cu" in ua|ma) ;; *) _cu="" ;; esac
            _cufix=0
            if [ "$_abs" -ge 20000 ]; then
                _cu=ua
                _cufix=1
            elif [ -z "$_cu" ]; then
                if [ "$_screen" = "1" ] || [ "$_chg" = "1" ]; then
                    _cu=ma
                    _cufix=1
                else
                    _cu=ua
                fi
            fi
            if [ "$_cu" = "ua" ]; then
                _t=$((_abs / 100))
                _rawma="$((_t / 10)).$((_t % 10))"
            else
                _rawma=$_abs
            fi
            if [ "$_cufix" = "1" ]; then
                _usal=""
                [ -r "$UNITF" ] && IFS= read -r _usal < "$UNITF" 2>/dev/null
                if [ "$_cu" != "$_usal" ]; then
                    printf '%s\n' "$_cu" > "$UNITF.tmp" 2>/dev/null \
                        && mv -f "$UNITF.tmp" "$UNITF" 2>/dev/null
                    chmod 644 "$UNITF" 2>/dev/null
                fi
            fi
        fi
    fi

    read_fg_pkg "$_screen"
    _line="${_ts},${P},${G},${_level:-},${_rawma},${_volt},${_temp},${_chg},${_screen}"
    _file="$EGSC_DIR/power-${_day}.log"
    if [ "$_day" != "${_last_day:-}" ]; then
        _last_day=$_day
        [ -f "$_file" ] || { : > "$_file" 2>/dev/null; }
        chmod 644 "$_file" 2>/dev/null
        # 只保留最近 7 天（与 App 统计库保留策略一致）
        find "$EGSC_DIR" -maxdepth 1 -name 'power-*.log' -mtime +7 -exec rm -f {} \; 2>/dev/null
    fi
    echo "$_line" >> "$_file" 2>/dev/null
    _last_written_ts=$_ts
    uptime_s
    UP_NOW=$UP_S
    return 0
}

run_daemon() {
    # 单实例：已有同名 EG_D 在跑直接退出；旧版 sh egsc_power.sh 进程替换
    if [ -f "$PIDF" ]; then
        IFS= read -r _old < "$PIDF" 2>/dev/null
        case "$_old" in ''|*[!0-9]*) _old="" ;; esac
        if [ -n "$_old" ] && [ "$_old" != "$$" ] && kill -0 "$_old" 2>/dev/null; then
            IFS= read -r _cm < "/proc/$_old/comm" 2>/dev/null
            if [ "$_cm" = "EG_D" ]; then exit 0; fi
            _c=$(tr '\0' ' ' < "/proc/$_old/cmdline" 2>/dev/null)
            case "$_c" in
                *egsc_power.sh*)
                    kill "$_old" 2>/dev/null
                    sleep 0.2 2>/dev/null || sleep 1
                    ;;
            esac
        fi
    fi
    echo $$ > "$PIDF" 2>/dev/null
    chmod 644 "$PIDF" 2>/dev/null
    trap 'rm -f "$PIDF" 2>/dev/null; exit 0' TERM INT HUP
    _last_day=""
    _pg_pkg=""
    _pg_game=0
    _last_chg=""
    _chg_chg_s=0
    _last_written_ts=""
    _last_pkg=""
    _last_scr=""
    _last_wall=0
    _fg_fb_at=0
    _fg_fb_pkg=""
    while [ -d "$MODDIR" ]; do
        # 1 秒轻量监视：只读前台状态文件与亮屏；稳态每 INTERVAL 秒写一行，
        # 前台/亮屏变化时 1 秒内立即补采一行（时长由 App 按「上一行」归属）
        _now=$(date '+%s %Y%m%d' 2>/dev/null)
        _ts=${_now%% *}
        case "$_ts" in ''|*[!0-9]*) _ts=0 ;; esac
        read_screen
        _scr_t=$_screen
        read_fg_pkg "$_scr_t"
        _pkg_t=$P
        uptime_s
        _due=0
        if [ "${_last_wall:-0}" = "0" ]; then
            _due=1
        elif [ "$_pkg_t" != "${_last_pkg:-}" ] || [ "$_scr_t" != "${_last_scr:-}" ]; then
            [ $((UP_S - _last_wall)) -ge 1 ] && _due=1
        elif [ $((UP_S - _last_wall)) -ge "$INTERVAL" ]; then
            _due=1
        fi
        if [ "$_due" = "1" ]; then
            if sample_once; then
                _last_pkg=$P
                _last_scr=$_screen
                _last_wall=${UP_NOW:-$UP_S}
            fi
        fi
        sleep 1
    done
    rm -f "$PIDF" 2>/dev/null
}

case "${1:-daemon}" in
    once) sample_once ;;
    daemon|*) run_daemon ;;
esac
