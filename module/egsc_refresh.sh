#!/system/bin/sh
# EG_SC 刷新率管理（活动 / 闲置双档 + 游戏默认 + 出厂阈值超频逐档 + 指定应用 + 常驻严格保持）
#
# 基础锁定机制参考 kktwo2923-creator/Kin 的 RootShell.setRefreshRate：
#   ① cmd display set-user-preferred-display-mode 宽 高 刷新率（主力，宽高必须匹配当前分辨率）
#   ② settings global app_extreme_high_refresh_switch（>120 解锁 144/165，否则 0）
#   ③ settings secure oplus_customize/coloros/oplus/oneplus_screen_refresh_rate +
#      oplus_customize_min/peak_refresh_rate（ColorOS/Oplus 档位键）
#   ④ settings system min/peak/user_refresh_rate（AOSP 兜底，浮点如 "120.0"）
#
# 功能：
#   - 活动刷新率（默认 120Hz）：触摸/按键输入后使用；
#   - 闲置刷新率（默认 60Hz）：输入停止约 1.8s 后回落；
#   - 游戏默认刷新率（默认 120Hz）：前台应用被识别为游戏时固定使用（指定应用优先）；
#   - 指定应用刷新率（refresh.apps：pkg=hz）：前台应用命中时固定使用，优先于游戏默认；
#   - 出厂刷新率（默认 120Hz）：高于该值的刷新率档位视为「超频模式」；涉及超频的切换
#     按面板档位逐档升降，每步间隔 700ms（EGSC_REFRESH_RAMP_SLEEP 可调，默认 0.7）；
#   - 常驻守护：getevent 监听输入事件；活动/游戏/应用档每 5s、闲置档每 20s 强制重发设置，
#     检测到 settings 被系统改写立即整套重写；关闭时恢复系统自动刷新率。
#   - 前台应用来源：App 的 AutoSwitchService 写 /data/data/com.egsc.scheduler/files/foreground.state
#     （格式：<elapsedRealtimeMs> <pkg> <game 0/1>），超过 12s 未刷新则忽略覆盖逻辑。
#
# 子命令（App 通过 root 调用）：
#   sh egsc_refresh.sh status                         输出 enabled/active_hz/idle_hz/game_hz/factory_hz/state/hz/pkg/daemon/overclock
#   sh egsc_refresh.sh save <a> <i> [g] [f]           仅保存档位（保持当前启停状态；省略项沿用当前值）
#   sh egsc_refresh.sh on <a> <i> [g] [f]             启用、立即按目标档下发（超频逐档）、拉起守护
#   sh egsc_refresh.sh off                            关闭、停止守护并恢复系统自动刷新率
#   sh egsc_refresh.sh app <pkg> <hz>                 设置指定应用刷新率（hz=0 移除）
#   sh egsc_refresh.sh boot                           开机入口：配置为启用时确保守护在跑
#   sh egsc_refresh.sh appboot                        App 开机接管：在 root 会话环境重拉守护/监听
#   sh egsc_refresh.sh daemon                         常驻守护（单实例）
#   sh egsc_refresh.sh touchwatch                     输入事件监听（由 daemon 管理）
#
# 配置文件：/data/adb/EG_SC/refresh.conf（enabled=1 active_hz=120 idle_hz=60 game_hz=120 factory_hz=120）
# 指定应用：/data/adb/EG_SC/refresh.apps（每行 pkg=hz）

# 统一补全 PATH：开机 service.sh 的环境可能没有 /system/bin，导致 getevent/settings/cmd 找不到
PATH="/system/bin:/system/xbin:/vendor/bin:/system/sbin:/sbin:/data/adb/magisk:${PATH}"
export PATH

