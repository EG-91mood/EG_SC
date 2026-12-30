#!/system/bin/sh
# EG_SC 通用工具库（mksh 兼容）
#
# 设计要点：
#   1) 所有配置数组都用「纯字符串解析」取值（pick_val），不再 eval 构造数组，
#      避免 Android 自带 mksh 对 eval/数组连写报语法错误，导致 set_speed / set_cpu 静默失效；
#   2) 每次写节点都通过 sys_write 累计写入/跳过/失败数，执行器把统计写进 RESULT 行；
#      运行日志已按用户要求移除，dbg 保留为空实现（不写盘、不 fork date）。

dbg() {
    :
}

SYS_FAIL=0
SYS_WRITE=0
SYS_SAME=0

# 通用 sysfs 写入（配置精简：写前先读当前值，相同则跳过不写）
#   $1=值 $2=路径 $3=权限（可空）
# 读不到节点（不存在 / EBUSY 等）时按旧逻辑盲写，写结果仍决定成败；
# 读到为空但目标非空也算不同，正常写入。
# 数值节点可能回显 "5.00"（如 uclamp.min）而配置写 "5"，比较前去掉纯零小数部分。
sys_write() {
    _sw_want=$1
    _sw_path=$2
    _sw_cur=""
    if [ -r "$_sw_path" ]; then
        IFS= read -r _sw_cur < "$_sw_path" 2>/dev/null
        # sysfs 常常没有行尾换行，read 返回非 0 但值已读入，这里不判返回值
        case "$_sw_cur" in
            *.*)
                _sw_frac=${_sw_cur#*.}
                case "$_sw_frac" in
                    *[!0]*) ;;
                    *) _sw_cur=${_sw_cur%%.*} ;;
                esac
                ;;
        esac
        if [ "$_sw_cur" = "$_sw_want" ]; then
            SYS_SAME=$((SYS_SAME + 1))
            # 相同节点直接跳过不写；默认不逐条记 SAME（只计数进 DONE 的 same=），
            # 避免运行日志被「看起来像重复写入」的跳过记录刷屏；排查时设 EGSC_VERBOSE=1 输出
            [ "$EGSC_QUIET" = "1" ] || [ "$EGSC_VERBOSE" != "1" ] || dbg "SAME $_sw_path = $_sw_want"
            return 0
        fi
    fi
    [ -n "$3" ] && chmod "$3" "$_sw_path" 2>/dev/null
    if echo "$_sw_want" > "$_sw_path" 2>/dev/null; then
        SYS_WRITE=$((SYS_WRITE + 1))
        # EGSC_QUIET=1（周期漂移修复）时不逐条记录成功，避免刷屏日志
        [ "$EGSC_QUIET" = "1" ] || dbg "OK   $_sw_path = $_sw_want"
    else
        SYS_FAIL=$((SYS_FAIL + 1))
        dbg "FAIL $_sw_path = $_sw_want"
    fi
}

# 从配置字符串中按当前模式 $mode 取第 N 个值，结果写入全局 $_val。
# 支持：
#   "freq=(a b c d)"                  -> 取 a/b/c/d
#   "group=('0-2' '0-2' '0-3' '0-3')" -> 取对应位置（去引号/括号）
#   "core=6 freq=(0 0 1 1)"           -> 取 freq 部分
#   "grp=top-app freq=(5 5 50 10)"    -> 取 freq 部分
pick_val() {
    case "$1" in
        *freq=*) _r=${1#*freq=} ;;
        *=*)     _r=${1#*=} ;;
        *)       _r=$1 ;;
    esac
    # 纯 shell 内建解析（不 fork echo/tr）：去外层括号 → 空格分词 → 取当前模式位置 → 去单引号
    case "$_r" in
        \(*\)) _r=${_r#?}; _r=${_r%?} ;;
    esac
    set -- $_r
    case $mode in
        0) _val=${1-} ;;
        1) _val=${2-} ;;
        2) _val=${3-} ;;
        3) _val=${4-} ;;
        *) _val="" ;;
    esac
    case "$_val" in
        \'*\') _val=${_val#?}; _val=${_val%?} ;;
    esac
}

