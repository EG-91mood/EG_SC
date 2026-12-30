#!/system/bin/sh
# EG_SC 禁止 GPU Boost（由调度配置 gpu_boost 驱动）
#
# 配置格式（与 gpu_pwrlevels 一致）：gpu_boost=( "freq=(0 0 0 0)" )
#   0 = 禁止 GPU Boost，1 = 放开（允许系统 Boost）
#   日用配置全部 0（禁止）；游戏配置全部 1（放开）
#
# 禁止时同时做两件事（结合 EG_SC 2.5.6 源码 boost.h 与 Scene 的 GPU 节点）：
#   1) dcvs_boost 开关写 0（/sys/class/kgsl/kgsl-3d0/dcvs_boost，兼容 adrenoboost/gpu_boost 等旧节点）
#   2) GPU 最低频率档锁到最低档：<kgsl>/min_pwrlevel = num_pwrlevels - 1
#      8E/8E5 上 min_pwrlevel 与 min_clock_mhz / gpu_min_clock 同一后端，写 min_pwrlevel 即可
# 放开时还原 dcvs_boost 原值，并把 min_pwrlevel 还给系统（最低档）。
#
# 用法：
#   sh egsc_gpuboost.sh cfg 0|1    立即执行（配置驱动入口，power_switch.sh 调用）
#   sh egsc_gpuboost.sh keep       按上次的值再同步一次（周期保持 / 开机）
#   sh egsc_gpuboost.sh restore    还原节点并放开（卸载/停用清理）

EGSC_DIR=${EGSC_DIR:-/data/adb/EG_SC}
GB_SYS=${GB_SYS:-/sys}
CUR="$EGSC_DIR/gpu_boost.current"
ORIG="$EGSC_DIR/gpu_boost.orig"
NODES="$EGSC_DIR/gpu_boost.nodes"

# 已按用户要求关闭 /data/adb/EG_SC 下的日志文件写入（保留空函数）
gb_log() {
    return 0
}

# ---------------- 节点发现 ----------------
# dcvs_boost / adrenoboost / gpu_boost / boost / input_boost 等 boost 开关节点
gb_boost_nodes() {
    gb_seen=" "
    for gb_p in \
        $GB_SYS/class/kgsl/kgsl-3d0/dcvs_boost \
        $GB_SYS/class/kgsl/kgsl-3d0/boost \
        $GB_SYS/class/kgsl/kgsl-3d0/gpu_boost \
        $GB_SYS/class/kgsl/kgsl-3d0/input_boost \
        $GB_SYS/class/kgsl/kgsl-3d0/devfreq/adrenoboost \
        $GB_SYS/class/kgsl/kgsl-3d0/devfreq/boost \
        $GB_SYS/class/kgsl/*/dcvs_boost \
        $GB_SYS/class/kgsl/*/boost \
        $GB_SYS/class/kgsl/*/gpu_boost \
        $GB_SYS/kernel/gpu/gpu_boost \
        $GB_SYS/kernel/gpu/boost \
        $GB_SYS/module/msm_performance/parameters/gpu_boost \
        $GB_SYS/module/kgsl/parameters/adrenoboost \
        $GB_SYS/module/kgsl/parameters/gpu_boost \
        $GB_SYS/class/devfreq/*kgsl*/adrenoboost \
        $GB_SYS/class/devfreq/*kgsl*/gpu_boost \
        $GB_SYS/class/devfreq/*kgsl*/boost \
        $GB_SYS/class/devfreq/*kgsl*/dcvs_boost; do
        [ -f "$gb_p" ] || continue
        case "$gb_seen" in *" $gb_p "*) continue ;; esac
        gb_seen="$gb_seen$gb_p "
        echo "$gb_p"
    done
    for gb_d in \
        $GB_SYS/class/kgsl/* \
        $GB_SYS/devices/platform/soc/*/kgsl/kgsl-3d0 \
        $GB_SYS/kernel/kgsl \
        $GB_SYS/kernel/gpu; do
        [ -e "$gb_d" ] || continue
        for gb_p in $(find -L "$gb_d" -maxdepth 3 -type f \
            \( -name 'dcvs_boost' -o -name 'adrenoboost' -o -name 'gpu_boost' -o -name 'boost' \
               -o -name 'gpu-boost' -o -name 'input_boost' \) 2>/dev/null); do
            case "$gb_seen" in *" $gb_p "*) continue ;; esac
            gb_seen="$gb_seen$gb_p "
            echo "$gb_p"
        done
    done
}