# 常驻进程以别名（EG_A/EG_B）通过 stdin 方式执行本脚本（$0 为别名而非脚本路径），
# 真实脚本路径与模块目录由启动方用环境变量传入
if [ -n "${EGSC_SELF:-}" ]; then
    SELF=$EGSC_SELF
    MODDIR=${EGSC_MODDIR:-${SELF%/*}}
elif [ -n "${EGSC_MODDIR:-}" ]; then
    MODDIR=$EGSC_MODDIR
    SELF=$MODDIR/egsc_refresh.sh
else
    case "$0" in
        */*) SELF=$0; MODDIR=${0%/*} ;;
        *)   SELF=$PWD/$0; MODDIR=$PWD ;;
    esac
fi
[ -f "$MODDIR/egsc_refresh.sh" ] || MODDIR=${MODDIR%/}

EGSC_DIR=${EGSC_DIR:-/data/adb/EG_SC}
CONF="$EGSC_DIR/refresh.conf"
APPS="$EGSC_DIR/refresh.apps"
STATE="$EGSC_DIR/refresh.state"
APPLIED="$EGSC_DIR/refresh.applied"
PIDF="$EGSC_DIR/refresh.pid"
TPID="$EGSC_DIR/refresh_touch.pid"
GPIDF="$EGSC_DIR/refresh_getevent.pid"
FIFO="$EGSC_DIR/.refresh_touch.fifo"
TOUCHF="$EGSC_DIR/refresh.touch"
MODECACHE="$EGSC_DIR/refresh.modes"
SFMODE_CACHE="$EGSC_DIR/refresh.sfmodes"
GAMEF="$EGSC_DIR/refresh.games"
FG_FILE=${EGSC_FG_FILE:-}

OEM_KEYS="oplus_customize_screen_refresh_rate coloros_screen_refresh_rate oplus_screen_refresh_rate oneplus_screen_refresh_rate"

# 触摸后保持“活动”的时长（默认 1.8s）；严格重复下发周期；逐档步进间隔；守护轮询间隔（默认 0.2s，越低触摸切档越快）
# 可用环境变量覆盖，便于测试
ACTIVE_HOLD_MS=${EGSC_REFRESH_HOLD_MS:-1800}
STRICT_ACTIVE_MS=${EGSC_REFRESH_ACTIVE_MS:-5000}
STRICT_IDLE_MS=${EGSC_REFRESH_IDLE_MS:-20000}
TICK_SLEEP=${EGSC_REFRESH_TICK:-0.2}
BOOT_RECHECK_MS=${EGSC_REFRESH_BOOT_RECHECK_MS:-60000}
RAMP_STEP_SLEEP=${EGSC_REFRESH_RAMP_SLEEP:-0.7}
FG_TTL_MS=${EGSC_REFRESH_FG_TTL_MS:-15000}
APPLIED_TTL_MS=${EGSC_REFRESH_APPLIED_TTL_MS:-5000}
# 高刷（>120）走 SurfaceFlinger 直接切模式时，先把系统允许范围放宽（参考 Astra MaxRefresh）
OC_MIN_RATE=${EGSC_REFRESH_OC_MIN:-10.0}
OC_PEAK_RATE=${EGSC_REFRESH_OC_PEAK:-240.0}
SF_STEP_US=${EGSC_REFRESH_SF_US:-50000}

# ---------- 基础工具 ----------
# 用 shell 内建读取 /proc/uptime，避免每次循环 fork date
uptime_ms() {
    IFS=' .' read -r _us _uf _ud < /proc/uptime 2>/dev/null
    _uf=${_uf#0}
    [ -n "$_uf" ] || _uf=0
    case "$_uf" in *[!0-9]*) _uf=0 ;; esac
    case "${_us:-}" in ''|*[!0-9]*) _us=0 ;; esac
    UPTIME_MS=$((_us * 1000 + _uf * 10))
}

is_hz() {
    case "${1:-}" in ''|*[!0-9]*) return 1 ;; esac
    [ "$1" -ge 20 ] && [ "$1" -le 300 ]
}

# 已按用户要求关闭 /data/adb/EG_SC 下的日志文件写入；保留空函数，调用点无需改动也不再 fork date/wc
log_line() {
    return 0
}

# 清理 /data/adb/EG_SC 下的调试日志（用户要求去除该目录日志）
# 注意保留耗电统计 power-*.log：App 的耗电统计靠它增量导入，删掉会丢历史。
clear_logs() {
    for _cl in "$EGSC_DIR"/*.log; do
        [ -f "$_cl" ] || continue
        case "${_cl##*/}" in power-*.log) continue ;; esac
        rm -f "$_cl" 2>/dev/null
    done
    rm -f "$EGSC_DIR"/*.log.tmp 2>/dev/null
    return 0
}

# 读取配置（默认活动 120 / 闲置 60 / 游戏 120 / 出厂 120，默认关闭）
load_conf() {
    CFG_ENABLED=0
    CFG_ACTIVE=120
    CFG_IDLE=60
    CFG_GAME=120
    CFG_FACTORY=120
    [ -f "$CONF" ] || return 0
    while IFS='=' read -r _k _v; do
        case "$_k" in
            enabled)
                [ "$_v" = "1" ] && CFG_ENABLED=1
                ;;
            active_hz)
                if is_hz "$_v"; then CFG_ACTIVE=$_v; fi
                ;;
            idle_hz)
                if is_hz "$_v"; then CFG_IDLE=$_v; fi
                ;;
            game_hz)
                if is_hz "$_v"; then CFG_GAME=$_v; fi
                ;;
            factory_hz)
                if is_hz "$_v"; then CFG_FACTORY=$_v; fi
                ;;
        esac
    done < "$CONF" 2>/dev/null
    return 0
}

write_conf() {
    # $1=enabled $2=active $3=idle $4=game $5=factory
    mkdir -p "$EGSC_DIR" 2>/dev/null
    printf 'enabled=%s\nactive_hz=%s\nidle_hz=%s\ngame_hz=%s\nfactory_hz=%s\n' \
        "$1" "$2" "$3" "$4" "$5" > "$CONF.tmp" 2>/dev/null \
        && mv "$CONF.tmp" "$CONF" 2>/dev/null
    chmod 644 "$CONF" 2>/dev/null
}

write_state() {
    # $1=active|idle|game|app|off $2=hz $3=pkg(可空)
    printf 'state=%s\nhz=%s\npkg=%s\n' "$1" "$2" "${3:-}" > "$STATE" 2>/dev/null
    chmod 644 "$STATE" 2>/dev/null
}

read_state() {
    ST_STATE=off
    ST_HZ=0
    ST_PKG=""
    [ -f "$STATE" ] || return 1
    while IFS='=' read -r _sk _sv; do
        case "$_sk" in
            state)
                case "$_sv" in active|idle|game|app|off) ST_STATE=$_sv ;; esac
                ;;
            hz)
                case "$_sv" in ''|*[!0-9]*) ;; *) ST_HZ=$_sv ;; esac
                ;;
            pkg)
                case "$_sv" in *[!A-Za-z0-9_.]*) ;; *) ST_PKG=$_sv ;; esac
                ;;
        esac
    done < "$STATE" 2>/dev/null
    return 0
}

read_applied_fresh() {
    APPLIED_HZ=""
    [ -f "$APPLIED" ] || return 1
    _ap_hz=""; _ap_ts=""
    IFS=' ' read -r _ap_hz _ap_ts < "$APPLIED" 2>/dev/null
    case "$_ap_hz" in ''|*[!0-9]*) return 1 ;; esac
    is_hz "$_ap_hz" || return 1
    case "$_ap_ts" in ''|*[!0-9]*) return 1 ;; esac
    uptime_ms
    _ap_age=$((UPTIME_MS - _ap_ts))
    if [ "$_ap_age" -ge 0 ] && [ "$_ap_age" -le "$APPLIED_TTL_MS" ]; then
        APPLIED_HZ=$_ap_hz
        return 0
    fi
    return 1
}

write_applied() {
    mkdir -p "$EGSC_DIR" 2>/dev/null
    uptime_ms
    printf '%s %s\n' "$1" "$UPTIME_MS" > "$APPLIED" 2>/dev/null
    chmod 644 "$APPLIED" 2>/dev/null
}

# ---------- 进程命名（EG_A=刷新率守护 / EG_B=触摸监听 / EG_C=无障碍守护 / EG_D=耗电采样守护） ----------
# 通过指向 /system/bin/sh 的符号链接以别名启动，ps / 进程管理里直接显示 EG_A/EG_B/EG_C/EG_D
PROC_BIN_DIR="$EGSC_DIR/bin"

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
    case ":$PATH:" in
        *":$PROC_BIN_DIR:"*) ;;
        *) PATH="$PROC_BIN_DIR:$PATH"; export PATH ;;
    esac
    return 0
}

# ---------- 进程存活检查 ----------
# 新进程直接读 /proc/<pid>/comm 判断别名（内建 read，零 fork）；同时兼容旧版脚本名 cmdline
daemon_alive() {
    [ -f "$PIDF" ] || return 1
    IFS= read -r _dp < "$PIDF" 2>/dev/null
    case "$_dp" in ''|*[!0-9]*) return 1 ;; esac
    kill -0 "$_dp" 2>/dev/null || return 1
    IFS= read -r _dc < "/proc/$_dp/comm" 2>/dev/null
    case "$_dc" in EG_A) return 0 ;; esac
    _dc=$(tr '\0' ' ' < "/proc/$_dp/cmdline" 2>/dev/null)
    case "$_dc" in *egsc_refresh.sh*daemon*) return 0 ;; esac
    return 1
}

touch_alive() {
    [ -f "$TPID" ] || return 1
    IFS= read -r _tp < "$TPID" 2>/dev/null
    case "$_tp" in ''|*[!0-9]*) return 1 ;; esac
    kill -0 "$_tp" 2>/dev/null || return 1
    IFS= read -r _tc < "/proc/$_tp/comm" 2>/dev/null
    case "$_tc" in EG_B) return 0 ;; esac
    _tc=$(tr '\0' ' ' < "/proc/$_tp/cmdline" 2>/dev/null)
    case "$_tc" in *egsc_refresh.sh*touchwatch*) return 0 ;; esac
    return 1
}

ensure_daemon() {
    daemon_alive && return 0
    mkdir -p "$EGSC_DIR" 2>/dev/null
    if prepare_proc_names && command -v EG_A >/dev/null 2>&1; then
        EGSC_SELF="$SELF" EGSC_MODDIR="$MODDIR" EG_A -s daemon < "$SELF" >/dev/null 2>&1 &
    else
        sh "$SELF" daemon </dev/null >/dev/null 2>&1 &
    fi
}

stop_touchwatch() {
    if [ -f "$GPIDF" ]; then
        IFS= read -r _gp < "$GPIDF" 2>/dev/null
        case "$_gp" in ''|*[!0-9]*) ;; *) kill "$_gp" 2>/dev/null ;; esac
    fi
    if [ -f "$TPID" ]; then
        IFS= read -r _tp < "$TPID" 2>/dev/null
        case "$_tp" in ''|*[!0-9]*) ;; *) kill "$_tp" 2>/dev/null ;; esac
    fi
    rm -f "$GPIDF" "$TPID" "$FIFO" 2>/dev/null
}

# 停止旧守护并等待进程真正退出，避免新旧实例并发抢占/误删 PID 文件
stop_daemon() {
    [ -f "$PIDF" ] || return 0
    IFS= read -r _dp < "$PIDF" 2>/dev/null
    case "$_dp" in ''|*[!0-9]*) _dp="" ;; esac
    if [ -n "$_dp" ]; then
        kill "$_dp" 2>/dev/null
        _n=0
        while [ "$_n" -lt 10 ] && kill -0 "$_dp" 2>/dev/null; do
            sleep 0.1
            _n=$((_n + 1))
        done
    fi
    rm -f "$PIDF" 2>/dev/null
}

start_touchwatch() {
    touch_alive && return 0
    rm -f "$GPIDF" "$TPID" "$FIFO" 2>/dev/null
    if prepare_proc_names && command -v EG_B >/dev/null 2>&1; then
        EGSC_SELF="$SELF" EGSC_MODDIR="$MODDIR" EG_B -s touchwatch < "$SELF" >/dev/null 2>&1 &
    else
        sh "$SELF" touchwatch </dev/null >/dev/null 2>&1 &
    fi
}

# ---------- SurfaceFlinger 模式表 / 直接切模式 ----------
# 参考 Astra_MaxRefresh_Pro：从 dumpsys SurfaceFlinger 的 "id=.., hwcId=.." 行解析
# 面板真实 mode id（id:宽:高:刷新率取整），超频/高刷档用
#   service call SurfaceFlinger 1035 i32 <mode id>
# 直接切到对应显示模式；cmd display 在部分 ColorOS 机型上对 >120 档会返回成功但不生效。
scan_sf_modes() {
    mkdir -p "$EGSC_DIR" 2>/dev/null
    _sf_tmp="$SFMODE_CACHE.tmp"
    dumpsys SurfaceFlinger 2>/dev/null | grep 'id=[0-9]*, hwcId=' | awk '
        {
            id = ""; w = ""; h = ""; f = ""
            if (match($0, /id=[0-9]+,/)) id = substr($0, RSTART + 3, RLENGTH - 4)
            if (match($0, /resolution=[0-9]+x[0-9]+/)) {
                split(substr($0, RSTART + 11, RLENGTH - 11), a, "x")
                w = a[1]; h = a[2]
            }
            if (match($0, /(vsyncRate|refreshRate)=[0-9.]+/)) {
                s = substr($0, RSTART, RLENGTH); sub(/.*=/, "", s); f = int(s + 0.5)
            }
            if (id != "" && w != "" && f != "" && !(id in seen)) {
                seen[id] = 1
                print id ":" w ":" h ":" f
            }
        }' | sort -t: -k4,4n -k2,2n > "$_sf_tmp" 2>/dev/null
    if [ -s "$_sf_tmp" ]; then
        mv -f "$_sf_tmp" "$SFMODE_CACHE" 2>/dev/null
        chmod 644 "$SFMODE_CACHE" 2>/dev/null
        return 0
    fi
    rm -f "$_sf_tmp" 2>/dev/null
    return 1
}

current_res() {
    CUR_W=0
    CUR_H=0
    _cr=$(dumpsys display 2>/dev/null | tr ',' ' ' | awk '
        /real [0-9]+ x [0-9]+/ {
            for (i = 1; i <= NF; i++) {
                if ($i == "real" && $(i+2) == "x" && $(i+1) ~ /^[0-9]+$/ && $(i+3) ~ /^[0-9]+$/) {
                    print $(i+1), $(i+3); exit
                }
            }
        }')
    case "$_cr" in
        *" "*)
            CUR_W=${_cr%% *}
            CUR_H=${_cr#* }
            ;;
    esac
}

# 按刷新率取整值查找 SF mode id，当前分辨率优先；成功返回 0 并设置 SF_MODE_ID
sf_mode_lookup() {
    SF_MODE_ID=""
    _lhz=$1
    if [ ! -s "$SFMODE_CACHE" ]; then
        scan_sf_modes || return 1
    fi
    current_res
    SF_MODE_ID=$(awk -F: -v want="$_lhz" -v cw="$CUR_W" -v ch="$CUR_H" '
        {
            id = $1; w = $2; h = $3; f = $4 + 0
            if (f != want + 0) next
            if (cw > 0 && w == cw && h == ch) { best = id; exit }
            if (best == "") best = id
        }
        END { if (best != "") print best }
    ' "$SFMODE_CACHE" 2>/dev/null)
    [ -n "$SF_MODE_ID" ]
}

sf_set_id() {
    _sid=$1
    case "$_sid" in ''|*[!0-9]*) return 1 ;; esac
    command -v service >/dev/null 2>&1 || return 1
    usleep "$SF_STEP_US" 2>/dev/null || sleep 0.05 2>/dev/null
    _so=$(service call SurfaceFlinger 1035 i32 "$_sid" 2>&1)
    case "$_so" in
        *rror*|*xception*) return 1 ;;
        *Parcel*) return 0 ;;
    esac
    return 1
}

apply_sf_hz() {
    sf_mode_lookup "$1" || return 1
    sf_set_id "$SF_MODE_ID"
}

# ---------- 显示模式解析 / 缓存 ----------
# 从 dumpsys display 解析全部物理模式，输出候选 "W H"（当前分辨率优先，其次其它分辨率），
# 仅保留与目标刷新率相差 ±1.5Hz 的档位；目标档位不存在时退回最接近的档位。
get_mode_candidates() {
    dumpsys display 2>/dev/null | tr ',' ' ' | awk -v want="$1" '
        function abs(x) { return x < 0 ? -x : x }
        /real [0-9]+ x [0-9]+/ {
            if (cw == 0) {
                for (i = 1; i <= NF; i++) {
                    if ($i == "real" && $(i+2) == "x" && $(i+1) ~ /^[0-9]+$/ && $(i+3) ~ /^[0-9]+$/) {
                        cw = $(i+1) + 0; ch = $(i+3) + 0;
                    }
                }
            }
        }
        /refreshRate=/ && /width=/ {
            w = 0; h = 0; r = 0;
            for (i = 1; i <= NF; i++) {
                if ($i ~ /^width=/) {
                    w = $i; sub(/^width=/, "", w); gsub(/[^0-9]/, "", w); w += 0
                } else if ($i ~ /^height=/) {
                    h = $i; sub(/^height=/, "", h); gsub(/[^0-9]/, "", h); h += 0
                } else if ($i ~ /^refreshRate=/) {
                    r = $i; sub(/^refreshRate=/, "", r); gsub(/[^0-9.]/, "", r)
                }
            }
            if (w > 0 && h > 0 && (r + 0) > 0) {
                n++; mw[n] = w; mh[n] = h; mr[n] = r + 0; rs[n] = r
            }
        }
        END {
            if (n == 0) exit 1
            bestd = 9999
            for (i = 1; i <= n; i++) {
                d = abs(mr[i] - want)
                if (d < bestd) bestd = d
            }
            tol = bestd < 1.5 ? 1.5 : bestd + 0.01
            if (cw > 0) {
                for (i = 1; i <= n; i++) {
                    if (mw[i] == cw && mh[i] == ch && abs(mr[i] - want) <= tol) {
                        print mw[i], mh[i], rs[i]
                    }
                }
            }
            for (i = 1; i <= n; i++) {
                if (!(cw > 0 && mw[i] == cw && mh[i] == ch) && abs(mr[i] - want) <= tol) {
                    print mw[i], mh[i], rs[i]
                }
            }
            exit 0
        }'
}

cache_get() {
    CACHE_WH=""
    [ -f "$MODECACHE" ] || return 1
    while IFS='=' read -r _ck _cv; do
        if [ "$_ck" = "$1" ] && [ -n "$_cv" ]; then
            # 需要完整的 "W H 实际刷新率"；旧缓存只有 "W H" 时视为未命中，让上层重新解析
            _cr=${_cv#* }
            _c2=${_cr%% *}
            _c3=${_cr#* }
            if [ "$_c2" != "$_cr" ] && [ -n "$_c2" ] && [ -n "$_c3" ]; then
                case "$_c3" in
                    *" "*) ;;
                    *) CACHE_WH=$_cv; return 0 ;;
                esac
            fi
        fi
    done < "$MODECACHE" 2>/dev/null
    return 1
}

cache_put() {
    mkdir -p "$EGSC_DIR" 2>/dev/null
    if [ -f "$MODECACHE" ]; then
        grep -v "^$1=" "$MODECACHE" > "$MODECACHE.tmp" 2>/dev/null
    else
        : > "$MODECACHE.tmp"
    fi
    echo "$1=$2" >> "$MODECACHE.tmp"
    mv "$MODECACHE.tmp" "$MODECACHE" 2>/dev/null
}

cache_del() {
    [ -f "$MODECACHE" ] || return 0
    grep -v "^$1=" "$MODECACHE" > "$MODECACHE.tmp" 2>/dev/null
    mv "$MODECACHE.tmp" "$MODECACHE" 2>/dev/null
}

# 执行主力锁定：
#   1) 优先 SurfaceFlinger 1035 直接切到面板 mode id（高刷/超频档必须；普通档也先切）
#   2) 普通档（或 SF 不可用时兜底）继续 cmd display set-user-preferred-display-mode W H hz
apply_display_mode() {
    _ahz=$1
    _ok=0
    if apply_sf_hz "$_ahz"; then
        _ok=1
    fi
    # 高刷档 SF 已成功时不再调用 cmd display（对 >120 档常返回成功但不生效，且多一次 Java 进程开销）；
    # 普通档仍调用以同步系统 preferred mode，SF 不可用时也作为兜底。
    if [ "$_ahz" -le 120 ] || [ "$_ok" != "1" ]; then
        if cache_get "$_ahz"; then
            # 缓存里带 dumpsys 中的实际刷新率（可能是 164.99998 这类小数），
            # 原样传给 cmd，避免整数 165 与系统模式浮点值不完全相等导致设置失败
            _out=$(cmd display set-user-preferred-display-mode $CACHE_WH 2>&1)
            _rc=$?
            if [ "$_rc" -eq 0 ] && [ -z "$_out" ]; then
                return 0
            fi
            cache_del "$_ahz"
        fi
        _cands=$(get_mode_candidates "$_ahz")
        if [ -n "$_cands" ]; then
            while IFS=' ' read -r _cw _ch _cr; do
                [ -n "$_cw" ] && [ -n "$_ch" ] || continue
                [ -n "$_cr" ] || _cr=$_ahz
                case "$_cw|$_ch" in *[!0-9|]*) continue ;; esac
                _out=$(cmd display set-user-preferred-display-mode "$_cw" "$_ch" "$_cr" 2>&1)
                _rc=$?
                if [ "$_rc" -eq 0 ] && [ -z "$_out" ]; then
                    cache_put "$_ahz" "$_cw $_ch $_cr"
                    return 0
                fi
            done <<EOF
$_cands
EOF
        fi
    fi
    [ "$_ok" = "1" ] || return 1
    return 0
}

# ---------- 高刷/超频档（Astra MaxRefresh 方式） ----------
# 只做 Astra 的两件事，避免反复写档位键被 ColorOS 刷新率服务当成配置变化（表现就是 165 掉回 120 再被拉回）：
#   1) 放宽系统范围：peak_refresh_rate=240.0 / min_refresh_rate=10.0（值不同才写，清掉旧版残留的 user_refresh_rate）
#   2) SurfaceFlinger 1035 直接切：先回同分辨率原生基准档（≤120 最大档，如 120），再按档位升序逐档切到目标（如 144→165）
widen_oc_range() {
    _wcur=$(settings get system peak_refresh_rate 2>/dev/null | tr -d ' \r\n')
    [ "$_wcur" = "$OC_PEAK_RATE" ] || settings put system peak_refresh_rate "$OC_PEAK_RATE" >/dev/null 2>&1
    _wcur=$(settings get system min_refresh_rate 2>/dev/null | tr -d ' \r\n')
    [ "$_wcur" = "$OC_MIN_RATE" ] || settings put system min_refresh_rate "$OC_MIN_RATE" >/dev/null 2>&1
    # 旧版普通档会写 user_refresh_rate=120.0，留着会让系统把面板拉回 120，这里清掉一次
    _wcur=$(settings get system user_refresh_rate 2>/dev/null | tr -d ' \r\n')
    case "$_wcur" in ''|null|0) ;; *) settings delete system user_refresh_rate >/dev/null 2>&1 ;; esac
}

apply_oc_sf() {
    _ohz=$1
    [ -s "$SFMODE_CACHE" ] || scan_sf_modes >/dev/null 2>&1
    current_res
    _obase_id=""
    _obase_hz=0
    _otarget_id=""
    _osteps=""
    if [ -s "$SFMODE_CACHE" ]; then
        while IFS=: read -r _oid _ow _oh _of; do
            [ -n "$_oid" ] || continue
            [ "$_ow" = "$CUR_W" ] && [ "$_oh" = "$CUR_H" ] || continue
            case "$_of" in ''|*[!0-9]*) continue ;; esac
            if [ "$_of" -le 120 ] && [ "$_of" -gt "$_obase_hz" ]; then
                _obase_hz=$_of
                _obase_id=$_oid
            fi
            if [ "$_of" -gt 120 ] && [ "$_of" -le "$_ohz" ]; then
                _osteps="$_osteps $_of:$_oid"
            fi
            if [ "$_of" -eq "$_ohz" ] && [ -z "$_otarget_id" ]; then
                _otarget_id=$_oid
            fi
        done < "$SFMODE_CACHE"
    fi
    if [ -z "$_otarget_id" ]; then
        # 模式表没有目标档：退回原 SF 直切 / cmd display 兜底
        apply_display_mode "$_ohz"
        return $?
    fi
    if [ -n "$_obase_id" ]; then
        sf_set_id "$_obase_id" || true
    fi
    # 高于原生上限的档位按刷新率升序逐档切换（如 144→165），避免一步跳档被面板/系统拒绝
    if [ -n "$_osteps" ]; then
        _oseq=$(printf '%s\n' $_osteps | sort -t: -k1,1n | awk -F: '{print $2}')
        for _oid in $_oseq; do
            [ "$_oid" = "$_otarget_id" ] && break
            sf_set_id "$_oid" || true
        done
    fi
    sf_set_id "$_otarget_id"
}

apply_hz_high() {
    widen_oc_range
    apply_oc_sf "$1"
}

apply_hz() {
    _hz=$1
    if [ "$_hz" -gt 120 ]; then
        apply_hz_high "$_hz"
        return $?
    fi
    _f="${_hz}.0"
    _ext=0;   [ "$_hz" -gt 120 ] && _ext=1
    _oem=3;   [ "$_hz" -le 60 ] && _oem=2
    _mp=1;    [ "$_hz" -le 60 ] && _mp=2

    # 各 settings put 都是独立的 app_process 启动，串行会累积 1~2 秒延迟；
    # 改为全部后台并行，同时并发下发主力 cmd display，最后只 wait 本次启动的 pid。
    _pids=""
    settings put global app_extreme_high_refresh_switch "$_ext" >/dev/null 2>&1 &
    _pids="$_pids $!"
    for _k in $OEM_KEYS; do
        settings put secure "$_k" "$_oem" >/dev/null 2>&1 &
        _pids="$_pids $!"
    done
    settings put secure oplus_customize_min_refresh_rate "$_mp" >/dev/null 2>&1 &
    _pids="$_pids $!"
    settings put secure oplus_customize_peak_refresh_rate "$_mp" >/dev/null 2>&1 &
    _pids="$_pids $!"
    settings put system min_refresh_rate "$_f" >/dev/null 2>&1 &
    _pids="$_pids $!"
    settings put system peak_refresh_rate "$_f" >/dev/null 2>&1 &
    _pids="$_pids $!"
    settings put system user_refresh_rate "$_f" >/dev/null 2>&1 &
    _pids="$_pids $!"

    apply_display_mode "$_hz"
    _rc=$?
    for _p in $_pids; do
        wait "$_p" 2>/dev/null
    done
    return $_rc
}

# ---------- 严格重复下发：核对设置项是否被系统改写 ----------
enforce_hz() {
    _ehz=$1
    # 高刷/超频档（Astra 方式）：不再每周期校验/重写 OEM 与解锁键，也不再整套写 settings；
    # 那些周期写入会被 ColorOS 刷新率服务当成配置变化，把面板拉回 120 再被 SF 拉回 165。
    if [ "$_ehz" -gt 120 ]; then
        _pk=$(settings get system peak_refresh_rate 2>/dev/null | tr -d ' \r\n')
        _mn=$(settings get system min_refresh_rate 2>/dev/null | tr -d ' \r\n')
        if [ "$_pk" != "$OC_PEAK_RATE" ] || [ "$_mn" != "$OC_MIN_RATE" ]; then
            apply_hz_high "$_ehz"
            log_line "REPAIR hz=$_ehz（高刷范围被改写，已重新放宽并切换）"
        else
            # 范围正常：只轻量重发 SF 模式（同模式设置无副作用），不碰任何 settings
            if ! apply_display_mode "$_ehz"; then
                log_line "FAIL display mode hz=$_ehz"
                return 1
            fi
        fi
        return 0
    fi
    _ef="${_ehz}.0"
    _eext=0; [ "$_ehz" -gt 120 ] && _eext=1
    _eoem=3; [ "$_ehz" -le 60 ] && _eoem=2
    _emp=1;  [ "$_ehz" -le 60 ] && _emp=2
    # 高刷/超频档：期望的设置是放宽后的范围（peak=240 / min=10），不是目标刷新率本身
    if [ "$_ehz" -gt 120 ]; then
        _efmin=$OC_MIN_RATE
        _efpeak=$OC_PEAK_RATE
    else
        _efmin=$_ef
        _efpeak=$_ef
    fi
    _drift=0

    # 三组 settings list 也并行执行（各自是 app_process，串行会阻塞守护约 1 秒）
    _enf_sys="$EGSC_DIR/.refresh.enf.sys"
    _enf_sec="$EGSC_DIR/.refresh.enf.sec"
    _enf_glo="$EGSC_DIR/.refresh.enf.glo"
    settings list system > "$_enf_sys" 2>/dev/null &
    _ep1=$!
    settings list secure > "$_enf_sec" 2>/dev/null &
    _ep2=$!
    settings list global > "$_enf_glo" 2>/dev/null &
    _ep3=$!
    wait "$_ep1" 2>/dev/null
    wait "$_ep2" 2>/dev/null
    wait "$_ep3" 2>/dev/null
    _sys=$(cat "$_enf_sys" 2>/dev/null)
    _blob="
$_sys
"
    case "$_blob" in *"
min_refresh_rate=$_efmin
"*) ;; *) _drift=1 ;; esac
    case "$_blob" in *"
peak_refresh_rate=$_efpeak
"*) ;; *) _drift=1 ;; esac
    if [ "$_ehz" -le 120 ]; then
        case "$_blob" in *"
user_refresh_rate=$_ef
"*) ;; *) _drift=1 ;; esac
    fi

    _sec=$(cat "$_enf_sec" 2>/dev/null)
    _blob="
$_sec
"
    case "$_blob" in *"
oplus_customize_min_refresh_rate=$_emp
"*) ;; *) _drift=1 ;; esac
    case "$_blob" in *"
oplus_customize_peak_refresh_rate=$_emp
"*) ;; *) _drift=1 ;; esac
    for _ok in $OEM_KEYS; do
        case "$_blob" in *"
${_ok}=$_eoem
"*) ;; *) _drift=1 ;; esac
    done

    _glo=$(cat "$_enf_glo" 2>/dev/null)
    rm -f "$_enf_sys" "$_enf_sec" "$_enf_glo" 2>/dev/null
    _blob="
$_glo
"
    case "$_blob" in *"
app_extreme_high_refresh_switch=$_eext
"*) ;; *) _drift=1 ;; esac

    if [ "$_drift" = "1" ]; then
        apply_hz "$_ehz"
        log_line "REPAIR hz=$_ehz（检测到设置被系统改写，已整套重写）"
    else
        if ! apply_display_mode "$_ehz"; then
            log_line "FAIL display mode hz=$_ehz"
            return 1
        fi
    fi
    return 0
}

# ---------- 超频逐档升降 ----------
# 面板全部刷新率档位（整数去重，升序）：dumpsys display + SurfaceFlinger 模式表合并
panel_rates() {
    {
        dumpsys display 2>/dev/null | tr ', ' '\n\n' | awk '
            /^refreshRate=/ {
                v = $0; sub(/^refreshRate=/, "", v); gsub(/[^0-9.]/, "", v);
                n = int(v + 0.5);
                if (n >= 20 && n <= 300) print n;
            }'
        if [ ! -s "$SFMODE_CACHE" ]; then
            scan_sf_modes >/dev/null 2>&1 || true
        fi
        if [ -s "$SFMODE_CACHE" ]; then
            awk -F: '{ n = int($4 + 0); if (n >= 20 && n <= 300) print n }' "$SFMODE_CACHE"
        fi
    } | sort -n -u
}

# 输出从 prev 到 target 的逐档序列（包含 target，不包含 prev）
build_ramp_steps() {
    _rp=$1; _rt=$2
    {
        panel_rates
        printf '%s\n%s\n%s\n%s\n%s\n%s\n' "$CFG_ACTIVE" "$CFG_IDLE" "$CFG_GAME" "$CFG_FACTORY" "$_rp" "$_rt"
    } | awk '$1 >= 20 && $1 <= 300 { print $1 }' | sort -n -u | awk -v p="$_rp" -v t="$_rt" '
        { r[++n] = $1; if ($1 == p) pi = n; if ($1 == t) ti = n }
        END {
            if (!pi || !ti || pi == ti) exit 1
            if (ti > pi) { for (i = pi + 1; i <= ti; i++) print r[i] }
            else { for (i = pi - 1; i >= ti; i--) print r[i] }
        }'
}

# 应用目标刷新率：若切换涉及超频档（target>出厂 或 prev>出厂），按面板档位逐档升降，
# 每步间隔 RAMP_STEP_SLEEP（默认 0.7s=700ms）；否则直接写入。
# $1=target $2=prev $3=state $4=pkg
apply_transition() {
    _tt=$1
    _tp=$2
    _ts=$3
    _tpkg=$4
    is_hz "$_tt" || return 1
    # 目标为高刷/超频档：按 Astra 方式一次性切换（放宽范围 + SF 原生档→逐档目标），
    # 不再逐档写 settings / 等 0.7s，避免切换过程与系统刷新率服务互相拉扯
    if [ "$_tt" -gt 120 ]; then
        if apply_hz_high "$_tt"; then
            write_state "$_ts" "$_tt" "$_tpkg"
            write_applied "$_tt"
            return 0
        fi
    fi
    _oc=0
    [ "$_tt" -gt "$CFG_FACTORY" ] && _oc=1
    if is_hz "${_tp:-}"; then
        [ "$_tp" -gt "$CFG_FACTORY" ] && _oc=1
    fi
    if [ "$_oc" = "1" ] && is_hz "${_tp:-}" && [ "$_tp" != "$_tt" ]; then
        _steps=$(build_ramp_steps "$_tp" "$_tt")
        if [ -n "$_steps" ]; then
            _dir=down
            [ "$_tt" -gt "$_tp" ] && _dir=up
            log_line "RAMP-$_dir $_tp->$_tt（超频逐档，步进 ${RAMP_STEP_SLEEP}s）"
            _first=1
            while IFS= read -r _step; do
                case "$_step" in ''|*[!0-9]*) continue ;; esac
                if [ "$_first" != "1" ]; then
                    sleep "$RAMP_STEP_SLEEP"
                fi
                if ! apply_hz "$_step"; then
                    log_line "FAIL RAMP step=$_step -> $_tt（显示模式设置失败）"
                fi
                write_state "$_ts" "$_step" "$_tpkg"
                log_line "RAMP step=$_step -> $_tt"
                _first=0
            done <<EOF
$_steps
EOF
            write_applied "$_tt"
            return 0
        fi
    fi
    if ! apply_hz "$_tt"; then
        log_line "FAIL apply hz=$_tt（显示模式设置失败）"
    fi
    write_state "$_ts" "$_tt" "$_tpkg"
    write_applied "$_tt"
    return 0
}

# ---------- 前台应用 / 指定应用 / 游戏默认 ----------
# 读取 App 写入的前台状态；超过 FG_TTL_MS 未刷新则视为无效
# 读取 App 写入的前台状态；格式 "<时间戳> <pkg> <game 0/1>"
# 新版 App 写墙钟毫秒（System.currentTimeMillis），同时兼容旧版 elapsedRealtime 毫秒；
# 超过 FG_TTL_MS 未刷新则视为无效。诊断信息只在状态变化时记一条日志，避免刷屏。
fg_diag() {
    [ "${_fg_diag_last:-}" = "$1" ] && return 0
    _fg_diag_last=$1
    log_line "FG $1"
}

# 墙钟毫秒：以 /proc/uptime 为基准缓存与系统时间的偏移，避免每轮 fork date
wall_ms() {
    uptime_ms
    if [ -z "${_wall_off_ms:-}" ] || [ $((UPTIME_MS - ${_wall_sync_ms:-0})) -ge 600000 ]; then
        _ds=$(date +%s 2>/dev/null)
        case "$_ds" in ''|*[!0-9]*) _ds=0 ;; esac
        [ "$_ds" -gt 0 ] || return 1
        _wall_off_ms=$((_ds * 1000 - UPTIME_MS))
        _wall_sync_ms=$UPTIME_MS
    fi
    WALL_MS=$((UPTIME_MS + _wall_off_ms))
    return 0
}

try_fg_file() {
    _tf=$1
    [ -r "$_tf" ] || return 1
    _fts=""; _fp=""; _fg=""
    IFS=' ' read -r _fts _fp _fg < "$_tf" 2>/dev/null
    case "$_fts" in ''|*[!0-9]*) return 1 ;; esac
    case "$_fp" in ''|*[!A-Za-z0-9_.]*) return 1 ;; esac
    _fresh=0
    if wall_ms; then
        _age=$((WALL_MS - _fts))
        if [ "$_age" -ge -3000 ] && [ "$_age" -le "$FG_TTL_MS" ]; then
            _fresh=1
        elif [ "$_age" -lt -3000 ] || [ "$_age" -gt 600000 ]; then
            # 兼容旧版 App 的 elapsedRealtime 毫秒时间戳（与 /proc/uptime 同源）
            uptime_ms
            _uage=$((UPTIME_MS - _fts))
            if [ "$_uage" -ge -2000 ] && [ "$_uage" -le "$FG_TTL_MS" ]; then
                _fresh=1
            fi
        fi
    fi
    [ "$_fresh" = "1" ] || return 1
    FG_PKG=$_fp
    FG_FRESH=1
    case "$_fg" in 1) FG_GAME=1 ;; *) FG_GAME=0 ;; esac
    return 0
}

read_fg() {
    FG_PKG=""
    FG_GAME=0
    FG_FRESH=0
    _fg_ok=0
    if [ -n "$FG_FILE" ]; then
        try_fg_file "$FG_FILE" && _fg_ok=1
    else
        # 优先模块目录（App 同步写入，root 必然可读），其次 App 私有目录（兼容旧版 App）
        if try_fg_file "$EGSC_DIR/foreground.state" \
            || try_fg_file /data/data/com.egsc.scheduler/files/foreground.state \
            || try_fg_file /data/user/0/com.egsc.scheduler/files/foreground.state; then
            _fg_ok=1
        fi
    fi
    uptime_ms
    if [ "$_fg_ok" = "1" ]; then
        # 记录已确认的游戏包名，供状态文件短暂过期时 dumpsys 兜底继续按游戏处理
        if [ "$FG_GAME" = "1" ] && { [ "$FG_PKG" != "${_last_fg_pkg:-}" ] || [ "${_last_fg_game:-0}" != "1" ]; }; then
            mkdir -p "$EGSC_DIR" 2>/dev/null
            grep -qxF -- "$FG_PKG" "$GAMEF" 2>/dev/null || echo "$FG_PKG" >> "$GAMEF" 2>/dev/null
        fi
        _last_fg_pkg=$FG_PKG
        _last_fg_game=$FG_GAME
        _last_fg_ms=$UPTIME_MS
        fg_diag "ok pkg=$FG_PKG game=$FG_GAME"
        return 0
    fi
    # 状态文件缺失/短暂过期：先沿用最近有效值几秒，避免 App 写文件或心跳抖动导致瞬间掉档
    if [ -n "${_last_fg_pkg:-}" ] && [ $((UPTIME_MS - ${_last_fg_ms:-0})) -le 5000 ]; then
        FG_PKG=$_last_fg_pkg
        FG_GAME=$_last_fg_game
        FG_FRESH=1
        fg_diag "hold pkg=$FG_PKG"
        return 0
    fi
    # 仍无前台状态：用系统当前焦点应用兜底（每 2 秒最多一次；取到的只有包名，游戏标记仍以 App 为准），
    # 保证指定应用刷新率不依赖 App 服务持续写状态
    if [ $((UPTIME_MS - ${_fg_probe_ms:-0})) -ge 2000 ]; then
        _fg_probe_ms=$UPTIME_MS
        _fpkg=$(dumpsys activity activities 2>/dev/null \
            | grep -E 'topResumedActivity=|mResumedActivity:' | tail -n 1 \
            | sed -nE 's/.*ActivityRecord\{[^ ]+ (u[0-9]+ )?([^ /}]+)\/.*/\2/p')
        case "$_fpkg" in
            ''|*[!A-Za-z0-9_.]*) _fpkg="" ;;
        esac
        if [ -n "$_fpkg" ]; then
            FG_PKG=$_fpkg
            FG_GAME=0
            # 状态文件短暂过期时：仍与上次游戏包一致，或命中已记录的游戏包，保持游戏默认不回落闲置档
            if [ "$_fpkg" = "${_last_fg_pkg:-}" ] && [ "${_last_fg_game:-0}" = "1" ]; then
                FG_GAME=1
            elif [ -f "$GAMEF" ] && grep -qxF -- "$_fpkg" "$GAMEF" 2>/dev/null; then
                FG_GAME=1
            elif [ -f "$EGSC_DIR/games.list" ] && grep -qxF -- "$_fpkg" "$EGSC_DIR/games.list" 2>/dev/null; then
                FG_GAME=1
            fi
            FG_FRESH=1
            _last_fg_pkg=$_fpkg
            _last_fg_game=$FG_GAME
            _last_fg_ms=$UPTIME_MS
            fg_diag "focus pkg=$_fpkg game=$FG_GAME"
            return 0
        fi
    fi
    # 长时间完全拿不到前台状态：清缓存，按无前台处理
    if [ -n "${_last_fg_ms:-}" ] && [ $((UPTIME_MS - _last_fg_ms)) -gt 15000 ]; then
        _last_fg_pkg=""
        _last_fg_game=0
    fi
    fg_diag "none"
    return 0
}