# ---------- CPU 频率 / 调速器 ----------
set_speed() {
    for counter in ${counters[@]}; do
        _sp_pn=${policy_num[$counter]}
        _sp_dir="$policys_path/policy${_sp_pn}"
        _sp_max="$_sp_dir/scaling_max_freq"
        # 开机初期或大核刚被关闭时，该 cluster 的 policy 目录可能还不存在：
        # 先临时拉起该 cluster 的首个核心，确保超大核频率下限/上限能写入；
        # 配置要求关闭的核心由 set_cores 0 在写完后统一关闭。
        if [ ! -e "$_sp_max" ]; then
            _sp_up="/sys/devices/system/cpu/cpu${_sp_pn}/online"
            [ -w "$_sp_up" ] && echo 1 > "$_sp_up" 2>/dev/null
            _sp_wait=0
            while [ ! -e "$_sp_max" ] && [ "$_sp_wait" -lt 5 ]; do
                sleep 0.1 2>/dev/null || break
                _sp_wait=$((_sp_wait + 1))
            done
        fi
        pick_val "${min_freqs[$counter]}"
        sys_write "$_val" "$_sp_dir/scaling_min_freq" 666

        pick_val "${max_freqs[$counter]}"
        sys_write "$_val" "$_sp_dir/scaling_max_freq" 666

        pick_val "${cpu_govers[$counter]}"
        sys_write "$_val" "$_sp_dir/scaling_governor" 666
    done
}

# ---------- cpuset 核心分组 ----------
set_cpu() {
    counter=0
    for tmp in "${cpu_sets[@]}"; do
        pick_val "$tmp"
        sys_write "$_val" "/dev/cpuset/${cpu_groups[$counter]}/cpus" 666
        counter=$((counter + 1))
    done
}

# ---------- GPU ----------
# 配置项与 max_freqs 风格一致："freq=(m0 m1 m2 m3)"
#   m0=powersave  m1=balance  m2=performance  m3=fast
# 空数组表示该节点不接管，保持系统默认。
set_gpu() {
    GPU_CLK=${GPU_CLK:-/sys/class/kgsl/kgsl-3d0/max_clock_mhz}
    GPU_MIN_CLK=${GPU_MIN_CLK:-/sys/class/kgsl/kgsl-3d0/min_clock_mhz}
    GPU_GOV=${GPU_GOV:-/sys/class/kgsl/kgsl-3d0/devfreq/governor}
    GPU_PWRLVL=${GPU_PWRLVL:-/sys/devices/platform/soc/3d00000.qcom,kgsl-3d0/kgsl/kgsl-3d0/max_pwrlevel}

    for tmp in "${gpu_pwrlevels[@]}"; do
        pick_val "$tmp"
        sys_write "$_val" "$GPU_PWRLVL" 666
    done
    for tmp in "${gpu_freqs[@]}"; do
        pick_val "$tmp"
        sys_write "$_val" "$GPU_CLK" 666
    done
    for tmp in "${gpu_min_freqs[@]}"; do
        pick_val "$tmp"
        sys_write "$_val" "$GPU_MIN_CLK" 666
    done
    for tmp in "${gpu_govers[@]}"; do
        pick_val "$tmp"
        sys_write "$_val" "$GPU_GOV" 666
    done
    # GPU Boost 开关：配置项 gpu_boost=("freq=(m0 m1 m2 m3)")，0=禁止（日用）1=放开（游戏）
    # 禁止时写 dcvs_boost=0 并把 min_pwrlevel 锁到最低频档；放开时还原并交还系统。
    for tmp in "${gpu_boost[@]}"; do
        pick_val "$tmp"
        case "$_val" in
            0|1)
                mkdir -p "$EGSC_DIR" 2>/dev/null
                _cur_boost=$(cat "$EGSC_DIR/gpu_boost.current" 2>/dev/null | tr -d ' \r\n')
                if [ "$_cur_boost" = "$_val" ]; then
                    # 配置精简：与上次已生效值相同则不重复写 GPU Boost 节点（漂移由周期 keep 修复）
                    SYS_SAME=$((SYS_SAME + 1))
                    [ "$EGSC_QUIET" = "1" ] || [ "$EGSC_VERBOSE" != "1" ] || dbg "SAME gpu_boost = $_val"
                else
                    SYS_WRITE=$((SYS_WRITE + 1))
                    echo "$_val" > "$EGSC_DIR/gpu_boost.current" 2>/dev/null
                    [ -n "$MODDIR" ] && [ -f "$MODDIR/egsc_gpuboost.sh" ] && \
                        sh "$MODDIR/egsc_gpuboost.sh" cfg "$_val" >/dev/null 2>&1
                fi
                ;;
        esac
    done
}