# KGSL 主目录（8E/8E5 为 /sys/class/kgsl/kgsl-3d0）
gb_kgsl() {
    for gb_d in \
        $GB_SYS/class/kgsl/kgsl-3d0 \
        $GB_SYS/devices/platform/soc/*/kgsl/kgsl-3d0 \
        $GB_SYS/devices/platform/*/kgsl/kgsl-3d0; do
        if [ -f "$gb_d/min_pwrlevel" ] || [ -f "$gb_d/num_pwrlevels" ]; then
            echo "$gb_d"
            return 0
        fi
    done
    return 1
}

gb_num_pwrlevels() {
    _n_d=$1
    _n=$(cat "$_n_d/num_pwrlevels" 2>/dev/null | tr -dc '0-9')
    if [ -z "$_n" ]; then
        for _n_f in "$_n_d/gpu_available_frequencies" "$_n_d/available_frequencies" \
            "$_n_d/devfreq/available_frequencies" "$_n_d/freq_table_mhz"; do
            [ -f "$_n_f" ] || continue
            set -- $(cat "$_n_f" 2>/dev/null)
            _n=$#
            [ "$_n" -ge 1 ] && break
        done
    fi
    echo "${_n:-0}"
}

# 写入并读回校验（配置精简：写前先读当前值，相同则跳过）
gb_write() {
    _w_p=$1
    _w_v=$2
    _w_cur=""
    if [ -r "$_w_p" ]; then
        _w_cur=$(cat "$_w_p" 2>/dev/null | tr -d ' \r\n')
        if [ "$_w_cur" = "$_w_v" ]; then
            return 0
        fi
    fi
    chmod 666 "$_w_p" 2>/dev/null
    if echo "$_w_v" > "$_w_p" 2>/dev/null; then
        _w_r=$(cat "$_w_p" 2>/dev/null | tr -d '\r\n ')
        if [ "$_w_r" = "$_w_v" ]; then
            gb_log "OK   $_w_p = $_w_v"
            return 0
        fi
        gb_log "REVERT $_w_p = $_w_r (want $_w_v)"
        return 1
    fi
    gb_log "FAIL $_w_p = $_w_v"
    return 1
}

gb_save_orig() {
    _o_p=$1
    if [ -f "$ORIG" ] && grep -qF -- "$_o_p=" "$ORIG" 2>/dev/null; then
        return 0
    fi
    _o_v=$(cat "$_o_p" 2>/dev/null | tr -d '\r\n ')
    case "$_o_v" in ''|*[!0-9-]*) return 0 ;; esac
    mkdir -p "$EGSC_DIR" 2>/dev/null
    echo "$_o_p=$_o_v" >> "$ORIG" 2>/dev/null
    chmod 644 "$ORIG" 2>/dev/null
}

gb_orig_of() {
    _o_l=$(grep -F -- "$1=" "$ORIG" 2>/dev/null | tail -n 1)
    [ -n "$_o_l" ] || return 1
    echo "${_o_l#*=}"
}

# 禁止 GPU Boost：dcvs_boost=0 + min_pwrlevel=最低档（num_pwrlevels-1）
gb_lock() {
    gb_found=0
    gb_ok=0
    gb_fail=0
    mkdir -p "$EGSC_DIR" 2>/dev/null

    gb_nodes=$(gb_boost_nodes)
    gb_log "lock nodes: $(echo $gb_nodes)"
    gb_cache=""
    for gb_p in $gb_nodes; do
        gb_found=$((gb_found + 1))
        gb_save_orig "$gb_p"
        if gb_write "$gb_p" 0; then
            gb_ok=$((gb_ok + 1))
        else
            gb_fail=$((gb_fail + 1))
        fi
        gb_cache="$gb_cache$gb_p 0
"
    done

    gb_d=$(gb_kgsl)
    if [ -n "$gb_d" ] && [ -f "$gb_d/min_pwrlevel" ]; then
        gb_n=$(gb_num_pwrlevels "$gb_d")
        if [ -n "$gb_n" ] && [ "$gb_n" -ge 2 ]; then
            gb_p="$gb_d/min_pwrlevel"
            gb_found=$((gb_found + 1))
            gb_save_orig "$gb_p"
            if gb_write "$gb_p" "$((gb_n - 1))"; then
                gb_ok=$((gb_ok + 1))
            else
                gb_fail=$((gb_fail + 1))
            fi
            gb_cache="$gb_cache$gb_p $((gb_n - 1))
"
        fi
    fi

    # 记录节点清单与目标值，供后续 keep 快速校验（只读文件值，发现漂移才重写）
    if [ "$gb_found" -gt 0 ] && [ -n "$gb_cache" ]; then
        printf '%s' "$gb_cache" > "$NODES.tmp" 2>/dev/null && mv "$NODES.tmp" "$NODES" 2>/dev/null
        chmod 644 "$NODES" 2>/dev/null
    fi

    echo 0 > "$CUR" 2>/dev/null
    chmod 644 "$CUR" 2>/dev/null
    gb_log "lock found=$gb_found ok=$gb_ok fail=$gb_fail"
    echo "RESULT found=$gb_found ok=$gb_ok fail=$gb_fail"
    [ "$gb_ok" -gt 0 ]
}