find_app_override() {
    APP_OVERRIDE=""
    [ -n "${1:-}" ] && [ -f "$APPS" ] || return 0
    while IFS='=' read -r _apk _ahz; do
        [ "$_apk" = "$1" ] || continue
        case "$_ahz" in ''|*[!0-9]*) continue ;; esac
        if is_hz "$_ahz"; then
            APP_OVERRIDE=$_ahz
            return 0
        fi
    done < "$APPS" 2>/dev/null
    return 0
}

# 计算目标档位：指定应用 > 游戏默认 > 活动/闲置
# 输出全局：TARGET_HZ / TARGET_STATE / TARGET_PKG
compute_target() {
    TARGET_HZ=""
    TARGET_STATE=""
    TARGET_PKG=""
    read_fg
    if [ "$FG_FRESH" = "1" ]; then
        find_app_override "$FG_PKG"
        if [ -n "$APP_OVERRIDE" ]; then
            TARGET_HZ=$APP_OVERRIDE
            TARGET_STATE=app
            TARGET_PKG=$FG_PKG
            return 0
        fi
        if [ "$FG_GAME" = "1" ] && is_hz "$CFG_GAME"; then
            TARGET_HZ=$CFG_GAME
            TARGET_STATE=game
            TARGET_PKG=$FG_PKG
            return 0
        fi
    fi
    uptime_ms
    _now=$UPTIME_MS
    _tms=${_last_touch_ms:-0}
    if [ -r "$TOUCHF" ]; then
        _tr=""
        IFS= read -r _tr < "$TOUCHF" 2>/dev/null
        case "$_tr" in ''|*[!0-9]*) ;; *) [ "$_tr" -gt 0 ] && _tms=$_tr ;; esac
    fi
    _last_touch_ms=$_tms
    _age=$((_now - _tms))
    if [ "$_tms" -gt 0 ] && [ "$_age" -ge -1000 ] && [ "$_age" -le "$ACTIVE_HOLD_MS" ]; then
        TARGET_STATE=active
        TARGET_HZ=$CFG_ACTIVE
    else
        TARGET_STATE=idle
        TARGET_HZ=$CFG_IDLE
    fi
    return 0
}

