#!/system/bin/sh
# EG_SC 调度执行器（由 App / service.sh 调用）
# 用法：sh power_switch.sh <mode> [profile]
#   mode    = powersave | balance | performance | fast | init | idle
#   profile = daily（日用，默认）| game（游戏配置）
#   idle    = 日用静止配置（仅 daily 且当前生效为 daily 时；按当前日用档位取 idle 配置里对应的一组参数，
#             只覆盖 min/max/cpuset/uclamp/gpu_freqs）
#   无参数时只输出当前 variant，不写任何节点
#
# 约定：
#   - 日用配置来自 configs/<gov>/<soc>.sh（按调速器分 walt / conservative 两套；通用版与 ColorOS 专用版共用同一套）
#   - 游戏配置来自 configs_game/<base>/<soc>.sh（通用版/ColorOS 专用版各一份，WALT 与 Conservative 共用同一套）
#   - 配置缺失 / 模式未知 / 对应函数缺失 → 返回非 0，不再"假成功"
#   - 节点写入结果由 util.sh 的 SYS_FAIL 统计，输出 RESULT 行（运行日志已移除）

MODDIR=${0%/*}
EGSC_DIR=${EGSC_DIR:-/data/adb/EG_SC}
export EGSC_DIR

. "$MODDIR/vtools/util.sh"

# ---------- 读取基础版本（variant） ----------
variant=$(cat "$MODDIR/variant" 2>/dev/null | tr -d '\r\n')
[ -z "$variant" ] && variant=$(cat "$EGSC_DIR/variant" 2>/dev/null | tr -d '\r\n')
case "$variant" in
    common)  variant=common_walt ;;
    coloros) variant=coloros_walt ;;
    common_walt|common_conservative|coloros_walt|coloros_conservative) ;;
    *) variant=coloros_walt ;;
esac

# 基础版本（仅用于选择游戏配置，configs_game 区分 common / coloros）
base=common
case "$variant" in
    coloros_*) base=coloros ;;
esac

# 调速器（用于选择日用配置，configs 区分 walt / conservative）
gov=walt
case "$variant" in
    *_conservative) gov=conservative ;;
esac

# ---------- SoC 型号（兼容 SM8850-AB 这类带后缀的写法） ----------
soc_model=${soc_model:-$(getprop ro.soc.model 2>/dev/null | tr -d '\r\n')}
soc_key=$soc_model
case "$soc_key" in
    *-*) soc_key=${soc_key%%-*} ;;
esac

# ---------- 配置类型（日用 / 游戏） ----------
profile="${2:-daily}"
case "$profile" in
    daily|game) ;;
    *)
        dbg "SKIP 未知配置类型 profile=$profile"
        echo "RESULT mode=${1:-none} profile=$profile fail=profile"
        exit 2
        ;;
esac

if [ "$profile" = "game" ]; then
    cfgroot="$MODDIR/configs_game"
    cfg="$cfgroot/$base/$soc_model.sh"
    [ -f "$cfg" ] || cfg="$cfgroot/$base/$soc_key.sh"
else
    cfgroot="$MODDIR/configs"
    cfg="$cfgroot/$gov/$soc_model.sh"
    [ -f "$cfg" ] || cfg="$cfgroot/$gov/$soc_key.sh"
fi
if [ ! -f "$cfg" ] && [ "$profile" = "game" ]; then
    # 极少数 SoC 缺专门配置时回退当期调速器的日用配置，保证调度仍然生效
    dbg "WARN $profile 配置缺失，回退日用配置 gov=$gov soc=$soc_model"
    cfg="$MODDIR/configs/$gov/$soc_model.sh"
    [ -f "$cfg" ] || cfg="$MODDIR/configs/$gov/$soc_key.sh"
fi
if [ ! -f "$cfg" ]; then
    # 找不到本机 SoC 的配置：游戏配置回退 ColorOS 版，日用配置回退 walt
    if [ "$profile" = "game" ]; then
        alt="$cfgroot/coloros/$soc_key.sh"
    else
        alt="$MODDIR/configs/walt/$soc_key.sh"
    fi
    if [ -f "$alt" ]; then
        cfg="$alt"
        if [ "$profile" = "game" ]; then variant=coloros_$gov; fi
    fi
fi

if [ ! -f "$cfg" ]; then
    dbg "FAIL 配置缺失 variant=$variant profile=$profile soc=$soc_model"
    echo "RESULT mode=${1:-none} profile=$profile fail=config"
    exit 3
fi

. "$cfg"
policys_path=/sys/devices/system/cpu/cpufreq

# ---------- 参数检查 ----------
req="$1"
if [ -z "$req" ]; then
    echo "$variant"
    exit 0
fi

case "$req" in
    balance|powersave|standby|performance|init|fast|pedestal|idle) ;;
    *)
        dbg "SKIP 未知模式 mode=$req profile=$profile"
        echo "RESULT mode=$req profile=$profile fail=unknown"
        exit 2
        ;;
esac

# ---------- 日用静止配置（idle）：仅 daily 生效，游戏不生效 ----------
# 按当前日用档位取 configs/idle/<soc>.sh 里对应的那一组参数，只写
# idle_min_freqs / idle_max_freqs / idle_cpu_sets / idle_uclamp_min / idle_gpu_freqs，
# 不修改 mode / applied_profile 缓存（App 侧看到的档位仍是当前日用档位）。
if [ "$req" = "idle" ]; then
    if [ "$profile" != "daily" ]; then
        echo "RESULT mode=idle profile=$profile skip=profile"
        exit 0
    fi
    _cur_prof=$(cat "$MODDIR/applied_profile" 2>/dev/null | tr -d '\r\n')
    _cur_mode=$(cat "$MODDIR/mode" 2>/dev/null | tr -d '\r\n')
    case "$_cur_mode" in powersave|balance|performance|fast) ;; *) _cur_mode="" ;; esac
    if [ "$_cur_prof" != "daily" ] || [ -z "$_cur_mode" ]; then
        echo "RESULT mode=idle profile=$profile skip=$_cur_prof"
        exit 0
    fi
    # 按当前日用档位选取 idle 配置中对应的一组参数（0 省电 / 1 均衡 / 2 性能 / 3 极速）
    case "$_cur_mode" in
        powersave)   mode=0 ;;
        balance)     mode=1 ;;
        performance) mode=2 ;;
        fast)        mode=3 ;;
    esac
    idle_cfg="$MODDIR/configs/idle/$soc_model.sh"
    [ -f "$idle_cfg" ] || idle_cfg="$MODDIR/configs/idle/$soc_key.sh"
    if [ ! -f "$idle_cfg" ]; then
        echo "RESULT mode=idle profile=$profile fail=idleconfig"
        exit 3
    fi
    . "$idle_cfg"
    SYS_FAIL=0
    SYS_WRITE=0
    SYS_SAME=0
    # 首次进入静止前记录五组节点原值，触摸恢复时按快照直接回写（不重跑完整调度）
    [ -f "$EGSC_DIR/idle.active" ] || idle_snap_save
    apply_idle
    mkdir -p "$EGSC_DIR" 2>/dev/null
    printf '%s\n' "$_cur_mode" > "$EGSC_DIR/idle.mode" 2>/dev/null
    echo 1 > "$EGSC_DIR/idle.active" 2>/dev/null
    chmod 644 "$EGSC_DIR/idle.active" "$EGSC_DIR/idle.mode" 2>/dev/null
    echo "RESULT mode=idle profile=daily write=$SYS_WRITE same=$SYS_SAME fail=$SYS_FAIL"
    exit 0
fi

# ---------- 风驰模式：先放开调度全部限制、恢复官方；60 秒内识别到 SCX/hmbird 切换再接管 ----------
# 仅 ColorOS 游戏配置的「限频风驰」（powersave）与「原版增强风驰」（balance）：
#   1) 进入该应用时先 release_official（频率/核心/cpuset/uclamp/GPU 恢复到官方放开状态，
#      调速器恢复官方 WALT 默认），并写等待状态 fengchi.wait；
#   2) egsc_guard.sh 在 60 秒内每秒检测调速器是否切到 scx / hmbird：
#        - 识别到 → 以 EGSC_FENGCHI_TAKEOVER=1 调本脚本应用该档配置，正式接管；
#        - 60 秒内未切换 → 自动让「原版 Walt 调度」（本脚本 performance 档）接管。
FENGCHI_WAIT="$EGSC_DIR/fengchi.wait"

is_fengchi_req=0
if [ "$profile" = "game" ] && [ "$base" = "coloros" ]; then
    case "$req" in
        powersave|balance) is_fengchi_req=1 ;;
    esac
fi

# 当前调速器是否已经是 CJK 风驰的 scx / hmbird
fengchi_gov_ready() {
    for _fg in $policys_path/policy*/scaling_governor; do
        [ -r "$_fg" ] || continue
        _fgv=""
        IFS= read -r _fgv < "$_fg" 2>/dev/null
        case "$_fgv" in
            *scx*|*hmbird*) return 0 ;;
        esac
    done
    return 1
}