# 放开 GPU Boost：还原 dcvs_boost 原值，min_pwrlevel 还给系统（最低档）
gb_unlock() {
    gb_found=0
    gb_ok=0
    gb_fail=0
    mkdir -p "$EGSC_DIR" 2>/dev/null

    gb_nodes=$(gb_boost_nodes)
    for gb_p in $gb_nodes; do
        gb_v=$(gb_orig_of "$gb_p" 2>/dev/null)
        [ -n "$gb_v" ] || gb_v=1
        gb_found=$((gb_found + 1))
        if gb_write "$gb_p" "$gb_v"; then
            gb_ok=$((gb_ok + 1))
        else
            gb_fail=$((gb_fail + 1))
        fi
    done

    gb_d=$(gb_kgsl)
    if [ -n "$gb_d" ] && [ -f "$gb_d/min_pwrlevel" ]; then
        gb_n=$(gb_num_pwrlevels "$gb_d")
        if [ -n "$gb_n" ] && [ "$gb_n" -ge 2 ]; then
            gb_p="$gb_d/min_pwrlevel"
            gb_found=$((gb_found + 1))
            gb_rv=$(gb_orig_of "$gb_p" 2>/dev/null)
            [ -n "$gb_rv" ] || gb_rv=$((gb_n - 1))
            if gb_write "$gb_p" "$gb_rv"; then
                gb_ok=$((gb_ok + 1))
            else
                gb_fail=$((gb_fail + 1))
            fi
        fi
    fi

    rm -f "$NODES" "$NODES.tmp" 2>/dev/null
    echo 1 > "$CUR" 2>/dev/null
    chmod 644 "$CUR" 2>/dev/null
    gb_log "unlock found=$gb_found ok=$gb_ok fail=$gb_fail"
    echo "RESULT found=$gb_found ok=$gb_ok fail=$gb_fail"
}

# keep 快速路径：按缓存的节点清单逐项用内建 read 校验（不 fork cat/tr/find），
# 全部仍为锁定值则直接返回；任一节点漂移才调用 gb_write 重写并回读校验。
gb_keep_fast() {
    [ -f "$NODES" ] || return 1
    while IFS=' ' read -r _kf_p _kf_v; do
        [ -n "$_kf_p" ] || continue
        [ -f "$_kf_p" ] || return 1
        _kf_cur=""
        IFS= read -r _kf_cur < "$_kf_p" 2>/dev/null
        case "$_kf_cur" in
            *[!0-9-]*)
                _kf_cur=$(printf '%s' "$_kf_cur" | tr -d ' \t\r\n' 2>/dev/null)
                ;;
        esac
        [ "$_kf_cur" = "$_kf_v" ] && continue
        gb_write "$_kf_p" "$_kf_v" || true
    done < "$NODES"
    return 0
}

# 按上次 cfg 值再同步：0=保持锁住（快速校验，漂移才写）；1=已放开，不做任何写
gb_keep() {
    [ -f "$CUR" ] || return 0
    gb_cv=""
    IFS= read -r gb_cv < "$CUR" 2>/dev/null
    case "$gb_cv" in
        0)
            gb_keep_fast && return 0
            gb_lock
            ;;
        1) return 0 ;;
    esac
}

case "$1" in
    cfg)
        case "$2" in
            0) gb_lock; exit $? ;;
            1) gb_unlock; exit $? ;;
            *) echo "usage: $0 cfg 0|1"; exit 2 ;;
        esac
        ;;
    keep)
        gb_keep
        exit $?
        ;;
    restore)
        gb_unlock
        exit 0
        ;;
    *)
        echo "usage: $0 cfg 0|1 | keep | restore"
        exit 2
        ;;
esac