# ---------- 恢复系统自动刷新率（Kin hz<=0 自动档） ----------
reset_auto() {
    _pmax=$(dumpsys display 2>/dev/null | tr ',' ' ' | awk '
        /refreshRate=/ && /width=/ {
            r = 0;
            for (i = 1; i <= NF; i++) {
                if ($i ~ /^refreshRate=/) {
                    r = $i; sub(/^refreshRate=/, "", r); gsub(/[^0-9.]/, "", r); r += 0
                }
            }
            if (r > m) m = r
        }
        END { if (m < 60) m = 165; printf "%d", int(m + 0.5) }')
    case "$_pmax" in ''|*[!0-9]*) _pmax=165 ;; esac

    for _k in $OEM_KEYS; do
        settings put secure "$_k" 0 >/dev/null 2>&1
    done
    settings put secure oplus_customize_min_refresh_rate 0 >/dev/null 2>&1
    settings put secure oplus_customize_peak_refresh_rate 0 >/dev/null 2>&1
    settings put global app_extreme_high_refresh_switch 1 >/dev/null 2>&1
    settings put system min_refresh_rate 60.0 >/dev/null 2>&1
    settings put system peak_refresh_rate "${_pmax}.0" >/dev/null 2>&1
    settings delete system user_refresh_rate >/dev/null 2>&1
    cmd display clear-user-preferred-display-mode >/dev/null 2>&1
    # 若之前用 SurfaceFlinger 直接锁定过高刷/超频模式，先切回原生 120/60 基准再交还系统
    apply_sf_hz 120 2>/dev/null || apply_sf_hz 60 2>/dev/null || true
}