if [ "$is_fengchi_req" = "1" ] && [ "$EGSC_FENGCHI_TAKEOVER" != "1" ]; then
    # 幂等：同一模式、同一版本已在等待窗口内 → 不重复放开
    if [ -f "$FENGCHI_WAIT" ]; then
        _fw_mode=""; _fw_start=""; _fw_var=""
        IFS=' ' read -r _fw_mode _fw_start _fw_var < "$FENGCHI_WAIT" 2>/dev/null
        if [ "$_fw_mode" = "$req" ] && [ "$_fw_var" = "$variant" ]; then
            # App 调用前会先把 mode 写成 none，这里回写缓存状态保持与其他路径一致
            echo "$req" > "$MODDIR/mode"
            echo "$variant" > "$MODDIR/applied_variant"
            echo "$profile" > "$MODDIR/applied_profile"
            echo "$variant" > "$EGSC_DIR/variant" 2>/dev/null
            chmod 644 "$MODDIR/mode" "$MODDIR/applied_variant" "$MODDIR/applied_profile" 2>/dev/null
            echo "RESULT mode=$req profile=$profile variant=$variant wait=1"
            exit 0
        fi
        rm -f "$FENGCHI_WAIT" 2>/dev/null
    fi
    if ! fengchi_gov_ready; then
        # 先放开调度所有限制，恢复到官方默认，让官方风驰服务自己去切 scx / hmbird
        SYS_FAIL=0
        SYS_WRITE=0
        SYS_SAME=0
        release_official
        mkdir -p "$EGSC_DIR" 2>/dev/null
        _fc_up=""
        IFS= read -r _fc_up < /proc/uptime 2>/dev/null
        _fc_now=${_fc_up%%.*}
        case "$_fc_now" in ''|*[!0-9]*) _fc_now=$(date +%s) ;; esac
        echo "$req $_fc_now $variant" > "$FENGCHI_WAIT.tmp" 2>/dev/null && \
            mv "$FENGCHI_WAIT.tmp" "$FENGCHI_WAIT" 2>/dev/null
        chmod 644 "$FENGCHI_WAIT" 2>/dev/null
        echo "$req" > "$MODDIR/mode"
        echo "$variant" > "$MODDIR/applied_variant"
        echo "$profile" > "$MODDIR/applied_profile"
        echo "$variant" > "$EGSC_DIR/variant" 2>/dev/null
        chmod 644 "$MODDIR/mode" "$MODDIR/applied_variant" "$MODDIR/applied_profile" 2>/dev/null
        echo "RESULT mode=$req profile=$profile variant=$variant wait=1 write=$SYS_WRITE same=$SYS_SAME fail=$SYS_FAIL"
        exit 0
    fi
    # 调速器已是 scx/hmbird（官方风驰已生效）：不等待，直接落到正常配置接管
    rm -f "$FENGCHI_WAIT" 2>/dev/null