# ---------- CPU 核心开关 ----------
# 配置格式："core=<核心号> freq=(m0 m1 m2 m3)"，1=在线 0=离线
# set_cores 1：只拉起配置为在线的核心（先建好 policy 再写频率）
# set_cores 0：只关闭配置为离线的核心（写完频率后再关，避免超大核 max 漏写）
# 无参数：全部写入（兼容旧调用）
set_cores() {
    CPU_ONLINE_TPL=${CPU_ONLINE_TPL:-/sys/devices/system/cpu/cpu}
    for tmp in "${cpu_online[@]}"; do
        _c=${tmp%% *}
        _c=${_c#core=}
        _c=${_c%%;*}
        [ "$_c" = "0" ] && continue
        pick_val "$tmp"
        case "${1:-all}" in
            1) [ "$_val" = "1" ] || continue ;;
            0) [ "$_val" = "0" ] || continue ;;
        esac
        sys_write "$_val" "${CPU_ONLINE_TPL}${_c}/online" 0777
    done
}

# ---------- uclamp.min ----------
# 配置格式："grp=<组名> freq=(m0 m1 m2 m3)"
set_uclamp() {
    UCLAMP_TPL=${UCLAMP_TPL:-/dev/cpuctl}
    for tmp in "${uclamp_min[@]}"; do
        _g=${tmp%% *}
        _g=${_g#grp=}
        _g=${_g%%;*}
        pick_val "$tmp"
        sys_write "$_val" "${UCLAMP_TPL}/${_g}/cpu.uclamp.min"
    done
}

# ---------- 放开调度限制 / 恢复官方默认（风驰模式先让路） ----------
# 参考 powerd-freqcap 的「交还系统」思路：只把 EG_SC 自己会接管的调度节点归还给官方，
# 不重建新的限制。用于 ColorOS 游戏配置的「限频风驰 / 原版增强风驰」进入时：
#   1) CPU 频率范围恢复到硬件 cpuinfo 上下限，调速器恢复官方 WALT 默认
#      （ColorOS 官方风驰服务生效时会自己把调速器切到 scx / hmbird）；
#   2) cpuset 全部组放开到整机核心（读 present 拓扑，如 0-7）；
#   3) CPU 核心全部上线；
#   4) uclamp.min 清零（不设最低性能下限）；
#   5) GPU：max_pwrlevel=0（最高档）、max/min_clock_mhz 回可用极值，
#      并调 egsc_gpuboost.sh cfg 1 放开 dcvs_boost / min_pwrlevel（gpu_boost.current=1）。
# 所有写入仍走 sys_write（写前比对、相同跳过、失败计数进 SYS_FAIL），调用方负责统计 RESULT。
release_official() {
    # 1) CPU 频率上下限 + 调速器（先降 min 再升 max，满足内核 min <= max 约束）
    for counter in ${counters[@]}; do
        _rp_pn=${policy_num[$counter]}
        _rp_dir="$policys_path/policy${_rp_pn}"
        _rp_min=""
        _rp_max=""
        [ -r "$_rp_dir/cpuinfo_min_freq" ] && IFS= read -r _rp_min < "$_rp_dir/cpuinfo_min_freq" 2>/dev/null
        [ -r "$_rp_dir/cpuinfo_max_freq" ] && IFS= read -r _rp_max < "$_rp_dir/cpuinfo_max_freq" 2>/dev/null
        if [ -z "$_rp_min" ] || [ -z "$_rp_max" ]; then
            _rp_av=""
            [ -r "$_rp_dir/scaling_available_frequencies" ] && \
                IFS= read -r _rp_av < "$_rp_dir/scaling_available_frequencies" 2>/dev/null
            case "$_rp_av" in
                *" "*)
                    [ -n "$_rp_min" ] || _rp_min=${_rp_av%% *}
                    [ -n "$_rp_max" ] || _rp_max=${_rp_av##* }
                    ;;
            esac
        fi
        case "$_rp_min" in ''|*[!0-9]*) _rp_min="" ;; esac
        case "$_rp_max" in ''|*[!0-9]*) _rp_max="" ;; esac
        [ -n "$_rp_min" ] && [ -e "$_rp_dir/scaling_min_freq" ] && \
            sys_write "$_rp_min" "$_rp_dir/scaling_min_freq" 666
        [ -n "$_rp_max" ] && [ -e "$_rp_dir/scaling_max_freq" ] && \
            sys_write "$_rp_max" "$_rp_dir/scaling_max_freq" 666
        [ -e "$_rp_dir/scaling_governor" ] && \
            sys_write "walt" "$_rp_dir/scaling_governor" 666
    done

    # 2) cpuset 全核放开
    _rp_all=""
    [ -r /sys/devices/system/cpu/present ] && IFS= read -r _rp_all < /sys/devices/system/cpu/present 2>/dev/null
    case "$_rp_all" in
        ''|*[!0-9,-]*) _rp_all="0-7" ;;
    esac
    for _rp_g in ${cpu_groups[@]}; do
        [ -e "/dev/cpuset/${_rp_g}/cpus" ] && \
            sys_write "$_rp_all" "/dev/cpuset/${_rp_g}/cpus" 666
    done

    # 3) CPU 核心全部上线
    _rp_tail=${_rp_all##*-}
    case "$_rp_tail" in ''|*[!0-9]*) _rp_tail=7 ;; esac
    _rp_i=1
    while [ "$_rp_i" -le "$_rp_tail" ]; do
        [ -e "/sys/devices/system/cpu/cpu${_rp_i}/online" ] && \
            sys_write "1" "/sys/devices/system/cpu/cpu${_rp_i}/online" 0777
        _rp_i=$((_rp_i + 1))
    done

    # 4) uclamp.min 归零（配置里的分组；不占用/不覆盖未管理分组）
    for _rp_u in "${uclamp_min[@]}"; do
        _rp_ug=${_rp_u%% *}
        _rp_ug=${_rp_ug#grp=}
        _rp_ug=${_rp_ug%%;*}
        [ -n "$_rp_ug" ] && [ -e "/dev/cpuctl/${_rp_ug}/cpu.uclamp.min" ] && \
            sys_write "0" "/dev/cpuctl/${_rp_ug}/cpu.uclamp.min"
    done

    # 5) GPU 频率上限 / 档位放开
    GPU_CLK=${GPU_CLK:-/sys/class/kgsl/kgsl-3d0/max_clock_mhz}
    GPU_MIN_CLK=${GPU_MIN_CLK:-/sys/class/kgsl/kgsl-3d0/min_clock_mhz}
    GPU_PWRLVL=${GPU_PWRLVL:-/sys/devices/platform/soc/3d00000.qcom,kgsl-3d0/kgsl/kgsl-3d0/max_pwrlevel}
    _rp_kgsl=""
    for _rp_d in /sys/class/kgsl/kgsl-3d0 /sys/devices/platform/soc/*/kgsl/kgsl-3d0; do
        if [ -d "$_rp_d" ]; then _rp_kgsl=$_rp_d; break; fi
    done
    # 最高性能档（KGSL pwrlevel 0 = 最高频档）
    [ -e "$GPU_PWRLVL" ] && sys_write "0" "$GPU_PWRLVL" 666
    if [ -n "$_rp_kgsl" ] && [ "$_rp_kgsl/max_pwrlevel" != "$GPU_PWRLVL" ] && \
       [ -e "$_rp_kgsl/max_pwrlevel" ]; then
        sys_write "0" "$_rp_kgsl/max_pwrlevel" 666
    fi
    # 取可用频率表极值（Hz→MHz 自动换算），恢复 max_clock_mhz / min_clock_mhz
    _rp_freqs=""
    for _rp_ff in "$_rp_kgsl/gpu_available_frequencies" \
                   "$_rp_kgsl/available_frequencies" \
                   "$_rp_kgsl/devfreq/available_frequencies" \
                   "$_rp_kgsl/freq_table_mhz"; do
        [ -r "$_rp_ff" ] || continue
        _rp_freqs=$(cat "$_rp_ff" 2>/dev/null | tr '\n' ' ')
        [ -n "$_rp_freqs" ] && break
    done
    if [ -n "$_rp_freqs" ]; then
        _rp_fmax=0
        _rp_fmin=999999999
        for _rp_f in $_rp_freqs; do
            case "$_rp_f" in ''|*[!0-9]*) continue ;; esac
            [ "$_rp_f" -gt "$_rp_fmax" ] && _rp_fmax=$_rp_f
            [ "$_rp_f" -lt "$_rp_fmin" ] && _rp_fmin=$_rp_f
        done
        if [ "$_rp_fmax" -ge 100000 ]; then
            _rp_fmax=$((_rp_fmax / 1000000))
            _rp_fmin=$((_rp_fmin / 1000000))
        fi
        [ "$_rp_fmax" -ge 100 ] && [ -e "$GPU_CLK" ] && sys_write "$_rp_fmax" "$GPU_CLK" 666
        [ "$_rp_fmin" -ge 100 ] && [ -e "$GPU_MIN_CLK" ] && sys_write "$_rp_fmin" "$GPU_MIN_CLK" 666
    fi
    # 放开 GPU Boost（dcvs_boost 还原、min_pwrlevel 交还系统、gpu_boost.current=1）
    if [ -n "$MODDIR" ] && [ -f "$MODDIR/egsc_gpuboost.sh" ]; then
        mkdir -p "$EGSC_DIR" 2>/dev/null
        echo "1" > "$EGSC_DIR/gpu_boost.current" 2>/dev/null
        sh "$MODDIR/egsc_gpuboost.sh" cfg 1 >/dev/null 2>&1
    fi
}

# ---------- 日用静止配置（无触摸静止时只覆盖以下五组节点，判定时长见 egsc_idle.sh IDLE_MS） ----------
# 配置来自 configs/idle/<soc>.sh（walt / conservative 共用一套），结构与日用配置一致：
#   idle_min_freqs / idle_max_freqs  每项一个 policy：freq=(省电 均衡 性能 极速)
#   idle_cpu_sets                    每项一个 cpu_groups 分组：group=('省电' '均衡' '性能' '极速')
#   idle_uclamp_min                  每项一个分组：grp=<组名> freq=(省电 均衡 性能 极速)
#   idle_gpu_freqs                   每项一个 GPU 上限：freq=(省电 均衡 性能 极速)
# 调用前须把全局 mode 设为当前日用档位（0=省电 1=均衡 2=性能 3=极速）。
# 兼容旧版单值配置（各档共用）：某项不含 "=" 时直接使用该项值。
# 不动调速器、cpu_online、gpu_pwrlevels / gpu_min_freqs / gpu_govers / gpu_boost 等其他项。
apply_idle() {
    # 取一个 idle 配置项在当前日用档位的值，结果写全局 _val
    _idle_pick() {
        case "$1" in
            *=*) pick_val "$1" ;;
            *)   _val=$1 ;;
        esac
    }

    _ai=0
    for _apn in ${policy_num[@]}; do
        _idle_pick "${idle_min_freqs[$_ai]:-}"
        [ -n "$_val" ] && sys_write "$_val" "$policys_path/policy${_apn}/scaling_min_freq" 666
        _idle_pick "${idle_max_freqs[$_ai]:-}"
        [ -n "$_val" ] && sys_write "$_val" "$policys_path/policy${_apn}/scaling_max_freq" 666
        _ai=$((_ai + 1))
    done

    _ai=0
    for _ag in ${cpu_groups[@]}; do
        _idle_pick "${idle_cpu_sets[$_ai]:-}"
        [ -n "$_val" ] && sys_write "$_val" "/dev/cpuset/${_ag}/cpus" 666
        _ai=$((_ai + 1))
    done

    _ai=0
    for _au in "${idle_uclamp_min[@]:-}"; do
        if [ "${_au#grp=}" != "$_au" ]; then
            _ag=${_au%% *}
            _ag=${_ag#grp=}
            _ag=${_ag%%;*}
        else
            # 旧格式纯数值：按日用 uclamp_min 的分组顺序对应
            _ag=${uclamp_min[$_ai]:-}
            _ag=${_ag%% *}
            _ag=${_ag#grp=}
            _ag=${_ag%%;*}
        fi
        _idle_pick "$_au"
        if [ -n "$_ag" ] && [ -n "$_val" ] && [ -e "/dev/cpuctl/${_ag}/cpu.uclamp.min" ]; then
            sys_write "$_val" "/dev/cpuctl/${_ag}/cpu.uclamp.min"
        fi
        _ai=$((_ai + 1))
    done

    GPU_CLK=${GPU_CLK:-/sys/class/kgsl/kgsl-3d0/max_clock_mhz}
    if [ -n "${idle_gpu_freqs[0]:-}" ] && [ -e "$GPU_CLK" ]; then
        _idle_pick "${idle_gpu_freqs[0]}"
        [ -n "$_val" ] && sys_write "$_val" "$GPU_CLK" 666
    fi
}

# ---------- 日用静止快照（进入静止前记录五组节点原值，触摸时直接回写） ----------
# 写 $EGSC_DIR/idle.snap，每行 "<节点路径> <原值>"；每簇先记 max 再记 min（恢复时先抬上限再调下限）。
# 数值去掉纯零小数（如 uclamp 的 5.00→5），与 sys_write 口径一致，避免回写被内核拒绝。
# 由 power_switch.sh 在进入静止前调用；egsc_idle.sh 触摸恢复时按此文件快速写回，避免重跑完整调度。
idle_snap_save() {
    mkdir -p "$EGSC_DIR" 2>/dev/null
    _sn_tmp="$EGSC_DIR/idle.snap.tmp"
    : > "$_sn_tmp" 2>/dev/null || return 1
    _sn_add() {
        [ -r "$1" ] || return 0
        _sn_v=""
        IFS= read -r _sn_v < "$1" 2>/dev/null
        [ -n "$_sn_v" ] || return 0
        case "$_sn_v" in
            *.*)
                _sn_frac=${_sn_v#*.}
                case "$_sn_frac" in
                    *[!0]*) ;;
                    *) _sn_v=${_sn_v%%.*} ;;
                esac
                ;;
        esac
        printf '%s %s\n' "$1" "$_sn_v" >> "$_sn_tmp"
    }
    for _sn_pn in ${policy_num[@]}; do
        _sn_add "$policys_path/policy${_sn_pn}/scaling_max_freq"
        _sn_add "$policys_path/policy${_sn_pn}/scaling_min_freq"
    done
    for _sn_g in ${cpu_groups[@]}; do
        _sn_add "/dev/cpuset/${_sn_g}/cpus"
    done
    for _sn_u in "${uclamp_min[@]}"; do
        _sn_g=${_sn_u%% *}
        _sn_g=${_sn_g#grp=}
        _sn_g=${_sn_g%%;*}
        [ -n "$_sn_g" ] && _sn_add "/dev/cpuctl/${_sn_g}/cpu.uclamp.min"
    done
    GPU_CLK=${GPU_CLK:-/sys/class/kgsl/kgsl-3d0/max_clock_mhz}
    _sn_add "$GPU_CLK"
    mv -f "$_sn_tmp" "$EGSC_DIR/idle.snap" 2>/dev/null
    chmod 644 "$EGSC_DIR/idle.snap" 2>/dev/null
    return 0
}