# ---------- 输入事件监听（更新最近一次输入时间戳） ----------
# 解析触摸屏设备：读 /proc/bus/input/devices，挑出 ABS 位图含 ABS_MT_POSITION_X(53) 的设备。
# 不用 getevent -pl：真机上它打印完设备信息后不会退出，管道/命令替换会一直阻塞，
# 导致触摸监听卡死、永远停在闲置档（锁 60）。
touch_devices() {
    _td_pf=${EGSC_INPUT_DEVICES:-/proc/bus/input/devices}
    [ -r "$_td_pf" ] || return 1
    _td_res=""
    _td_abs=""
    _td_handlers=""

    _td_has_mt_x() {
        # $1 为 B: ABS= 后的十六进制位图。位图可能按 64 位输出（单段），
        # 也可能按 32 位两段输出（高段在左、低段在右）；分别按位 53 / 高段位 21 判断。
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

run_touchwatch() {
    mkdir -p "$EGSC_DIR" 2>/dev/null
    _ge=${EGSC_GETEVENT:-getevent}
    command -v "$_ge" >/dev/null 2>&1 || exit 1
    echo $$ > "$TPID" 2>/dev/null
    chmod 644 "$TPID" 2>/dev/null
    rm -f "$FIFO" 2>/dev/null
    mkfifo "$FIFO" 2>/dev/null || { rm -f "$TPID"; exit 1; }
    _tdevs=$(touch_devices 2>/dev/null)
    if [ -n "$_tdevs" ]; then
        log_line "触摸监听设备:$_tdevs"
        "$_ge" $_tdevs > "$FIFO" 2>/dev/null &
    else
        # 拿不到设备能力表时退回全设备监听，但事件码白名单仍会过滤掉非触摸事件
        log_line "未识别到触摸屏，退回监听全部输入设备"
        "$_ge" > "$FIFO" 2>/dev/null &
    fi
    _gp=$!
    echo "$_gp" > "$GPIDF" 2>/dev/null
    _tw_last_ms=0
    while IFS= read -r _ln; do
        # getevent 事件行：/dev/input/eventX: 0003 0035 00000123
        # 只认触摸类事件：
        #   EV_ABS(0003) 触摸坐标/压力/追踪ID：0030/0031/0035/0036/0039/003a
        #   EV_KEY(0001) 触摸接触/工具键：014a(BTN_TOUCH)/0145(BTN_TOOL_FINGER)
        # 不再把所有 0003/0001 当触摸，避免加速度计/光线/距离传感器、电源键、音量键等刷新活动时间
        case "$_ln" in
            *": 0003 0030 "*|*": 0003 0031 "*|*": 0003 0035 "*|*": 0003 0036 "*|*": 0003 0039 "*|*": 0003 003a "*|*": 0003 003A "*|*": 0001 014a "*|*": 0001 014A "*|*": 0001 0145 "*)
                ;;
            *) continue ;;
        esac
        uptime_ms
        # 触摸报点很密，节流到 120ms 写一次时间戳，降低磁盘写入与误判
        if [ "$_tw_last_ms" -gt 0 ] && [ $((UPTIME_MS - _tw_last_ms)) -lt 120 ]; then
            continue
        fi
        _tw_last_ms=$UPTIME_MS
        echo "$UPTIME_MS" > "$TOUCHF" 2>/dev/null
    done < "$FIFO"
    rm -f "$FIFO" "$TPID" "$GPIDF" 2>/dev/null
}