fi

# 非风驰模式 / 守护接管：清理未完成的等待任务（切到其它档位或已接管）
if [ "$is_fengchi_req" != "1" ] || [ "$EGSC_FENGCHI_TAKEOVER" = "1" ]; then
    rm -f "$FENGCHI_WAIT" 2>/dev/null
fi

# ---------- 同模式同配置早退 ----------
cur_mode=$(cat "$MODDIR/mode" 2>/dev/null | tr -d '\r\n')
cur_variant=$(cat "$MODDIR/applied_variant" 2>/dev/null | tr -d '\r\n')
cur_profile=$(cat "$MODDIR/applied_profile" 2>/dev/null | tr -d '\r\n')
[ -n "$cur_profile" ] || cur_profile=daily
if [ "$EGSC_FENGCHI_TAKEOVER" != "1" ] && [ "${EGSC_FORCE_APPLY:-0}" != "1" ] && [ "$req" != "init" ] && [ "$req" = "$cur_mode" ] && [ "$variant" = "$cur_variant" ] && [ "$profile" = "$cur_profile" ]; then
    # 同模式早退时也按当前配置同步一次 GPU Boost（gpu_boost 配置项驱动）
    if [ -f "$MODDIR/egsc_gpuboost.sh" ]; then
        sh "$MODDIR/egsc_gpuboost.sh" keep >/dev/null 2>&1
    fi
    echo "RESULT mode=$req profile=$profile variant=$variant skip"
    exit 0
fi

# ---------- 取本题模式对应的配置函数 ----------
fname=""
case "$req" in
    balance)             fname=balance_func ;;
    powersave|standby)   fname=powersave_func ;;
    performance)         fname=performance_func ;;
    init|fast|pedestal)  fname=fast_func ;;
esac
if ! command -v "$fname" >/dev/null 2>&1; then
    dbg "FAIL 配置函数缺失 func=$fname variant=$variant soc=$soc_model"
    echo "RESULT mode=$req fail=func"
    exit 4
fi

# ---------- 执行 ----------
# 配置精简：每个节点写前先读当前值，相同就跳过，只写真正变化的点位
SYS_FAIL=0
SYS_WRITE=0
SYS_SAME=0
dbg "APPLY mode=$req profile=$profile variant=$variant soc=$soc_model"
case "$req" in
    balance)
        mode=1
        set_cores 1; set_speed; set_cores 0; set_cpu; balance_func; set_gpu; set_uclamp
        ;;
    powersave|standby)
        mode=0
        set_cores 1; set_speed; set_cores 0; set_cpu; powersave_func; set_gpu; set_uclamp
        ;;
    performance)
        mode=2
        set_cores 1; set_speed; set_cores 0; set_cpu; performance_func; set_gpu; set_uclamp
        ;;
    init|fast|pedestal)
        mode=3
        set_cores 1; set_speed; set_cores 0; set_cpu; fast_func; set_gpu; set_uclamp
        ;;
esac

echo "$req" > "$MODDIR/mode"
echo "$variant" > "$MODDIR/applied_variant"
echo "$profile" > "$MODDIR/applied_profile"
echo "$variant" > "$EGSC_DIR/variant" 2>/dev/null
chmod 644 "$MODDIR/mode" "$MODDIR/applied_variant" "$MODDIR/applied_profile" 2>/dev/null
# 已按完整配置重写，日用静止标记失效
rm -f "$EGSC_DIR/idle.active" "$EGSC_DIR/idle.since" "$EGSC_DIR/idle.mode" "$EGSC_DIR/idle.snap" 2>/dev/null

dbg "DONE mode=$req profile=$profile variant=$variant write=$SYS_WRITE same=$SYS_SAME fail=$SYS_FAIL"
echo "RESULT mode=$req profile=$profile variant=$variant write=$SYS_WRITE same=$SYS_SAME fail=$SYS_FAIL"
exit 0