# ---------- 常驻守护 ----------
run_daemon() {
    if daemon_alive; then
        exit 0
    fi
    [ -f "$PIDF" ] && ! daemon_alive && rm -f "$PIDF" 2>/dev/null
    mkdir -p "$EGSC_DIR" 2>/dev/null
    clear_logs
    echo $$ > "$PIDF" 2>/dev/null
    chmod 644 "$PIDF" 2>/dev/null

    load_conf
    _last_hz=""
    _prev_hint=$CFG_FACTORY
    if read_applied_fresh; then
        _last_hz=$APPLIED_HZ
        _prev_hint=$APPLIED_HZ
    elif read_state; then
        [ "$ST_HZ" -gt 0 ] && _prev_hint=$ST_HZ
    fi
    _last_key=""
    _last_apply=0
    _last_tw_check=0
    _was_enabled=0
    # 前台状态缓存（状态文件短时不可用时的保护）与 dumpsys 兜底节流
    _last_fg_pkg=""
    _last_fg_game=0
    _last_fg_ms=0
    _fg_probe_ms=0
    # 开机满 60 秒做一次静默复核（仅在 uptime 尚未到点时等待；已过则无需额外动作）
    uptime_ms
    if [ "$UPTIME_MS" -ge "$BOOT_RECHECK_MS" ]; then _boot_recheck=1; else _boot_recheck=0; fi
    log_line "守护启动 pid=$$"

    while [ -d "$MODDIR" ]; do
        load_conf
        if [ "$CFG_ENABLED" != "1" ]; then
            if [ "$_was_enabled" = "1" ]; then
                stop_touchwatch
                reset_auto
                rm -f "$STATE" "$TOUCHF" "$APPLIED" 2>/dev/null
                log_line "配置已关闭，停止监听并恢复系统自动刷新率"
            fi
            break
        fi
        _was_enabled=1

        uptime_ms
        _now=$UPTIME_MS

        # 开机满 60 秒的一次性静默复核：不重启守护/监听，不额外写日志；
        # 把 _last_apply 归零让本轮走已有的 enforce_hz，只有系统真的改写设置才整套重写并记 REPAIR
        if [ "$_boot_recheck" = "0" ] && [ "$_now" -ge "$BOOT_RECHECK_MS" ]; then
            _boot_recheck=1
            _last_apply=0
        fi

        # 触摸监听保活（最多每 5 秒检查一次，避免频繁 fork）
        if [ $((_now - _last_tw_check)) -ge 5000 ]; then
            _last_tw_check=$_now
            if ! touch_alive; then
                start_touchwatch
            fi
        fi

        compute_target
        _key="$TARGET_STATE|$TARGET_HZ|$TARGET_PKG"
        if [ "$_key" != "$_last_key" ]; then
            if [ "$_last_hz" != "$TARGET_HZ" ]; then
                apply_transition "$TARGET_HZ" "$_prev_hint" "$TARGET_STATE" "$TARGET_PKG"
                _oc_tag=""
                [ "$TARGET_HZ" -gt "$CFG_FACTORY" ] && _oc_tag=" OVERCLOCK"
                log_line "SWITCH -> $TARGET_STATE hz=$TARGET_HZ${TARGET_PKG:+ pkg=$TARGET_PKG}${_oc_tag}"
            else
                write_state "$TARGET_STATE" "$TARGET_HZ" "$TARGET_PKG"
                log_line "STATE -> $TARGET_STATE hz=$TARGET_HZ${TARGET_PKG:+ pkg=$TARGET_PKG}"
            fi
            _last_hz=$TARGET_HZ
            _prev_hint=$TARGET_HZ
            _last_key=$_key
            _last_apply=$_now
        else
            if [ "$TARGET_STATE" = "idle" ]; then
                _strict=$STRICT_IDLE_MS
            else
                _strict=$STRICT_ACTIVE_MS
            fi
            if [ $((_now - _last_apply)) -ge "$_strict" ]; then
                enforce_hz "$TARGET_HZ"
                _last_apply=$_now
            fi
        fi
        sleep "$TICK_SLEEP"
    done

    _curpid=""
    [ -f "$PIDF" ] && IFS= read -r _curpid < "$PIDF" 2>/dev/null
    # 只有 PID 文件仍指向本实例（或已被新实例清掉）时才清理，避免误杀新实例的监听/PID 文件
    if [ "$_curpid" = "$$" ] || [ -z "$_curpid" ]; then
        stop_touchwatch
        [ "$_curpid" = "$$" ] && rm -f "$PIDF" 2>/dev/null
    fi
    log_line "守护退出"
}

# ---------- 子命令 ----------
cmd_status() {
    load_conf
    _st=off
    _hz=0
    _pkg=""
    read_state
    if [ -n "$ST_STATE" ] && [ "$ST_HZ" -gt 0 ]; then
        case "$ST_STATE" in active|idle|game|app) _st=$ST_STATE; _hz=$ST_HZ; _pkg=$ST_PKG ;; esac
    fi
    _oc=0
    if [ "$CFG_ENABLED" != "1" ]; then
        _st=off
        _hz=0
        _pkg=""
    elif [ "$_hz" -gt "$CFG_FACTORY" ]; then
        _oc=1
    fi
    echo "enabled=$CFG_ENABLED"
    echo "active_hz=$CFG_ACTIVE"
    echo "idle_hz=$CFG_IDLE"
    echo "game_hz=$CFG_GAME"
    echo "factory_hz=$CFG_FACTORY"
    echo "state=$_st"
    echo "hz=$_hz"
    echo "pkg=$_pkg"
    echo "overclock=$_oc"
    if daemon_alive; then echo "daemon=1"; else echo "daemon=0"; fi
}

cmd_save() {
    load_conf
    _a=${1:-$CFG_ACTIVE}
    _i=${2:-$CFG_IDLE}
    _g=${3:-$CFG_GAME}
    _f=${4:-$CFG_FACTORY}
    is_hz "$_a" || { echo "ERR active_hz=$_a"; exit 2; }
    is_hz "$_i" || { echo "ERR idle_hz=$_i"; exit 2; }
    is_hz "$_g" || { echo "ERR game_hz=$_g"; exit 2; }
    is_hz "$_f" || { echo "ERR factory_hz=$_f"; exit 2; }
    write_conf "$CFG_ENABLED" "$_a" "$_i" "$_g" "$_f"
    if [ "$CFG_ENABLED" = "1" ]; then
        ensure_daemon
    fi
    echo "OK saved active=$_a idle=$_i game=$_g factory=$_f enabled=$CFG_ENABLED"
}

cmd_on() {
    load_conf
    clear_logs
    _a=${1:-$CFG_ACTIVE}
    _i=${2:-$CFG_IDLE}
    _g=${3:-$CFG_GAME}
    _f=${4:-$CFG_FACTORY}
    is_hz "$_a" || { echo "ERR active_hz=$_a"; exit 2; }
    is_hz "$_i" || { echo "ERR idle_hz=$_i"; exit 2; }
    is_hz "$_g" || { echo "ERR game_hz=$_g"; exit 2; }
    is_hz "$_f" || { echo "ERR factory_hz=$_f"; exit 2; }
    write_conf 1 "$_a" "$_i" "$_g" "$_f"
    load_conf

    # 串行应用：先停掉旧守护与输入监听，应用完目标档后再拉起新守护（避免并发写/抢占逐档）
    stop_daemon
    stop_touchwatch

    uptime_ms
    echo "$UPTIME_MS" > "$TOUCHF" 2>/dev/null
    _prev=""
    if read_applied_fresh; then
        _prev=$APPLIED_HZ
    elif read_state && [ "$ST_HZ" -gt 0 ]; then
        _prev=$ST_HZ
    fi
    [ -n "$_prev" ] || _prev=$CFG_FACTORY

    compute_target
    apply_transition "$TARGET_HZ" "$_prev" "$TARGET_STATE" "$TARGET_PKG"
    _oc_tag=""
    [ "$TARGET_HZ" -gt "$CFG_FACTORY" ] && _oc_tag=" OVERCLOCK"
    log_line "SWITCH -> $TARGET_STATE hz=$TARGET_HZ${TARGET_PKG:+ pkg=$TARGET_PKG}${_oc_tag}"
    ensure_daemon
    echo "OK enabled active=$CFG_ACTIVE idle=$CFG_IDLE game=$CFG_GAME factory=$CFG_FACTORY"
}

cmd_off() {
    load_conf
    clear_logs
    write_conf 0 "$CFG_ACTIVE" "$CFG_IDLE" "$CFG_GAME" "$CFG_FACTORY"
    stop_daemon
    stop_touchwatch
    rm -f "$STATE" "$TOUCHF" "$APPLIED" 2>/dev/null
    reset_auto
    echo "OK disabled"
}

cmd_app() {
    _ap=${1:-}
    _ah=${2:-}
    case "$_ap" in ''|*[!A-Za-z0-9_.]*) echo "ERR pkg=$_ap"; exit 2 ;; esac
    case "$_ah" in 0) ;; *)
        is_hz "$_ah" || { echo "ERR hz=$_ah"; exit 2; }
        ;;
    esac
    mkdir -p "$EGSC_DIR" 2>/dev/null
    if [ -f "$APPS" ]; then
        grep -v "^$_ap=" "$APPS" > "$APPS.tmp" 2>/dev/null
    else
        : > "$APPS.tmp"
    fi
    if [ "$_ah" != "0" ]; then
        echo "$_ap=$_ah" >> "$APPS.tmp"
    fi
    mv "$APPS.tmp" "$APPS" 2>/dev/null
    chmod 644 "$APPS" 2>/dev/null
    echo "OK app=$_ap hz=$_ah"
}

# App（RootShell/su 环境）开机调用：把守护与触摸监听重拉到 App 的 root 会话环境（实测 su 环境
# getevent 正常工作，而开机 service.sh 早期环境启动的监听可能读不到输入）。
# 只接管一次、只下发一次；开机 60 秒复核交给常驻守护静默完成，不再排队 force 重复重启/刷日志。
cmd_appboot() {
    load_conf
    clear_logs
    if [ "$CFG_ENABLED" != "1" ]; then
        echo "OK disabled"
        return 0
    fi
    _bid=$(cat /proc/sys/kernel/random/boot_id 2>/dev/null | tr -d ' \r\n')
    _bprev=""
    [ -f "$EGSC_DIR/refresh.appctx" ] && _bprev=$(cat "$EGSC_DIR/refresh.appctx" 2>/dev/null | tr -d ' \r\n')
    # 同一开机内重复调用（服务重建等）不重复重启守护
    if [ -n "$_bid" ] && [ "$_bid" = "$_bprev" ] && daemon_alive; then
        echo "OK appboot already"
        return 0
    fi
    # 重拉守护/触摸监听，使其继承 App root 会话（su）环境
    stop_daemon
    stop_touchwatch
    _prev=""
    if read_state && [ "$ST_HZ" -gt 0 ]; then
        _prev=$ST_HZ
    fi
    [ -n "$_prev" ] || _prev=$CFG_FACTORY
    compute_target
    _try=1
    while [ "$_try" -le 4 ]; do
        apply_hz "$TARGET_HZ" && break
        sleep 2
        _try=$((_try + 1))
    done
    write_state "$TARGET_STATE" "$TARGET_HZ" "$TARGET_PKG"
    write_applied "$TARGET_HZ"
    log_line "APP-BOOT-APPLY -> $TARGET_STATE hz=$TARGET_HZ${TARGET_PKG:+ pkg=$TARGET_PKG}"
    ensure_daemon
    [ -n "$_bid" ] && printf '%s' "$_bid" > "$EGSC_DIR/refresh.appctx" 2>/dev/null
    echo "OK appboot hz=$TARGET_HZ"
}

cmd_boot() {
    load_conf
    clear_logs
    if [ "$CFG_ENABLED" = "1" ]; then
        ensure_daemon
    fi
}

case "${1:-daemon}" in
    status)    cmd_status ;;
    save)      cmd_save "${2:-}" "${3:-}" "${4:-}" "${5:-}" ;;
    on)        cmd_on "${2:-}" "${3:-}" "${4:-}" "${5:-}" ;;
    off)       cmd_off ;;
    app)       cmd_app "${2:-}" "${3:-}" ;;
    boot)      cmd_boot ;;
    appboot)   cmd_appboot ;;
    daemon)    run_daemon ;;
    touchwatch) run_touchwatch ;;
    *)         echo "usage: $0 status | save <a> <i> [g] [f] | on <a> <i> [g] [f] | off | app <pkg> <hz> | boot | appboot | daemon" ; exit 2 ;;
esac
exit 0
