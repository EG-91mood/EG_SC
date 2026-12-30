#!/system/bin/sh
# EG_SC 深度睡眠守护（进程别名 EG_E）
#
# 深度睡眠逻辑复刻自 Mess1on/Soc-Freqcap 的 scripts/deep_sleep.sh（V2.5 Beta6）：
#   - 熄屏放电满 20 秒准备通知白名单，满 60 秒且保护检查通过才请求 force-idle deep；
#     只认实际回读（force=true 且 deep=IDLE），自然 IDLE 不认领；
#   - 成功后按 1 / 5 / 30 / 60 分钟复查（之后每 60 分钟），掉出 IDLE 立刻重新收口；
#     失败后 60 秒重试；每轮最多等 300 秒做维护，不申请唤醒锁/不设唤醒闹钟；
#   - 亮屏（节点优先 + dumpsys 复核/连续 3 次对不上停用节点）、插电、关机/暂停、
#     游戏在前台、正在播放媒体、通话/导航/热点/投屏唤醒锁：一律让路并撤销本轮请求；
#   - 闹钟与提醒：分别核对墙钟/开机时基、各用户下一闹钟、待发记录与用户启动计划；
#     30 分钟内闹钟/提醒（soon）立即让路；普通提醒未确认空闲豁免（reminder/ordinary）
#     只维护名单不再推进；明细不完整/读取失败（unknown）不放行；
#   - 白名单：white= 永久豁免（等同系统「无限制」，深睡关闭也保留），push= 包名[:进程]
#     深睡期间临时加白，退出自动撤销；默认短信应用与正在播放的媒体也会临时加白；
#     首次生成配置按 ds_white.conf 写入本机已安装候选（含微信、QQ），旧配置升级时
#     自动补齐微信/QQ（已安装且未含时，写 builtin_white.base.txt 后不再补，用户删除不塞回）；
#     白名单/推送包同时把 appops 后台限制放开为 allow（ColorOS 睡眠待机不认 AOSP Doze 名单），
#     退出按账本还原；深睡期间每 5 分钟补回被 ROM 清掉的系统白名单；只清理本轮自己加的项；
#   - 所有系统改动先写快照账本（ds_snap.conf：added/dozed/boot），退出、启动、卸载逐项逆操作；
#     unforce 前核对 boot_id 与 force 状态，只撤销本模块发起的强制空闲；
#   - 不冻结任何进程（Soc-Freqcap 已移除墓碑），不改 CPU 频率与调速器。
#
# 配置：/data/adb/EG_SC/dsleep.conf
#   enable=0|1   总开关（默认开启；关闭时不常驻，保留永久豁免并同步系统白名单）
#   white=包名   永久豁免（可多行）
#   push=包名[:进程]  推送白名单（深睡期间临时写入系统 Doze 白名单）
#   nice=包名    保留项，深睡不碰它
#
# 用法（App / guard / service 调用）：
#   sh egsc_deepsleep.sh daemon            常驻守护（由 boot/ensure 拉起）
#   sh egsc_deepsleep.sh boot              开机：还原上次快照、生成配置、同步永久豁免、按开关启动
#   sh egsc_deepsleep.sh ensure            开关为 1 且未运行时拉起；关闭时停止
#   sh egsc_deepsleep.sh get               输出 enable/running/state/phase/alarm/white/push（App 读取）
#   sh egsc_deepsleep.sh set enable 0|1    写开关；1 立即拉起，0 停止并保留永久豁免
#   sh egsc_deepsleep.sh add white|push|nice <pkg[:proc]>
#   sh egsc_deepsleep.sh del white|push|nice <pkg[:proc]>
#   sh egsc_deepsleep.sh stop              TERM 停止守护（trap 退出时 unforce + 撤销临时白名单）+ 快照兜底
#   sh egsc_deepsleep.sh sync | keep | --keep   把 white/push 永久豁免同步进系统 Doze 白名单
#
# 运行日志不落盘（遵循模块统一约定）；状态写入 /data/adb/EG_SC/ds_state。

if [ -n "${EGSC_MODDIR:-}" ]; then
    MODDIR=$EGSC_MODDIR
else
    case "$0" in
        */*) MODDIR=${0%/*} ;;
        *)   MODDIR=$PWD ;;
    esac
fi
EGSC_DIR=${EGSC_DIR:-/data/adb/EG_SC}
CONF_DIR=$EGSC_DIR
RUN_DIR=$CONF_DIR/run
DSLEEP_CONF=$CONF_DIR/dsleep.conf
DS_SNAP=$CONF_DIR/ds_snap.conf
DS_STATE_FILE=$CONF_DIR/ds_state
DS_IDLE_FILE=$RUN_DIR/ds_idle
PIDFILE=$CONF_DIR/ds.pid
DS_EVENT_TMP=$RUN_DIR/ds_event.tmp
EV_FIFO=$RUN_DIR/ds_event.fifo
FG_FILE=$CONF_DIR/foreground.state
CAND=$MODDIR/ds_white.conf
BUILTIN_BASE=$CONF_DIR/builtin_white.base.txt
DS_APP_OPS_LEDGER=$RUN_DIR/ds_appops.saved

SCREEN_OFF_DELAY=20
POLL_INTERVAL=10
DS_ACTIVE_TICK=300
DS_ACTIVE_FALLBACK=30
DS_DOZE_AT=60
DS_DOZE_CHECK_MIN="1 5 30 60"
DS_DOZE_RETRY=60
DS_DOZE_ENABLED=1
ALARM_GUARD_SEC=1800
WHITE_RECHECK_INTERVAL=300
MEDIA_CHECK_INTERVAL=300
MAX_WHITE=167
DS_BL=${DS_BL:-/sys/class/backlight}
DS_FB_BLANK=${DS_FB_BLANK:-/sys/class/graphics/fb0/blank}
DS_POWER_DIR=${DS_POWER_DIR:-/sys/class/power_supply}

log_ds() {
    :
}

# 全局运行态（与 Soc-Freqcap deep_sleep.sh 同名同义）
ds_enabled=0
ds_active=0
ds_screen_off_ts=0
ds_added=""
ds_white_seen=""
ds_alarm_checked=0
ds_alarm_logged=0
ds_alarm_wait=0
ds_alarm_reason=""
ds_alarm_status=unknown
ds_idle=0
ds_phase=waiting
ds_unforce_pending=0
ds_force_boot=''
ds_game_checked=0
ds_state_last=""
ds_quit=0
DS_NICE=""
DS_PUSH=""
DS_WHITE=""
ds_conf_raw=""
ds_doze_sent=0
ds_doze_checked=0
ds_doze_step=0
ds_doze_next=0
ds_wait_sec=0
ds_scr_ok=1
ds_scr_bad=0
ds_scr_checked=0
ds_scr_hold=0
ds_scene_busy=0
ds_power_fresh=0
ds_last_media=0
ds_last_white_check=0
ds_verified=0
ds_wait_pid=""
ds_shut=0
EVW=""
EV_MODE="sleep"
EV_LOG_OK=0
WATCH_LIST=""
BL_NODE=""
for _n in /sys/class/backlight/*/brightness /sys/class/leds/lcd-backlight/brightness; do
    [ -r "$_n" ] && { BL_NODE=$_n; break; }
done

now() { date +%s; }

atomic_write() {
    local f="$1" perm="$2"
    # 管理器可能继承 umask 000；在发布前收紧权限，避免守护读到可写的租约。
    (umask 077; cat >"$f.tmp") 2>/dev/null &&
        chmod "$perm" "$f.tmp" 2>/dev/null &&
        mv -f "$f.tmp" "$f" 2>/dev/null && return 0
    rm -f "$f.tmp" 2>/dev/null
    return 1
}

# ============================ 基础检测 =======================================

ds_proc_start() {
    awk '{print $22}' "/proc/$1/stat" 2>/dev/null
}

# 游戏在前台（熄屏挂机）不进入深睡：读 App 写入的 foreground.state（<wallMs> <pkg> <game>）
ds_game_active() {
    [ -r "$FG_FILE" ] || return 1
    _dgl=""
    IFS= read -r _dgl < "$FG_FILE" 2>/dev/null || true
    set -- $_dgl
    _dgms=${1:-}
    _dgg=${3:-0}
    case "$_dgms" in ''|*[!0-9]*) return 1 ;; esac
    [ "$_dgg" = "1" ] || return 1
    _dgt=$(now) || return 1
    [ $(( _dgt * 1000 - _dgms )) -le 30000 ]
}

ds_screen_node() {
    local b v off=""
    if [ -r "$DS_FB_BLANK" ]; then
        IFS= read -r v < "$DS_FB_BLANK" || v=""
        case "$v" in 0) echo on; return ;; 1|2|3|4) off=off ;; esac
    fi
    for b in "$DS_BL"/*/brightness; do
        [ -r "$b" ] || continue
        IFS= read -r v < "$b" || v=""
        case "$v" in ''|*[!0-9]*) continue ;; esac
        if [ "$v" -gt 0 ]; then echo on; return; fi
        off=off
    done
    echo "$off"
}

ds_probe_stream() {
    timeout 2 "$@" 2>/dev/null
    printf '\n__ds_probe_rc=%s\n' "$?"
}

ds_dumpsys_awake() {
    local src w
    for src in power display; do
        w=$(ds_probe_stream dumpsys "$src" | LC_ALL=C awk '
            { s=tolower($0); gsub(/[ \t\r]/,"",s) }
            /Permission Denial|SecurityException|DUMP TIMEOUT/ { bad=1 }
            # 只认当前唤醒锁，不匹配历史日志。通话、导航和共享任务交给系统。
            s ~ /^mproximitypositive[:=]true$/ || s ~ /^proximity_screen_off_wake_lock/ ||
              (s ~ /^partial_wake_lock/ && s ~ /telecom|incall|voip|navigation|navigat|gnss|gpsprovider|tether|hotspot|mediaprojection|wifidisplay|miracast|screencast/) { busy=1 }
            s ~ /^(mwakefulness|minteractive|mscreenon|mscreenstate|displaypower:state)[:=]/ {
                wake=(s ~ /^mwakefulness[:=]/)
                sub(/^[^=]+=/,"",s); sub(/^[^:]+:/,"",s); sub(/[,;].*/,"",s)
                if (s ~ /^(awake|dreaming|on|on_suspend|true)$/ || (wake && s ~ /^[12]$/)) lit=1
                else if (s ~ /^(asleep|dozing|off|doze|doze_suspend|false)$/ || (wake && s ~ /^[03]$/)) dark=1
                else bad=1
            }
            END { if ($0!="__ds_probe_rc=0") exit 1; if (lit) print "on"; else if (bad) print "unknown"; else if (dark) print (busy ? "busy" : "off") }') || continue
        ds_scene_busy=0
        case "$w" in on) return 0 ;; off) return 1 ;; busy) ds_scene_busy=1; return 1 ;; unknown) return 2 ;; esac
    done
    return 2
}

ds_screen_on() {
    local n t
    if [ "$ds_scr_ok" = "1" ]; then
        n="$(ds_screen_node)"
        case "$n" in
            on)  ds_scr_bad=0; return 0 ;;
            off)
                t=$(now)
                # 刚对不上过：先按亮屏放过一分钟，别在两次复核之间反复进出深睡
                [ "$t" -lt "$ds_scr_hold" ] && return 0
                # 推进或续期时不能复用上一次的熄屏判断。
                [ "${1:-}" != verify ] && [ $((t - ds_scr_checked)) -lt 60 ] && return 1
                # 本轮入口已经流式核对过时，后续只重读背光，避免一轮重复 dump 大型 power。
                [ "${1:-}" = verify ] && [ "${ds_power_fresh:-0}" = 1 ] && [ "$t" -ge "$ds_scr_checked" ] && [ $((t - ds_scr_checked)) -le 2 ] && return 1
                ds_scr_checked=$t
                ds_power_fresh=1
                ds_dumpsys_awake
                case $? in
                  2) ds_scr_checked=0; return 0 ;;
                  0)
                    ds_scr_bad=$((ds_scr_bad + 1))
                    if [ "$ds_scr_bad" -ge 3 ]; then
                        ds_scr_ok=0
                        log_ds "亮屏节点连续 3 次和系统对不上，停用节点改问 dumpsys"
                    fi
                    ds_scr_hold=$((t + 60))
                    return 0
                    ;;
                esac
                ds_scr_bad=0
                return 1
                ;;
        esac
    fi
    ds_dumpsys_awake
    case $? in 1) return 1 ;; *) return 0 ;; esac
}

ds_charging() {
    local d t o s unplugged=0 src result
    for d in "$DS_POWER_DIR"/*; do
        [ -r "$d/online" ] || [ -r "$d/status" ] || continue
        IFS= read -r t 2>/dev/null < "$d/type" || t=""
        if [ -r "$d/online" ] && [ "$t" != Battery ]; then
            IFS= read -r o < "$d/online" || o=""
            [ "$o" = 1 ] && return 0
        fi
        [ -r "$d/status" ] || continue
        IFS= read -r s < "$d/status" || s=""
        s=${s%$'\r'}
        case "$s" in
            Charging|Full|charging|full|Not\ charging|Not\ Charging) return 0 ;;
            Discharging|discharging)
                case "$t:${d##*/}" in Battery:*|*:battery|*:Battery) unplugged=1 ;; esac ;;
        esac
    done
    [ "$unplugged" = 1 ] && return 1
    # 没有可用的电池节点时，先查电池服务，再查电源服务。未知也要暂停。
    for src in battery power; do
        result=$(ds_probe_stream dumpsys "$src" | LC_ALL=C awk '
            { s=tolower($0); gsub(/[ \t\r]/,"",s) }
            /Permission Denial|SecurityException|DUMP TIMEOUT/ { bad=1 }
            s ~ /^(acpowered|usbpowered|wirelesspowered|dockpowered|mispowered|mplugtype)[:=]/ {
                key=s; sub(/[:=].*/,"",key); sub(/^[^:=]+[:=]/,"",s)
                if (s ~ /^(true|[1-9][0-9]*)$/) plugged=1
                else if (s ~ /^(false|0)$/) {
                    if (key=="mispowered" || key=="mplugtype") off=1
                    else unplugged[key]=1
                }
                else bad=1
            }
            s ~ /^status[:=](2|4|5|charging|full|notcharging)$/ { plugged=1 }
            s ~ /^status[:=](3|discharging)$/ { off=1 }
            END {
                if ($0!="__ds_probe_rc=0") exit 1
                if (plugged) print "on"
                else if (!bad && (off || (unplugged["acpowered"] && unplugged["usbpowered"] && unplugged["wirelesspowered"]))) print "off"
            }') || continue
        case "$result" in on) return 0 ;; off) return 1 ;; esac
    done
    return 2
}

# ============================ 配置 ============================================

# 首次生成配置：enable=1，按 ds_white.conf 候选名单给本机已安装应用写 white=
ds_seed_conf() {
    [ -f "$DSLEEP_CONF" ] && return 0
    mkdir -p "$CONF_DIR" 2>/dev/null
    local tmp pkg lab inst
    tmp="$DSLEEP_CONF.tmp.$$"
    {
        echo "# EG_SC 深度睡眠配置（复刻 Soc-Freqcap：enable=1 开启；white=永久豁免；push=推送白名单；nice=保留项）"
        echo "enable=1"
        if [ -f "$CAND" ] && command -v pm >/dev/null 2>&1; then
            inst=$(pm list packages 2>/dev/null | tr -d '\r' | sed 's/^package://' | sort -u)
            if [ -n "$inst" ]; then
                while IFS='=' read -r pkg lab; do
                    case "$pkg" in ''|*[!A-Za-z0-9._]*) continue ;; esac
                    case "$pkg" in *.*) ;; *) continue ;; esac
                    printf '%s\n' "$inst" | grep -Fxq -- "$pkg" && echo "white=$pkg"
                done < "$CAND"
            fi
        fi
    } > "$tmp" 2>/dev/null
    if [ -s "$tmp" ]; then
        mv -f "$tmp" "$DSLEEP_CONF" 2>/dev/null || rm -f "$tmp"
    else
        rm -f "$tmp"
    fi
    chmod 644 "$DSLEEP_CONF" 2>/dev/null
}

# 默认 Doze 白名单补齐（参考 deep-sleep 的 builtin_white_once）：
#   - 新装时 ds_seed_conf 已按 ds_white.conf 写入本机已安装候选（含微信、QQ）；
#   - 旧版升级（配置已存在）：配置里还没有任何 white= 时按 ds_white.conf 全量补；
#     否则只补默认必含的微信 / QQ（已安装且配置未含时）。
#   - 处理完写 builtin_white.base.txt 标记，之后不再自动补；用户在页面删掉的不塞回。
ds_builtin_white_once() {
    local inst pkg last _n=0 _has=0
    [ -f "$BUILTIN_BASE" ] && return 0
    [ -f "$DSLEEP_CONF" ] || return 0
    command -v pm >/dev/null 2>&1 || return 0
    inst="$CONF_DIR/.bwinst.$$"
    { pm list packages 2>/dev/null; pm list packages --user all 2>/dev/null; } \
        | sed -n 's/^package://p' | tr -d '\r' | sort -u > "$inst" 2>/dev/null
    [ -s "$inst" ] || { rm -f "$inst" 2>/dev/null; return 0; }
    grep -q '^[[:space:]]*white[[:space:]]*=' "$DSLEEP_CONF" 2>/dev/null && _has=1
    if [ "$_has" = "0" ] && [ -f "$CAND" ]; then
        while IFS='=' read -r pkg lab; do
            case "$pkg" in ''|*[!A-Za-z0-9._]*) continue ;; esac
            case "$pkg" in *.*) ;; *) continue ;; esac
            grep -Fqx -- "$pkg" "$inst" 2>/dev/null || continue
            last=""; last=$(tail -c 1 "$DSLEEP_CONF" 2>/dev/null)
            [ -n "$last" ] && printf '\n' >> "$DSLEEP_CONF" 2>/dev/null
            printf 'white=%s\n' "$pkg" >> "$DSLEEP_CONF" 2>/dev/null
            _n=$((_n + 1))
        done < "$CAND"
    else
        for pkg in com.tencent.mm com.tencent.mobileqq; do
            grep -Fqx -- "$pkg" "$inst" 2>/dev/null || continue
            if awk -v p="$pkg" '
                /^[[:space:]]*white[[:space:]]*=/ {
                    v=$0; sub(/^[^=]*=/,"",v); sub(/#.*/,"",v); gsub(/[[:space:]]/,"",v)
                    n=split(v,a,","); for(i=1;i<=n;i++) if(a[i]==p) f=1
                }
                END{exit(f?0:1)}' "$DSLEEP_CONF" 2>/dev/null; then
                continue
            fi
            last=""; last=$(tail -c 1 "$DSLEEP_CONF" 2>/dev/null)
            [ -n "$last" ] && printf '\n' >> "$DSLEEP_CONF" 2>/dev/null
            printf 'white=%s\n' "$pkg" >> "$DSLEEP_CONF" 2>/dev/null
            _n=$((_n + 1))
        done
    fi
    rm -f "$inst" 2>/dev/null
    chmod 644 "$DSLEEP_CONF" 2>/dev/null
    printf 'checked=%s\n' "$(now)" | atomic_write "$BUILTIN_BASE" 0644
    ds_conf_raw=""
    [ "$_n" -gt 0 ] && log_ds "已补入默认 Doze 白名单（$_n 项，含微信 / QQ）"
    return 0
}

ds_conf_opt() {
    local k="$1" d="$2" v
    [ -f "$DSLEEP_CONF" ] || { echo "$d"; return 0; }
    v=$(awk -v k="$k" '
        $0 ~ "^[[:space:]]*" k "[[:space:]]*=" {
            v = $0
            sub(/^[^=]*=/, "", v)
            sub(/#.*/, "", v)
            gsub(/[[:space:]]/, "", v)
            print v
            exit
        }' "$DSLEEP_CONF" 2>/dev/null)
    case "$v" in 0|1) echo "$v" ;; *) echo "$d" ;; esac
}

ds_conf_load() {
    local raw
    [ -f "$DSLEEP_CONF" ] || ds_seed_conf
    raw="$(cat "$DSLEEP_CONF" 2>/dev/null)" || { ds_enabled=0; ds_conf_raw=""; return 1; }
    [ "$raw" = "$ds_conf_raw" ] && return 0
    ds_conf_raw="$raw"
    ds_enabled=$(awk '
        /^[[:space:]]*enable[[:space:]]*=/ {
            v = $0
            sub(/^[^=]*=/, "", v)
            sub(/#.*/, "", v)
            gsub(/[[:space:]]/, "", v)
            print v
            exit
        }' "$DSLEEP_CONF" 2>/dev/null)
    [ "$ds_enabled" = "1" ] || ds_enabled=0
    DS_WHITE=$(ds_conf_list white)
    DS_NICE=$(ds_conf_list nice)
    DS_PUSH=$(ds_conf_list push)
    return 0
}

ds_conf_list() {
    awk -v key="$1" '
        $0 ~ "^[[:space:]]*" key "[[:space:]]*=" {
            v = $0
            sub(/^[^=]*=/, "", v)
            sub(/#.*/, "", v)
            gsub(/[[:space:]\r]/, "", v)
            if (v != "") print v
        }' "$DSLEEP_CONF" 2>/dev/null | tr '\n' ',' | sed 's/,$//'
    return 0
}

ds_list_has() {
    case ",$1," in *",$2,"*) return 0 ;; esac
    return 1
}

is_pkg_name() {
    case "$1" in ''|*[!A-Za-z0-9._]*) return 1 ;; esac
    case "$1" in *.*) return 0 ;; esac
    return 1
}

is_push_entry() {
    case "$1" in
        *:*)
            local b p
            b=${1%%:*}; p=${1#*:}
            is_pkg_name "$b" || return 1
            [ -n "$p" ] || return 1
            case "$p" in *[!A-Za-z0-9._-]*) return 1 ;; esac
            return 0 ;;
        *)
            is_pkg_name "$1" ;;
    esac
}

ds_push_pkg_list() {
    echo "$DS_PUSH" | tr ',' '\n' | sed 's/:.*//' | grep -v '^$' | sort -u | tr '\n' ',' | sed 's/,$//'
}

# ============================ Doze 原语 =======================================

ds_white_snapshot() {
    { timeout 3 dumpsys deviceidle whitelist 2>/dev/null; printf '\n__ds_white_rc=%s\n' "$?"; } | awk '
        BEGIN { FS = "[,[:space:]]+" }
        /Permission Denial|SecurityException|DUMP TIMEOUT|Unknown command|timed out/ { bad=1 }
        /^__ds_white_rc=/ || NF==0 { next }
        $1 ~ /^[A-Za-z0-9][A-Za-z0-9_.]*$/ && index($1,".") > 1 { list=list $1 ","; next }
        $2 ~ /^[A-Za-z0-9][A-Za-z0-9_.]*$/ && index($2,".") > 1 { list=list $2 ","; next }
        END { if ($0!="__ds_white_rc=0" || bad) { print "?"; exit 1 }; printf "%s",list }'
}

ds_white_add() {
    local pkg="$1" old="$2"
    [ "$old" != '?' ] || return 1
    case "$pkg" in ''|*[!A-Za-z0-9._]*) return 1 ;; esac
    case ",$old," in *",$pkg,"*) return 0;; esac
    timeout 2 dumpsys deviceidle whitelist "+$pkg" >/dev/null 2>&1
    # 部分 ROM 只认 cmd 这一路；两条都发，幂等。
    timeout 2 cmd deviceidle whitelist "+$pkg" >/dev/null 2>&1
    case " $ds_added " in *" $pkg "*) ;; *) ds_added="$ds_added $pkg" ;; esac
}

ds_white_del() {
    local pkg="$1"
    case ",$DS_WHITE," in *",$pkg,"*) return 0 ;; esac
    timeout 2 dumpsys deviceidle whitelist "-$pkg" >/dev/null 2>&1
    timeout 2 cmd deviceidle whitelist "-$pkg" >/dev/null 2>&1
}

# ============================ 快照 ============================================

ds_snap_write() {
    {
        for p in $ds_added; do echo "added=$p"; done
        # 记下这一轮有没有真的 force-idle 过。退出/崩溃还原时只撤销我们自己
        # 发起的 Doze：无条件 unforce 会把系统自己的（或者别的工具发起的）
        # 深度空闲一起取消，等于替别人反复重置 Doze 状态机。
        echo "dozed=${ds_doze_sent:-0}"
        [ "${ds_doze_sent:-0}" != 1 ] || printf 'boot=%s\n' "$ds_force_boot"
    } | atomic_write "$DS_SNAP" 0644
}

ds_idle_get() {
    local key="$1" src value
    for src in cmd dumpsys dump; do
        value=$({
            if [ "$src" = dump ]; then
                ds_probe_stream dumpsys deviceidle
            else
                ds_probe_stream "$src" deviceidle get "$key"
            fi
        } | LC_ALL=C awk -v key="$key" -v src="$src" '
            function take(v) {
                if (key=="force") {
                    if (v=="TRUE" || v=="1") v="true"
                    else if (v=="FALSE" || v=="0") v="false"
                    else bad=1
                } else if (v !~ /^(ACTIVE|INACTIVE|IDLE_PENDING|SENSING|LOCATING|IDLE|IDLE_MAINTENANCE|MAINTENANCE|QUICK_DOZE_DELAY)$/) bad=1
                if (result!="" && result!=v) bad=1
                result=v
            }
            {
                if ($0 ~ /^__ds_probe_rc=/) next
                s=toupper($0); sub(/^[ \t]+/,"",s); sub(/[ \t\r]+$/,"",s)
                if (!length(s)) next
                if (s ~ /PERMISSION DENIAL|SECURITYEXCEPTION|DUMP TIMEOUT|TIMED OUT|ERROR DUMPING/) bad=1
                gsub(/[ \t]*[:=][ \t]*/,"=",s)
                if (src!="dump" && s !~ /=/) { take(s); next }
                n=split(s,a,/[ \t,]+/)
                for (i=1;i<=n;i++) {
                    if ((key=="force" && a[i] ~ /^MFORCEIDLE=/) || (key=="deep" && a[i] ~ /^M(DEEP)?STATE=/)) {
                        sub(/^[^=]*=/,"",a[i]); take(a[i])
                    } else if (src!="dump") bad=1
                }
            }
            END { if ($0=="__ds_probe_rc=0" && !bad && result!="") print result }') || continue
        [ -n "$value" ] && { echo "$value"; return 0; }
    done
    return 1
}

ds_force_state() { ds_idle_get force; }

ds_idle_clear() {
    ds_idle=0
    if [ -e "$DS_IDLE_FILE" ] || [ -e "$DS_IDLE_FILE.tmp" ]; then
        rm -f "$DS_IDLE_FILE" "$DS_IDLE_FILE.tmp" 2>/dev/null
    fi
}

ds_idle_publish() {
    local up rest start boot
    if [ "$ds_active:$ds_verified:$ds_unforce_pending" = 1:1:0 ] &&
       { [ "$ds_alarm_status" = clear ] || [ "$ds_alarm_status" = future ]; } &&
       read -r up rest < /proc/uptime; then
        up=${up%%.*}
        case "$up" in
            ''|*[!0-9]*) ;;
            *) start=$(ds_proc_start "$$"); boot=$(ds_boot_id)
               if [ -n "$start" ] && [ -n "$boot" ] &&
                  printf 'idle-v1 %s %s %s %s %s %s\n' "$$" "$start" "$boot" "$up" "$ds_doze_sent" "$ds_alarm_status" | atomic_write "$DS_IDLE_FILE" 0600; then
                   ds_idle=1
                   return 0
               fi ;;
        esac
    fi
    ds_idle_clear
}

ds_boot_id() { cat /proc/sys/kernel/random/boot_id 2>/dev/null; }

ds_unforce() {
    local current state src
    ds_idle_clear
    [ "$ds_doze_sent" = 1 ] || return 0
    current=$(ds_boot_id)
    if [ -n "$ds_force_boot" ] && [ -z "$current" ]; then
        ds_unforce_pending=1; return 1
    fi
    if [ -n "$ds_force_boot" ] && [ "$current" != "$ds_force_boot" ]; then
        state=false
    else
        state=$(ds_force_state)
        for src in cmd dumpsys; do
            [ "$state" = true ] || break
            timeout 2 "$src" deviceidle unforce >/dev/null 2>&1
            state=$(ds_force_state)
        done
    fi
    if [ "$state" = false ]; then
        ds_doze_sent=0; ds_unforce_pending=0; ds_force_boot=''
        return 0
    fi
    [ "$ds_unforce_pending" = 1 ] || log_ds "解除强制 Doze 未确认，保留快照重试"
    ds_unforce_pending=1
    return 1
}

ds_snap_finish() {
    if [ "$ds_unforce_pending" = 1 ]; then
        { echo dozed=1; printf 'boot=%s\n' "$ds_force_boot"; } | atomic_write "$DS_SNAP" 0644
        return 1
    fi
    rm -f "$DS_SNAP"
}

ds_snap_restore_if_any() {
    local c="" a added="" dozed="" boot=""
    ds_idle_clear
    ds_appops_restore_if_any
    [ -f "$DS_SNAP" ] || return 0
    while IFS='=' read -r k v; do
        case "$k" in
            constants) c="$v" ;;
            added) [ -n "$v" ] && added="$added $v" ;;
            dozed) dozed="$v" ;;
            boot) boot=$v ;;
        esac
    done <"$DS_SNAP" 2>/dev/null
    if [ "$dozed" = 1 ]; then
        ds_doze_sent=1; ds_force_boot=$boot
        ds_unforce
    fi
    if [ "$c" = "@none" ]; then
        settings delete global device_idle_constants >/dev/null 2>&1
    elif [ -n "$c" ]; then
        settings put global device_idle_constants "$c" >/dev/null 2>&1
    fi
    for a in $added; do ds_white_del "$a"; done
    ds_snap_finish || return 1
    log_ds "检测到上次未正常退出，已按存档还原"
}

# ============================ 媒体 / 共享保护 =================================

ds_media_playing() {
    local rc
    { timeout 2 dumpsys media_session 2>/dev/null; printf '\n__ds_media_rc=%s\n' "$?"; } | LC_ALL=C awk '
        /Permission Denial|SecurityException|DUMP TIMEOUT|timed out/ { bad=1 }
        {
            s=tolower($0); gsub(/[ \t\r]/,"",s)
            # 兼容 Sessions Stack - have N sessions 与 Media Sessions Stack - N sessions。
            if (s ~ /^((media)?sessions?stack-(have)?)?[0-9]+sessions?:?$/ || s ~ /^(mediasessions|sessions|sessioncount)[:=][0-9]+$/) {
                sub(/^[^0-9]*/,"",s); sub(/[^0-9].*/,"",s); count+=s+0; known=1
            }
            # 只有空状态导致歧义时才读音频服务；正在播放、缺会话和超时一律不放行。
            if (s ~ /^(state|playbackstate)[:=]null$/) { if (known) empty++; ambiguous=1 }
            if (s ~ /^(state|playbackstate)[:=]playing/) bad=1
            if (s ~ /playbackstate[{]/) {
                if (s ~ /playbackstate[{].*playbackstate[{]/) bad=1
                seen++
                if (s !~ /playbackstate[{]state=([012]|none(\(0\))?|stopped(\(1\))?|paused(\(2\))?)([,}]|$)/) bad=1
            }
        }
        index($0,"PlaybackState") && index($0,"{state=3") && index($0,"package=") {
            line=$0
            pos=index(line,"package=")
            pkg=substr(line,pos+8)
            split(pkg,x," ")
            sub(/[^A-Za-z0-9._].*$/,"",x[1])
            if (x[1]!="") print x[1]
        }
        END {
            if ($0!="__ds_media_rc=0" || bad || (!known && !seen) || (known && count!=seen+empty)) exit 1
            if (ambiguous) exit 7
        }'
    rc=$?
    # 无媒体会话不代表没有通话、音频导航或直接播放的播放器。
    case "$rc" in 0|7) ;; *) return "$rc" ;; esac
    ds_probe_stream dumpsys audio | LC_ALL=C awk '
        /Permission Denial|SecurityException|DUMP TIMEOUT/ { bad=1 }
        { s=tolower($0); gsub(/[ \t\r]/,"",s) }
        s ~ /^-?((actual|requested)mode|mmode)[:=](mode_(in_call|in_communication|ringtone|call_screening|communication_redirect|call_redirect)|[1-6])$/ { bad=1 }
        /^[ \t]*players:[ \t]*$/ { if (started) bad=1; started=1; next }
        started && !done && /ducked players piids:/ { done=1; next }
        started && !done && /[^ \t]/ {
            if ($0 !~ /AudioPlaybackConfiguration piid:/ || $0 !~ / state:(idle|stopped|paused|released)([ \t]|$)/) bad=1
        }
        END { if ($0!="__ds_probe_rc=0" || !done || bad) exit 1 }'
}

ds_sharing_clear() {
    ds_probe_stream dumpsys tethering | LC_ALL=C awk '
        /Permission Denial|SecurityException|DUMP TIMEOUT/ { bad=1 }
        /^[ \t]*Tether state:/ { state=1; next }
        state && /^[ \t]*[^ \t]+ - (Available|Unavailable)State - / { next }
        state && /^[ \t]*Upstream wanted: *false[ \t]*$/ { state=0; done=1; next }
        state && /[^ \t]/ { bad=1 }
        END { if ($0!="__ds_probe_rc=0" || !done || bad) exit 1 }' || return 1
    ds_probe_stream dumpsys media_projection | LC_ALL=C awk '
        { s=tolower($0); gsub(/[ \t\r]/,"",s) }
        s ~ /^mediaprojection[:=]/ { sub(/^mediaprojection[:=]/,"",s); pending=1 }
        pending && length(s) { if (s=="null" || s=="none") empty=1; else bad=1; pending=0 }
        END { if ($0!="__ds_probe_rc=0" || !empty || bad || pending) exit 1 }'
}

ds_sms_pkg() {
    local p
    p="$(cmd role get-role-holders android.app.role.SMS 2>/dev/null | tr -d '\r' | head -n 1)"
    case "$p" in ''|null) ;; *) echo "$p"; return 0 ;; esac
    p="$(settings get secure sms_default_application 2>/dev/null | tr -d '\r')"
    case "$p" in ''|null) ;; *) echo "$p"; return 0 ;; esac
    for p in com.hihonor.mms com.huawei.mms com.android.mms \
             com.google.android.apps.messaging com.samsung.android.messaging \
             com.oplus.mms com.coloros.mms com.miui.mms com.vivo.mms; do
        pm list packages "$p" 2>/dev/null | grep -qx "package:$p" && {
            echo "$p"; return 0
        }
    done
    return 1
}

# ============================ 闹钟 / 提醒 =====================================

ds_clock_valid() {
    case "$1" in *[!0-9]*|'') return 1 ;; 1*|2*) ;; *) return 1 ;; esac
    [ "${#1}" = 10 ] && [ "$1" -ge 1577836800 ] && [ "$1" -lt 2147400000 ]
}

ds_alarm_scan() {
    { timeout 3 dumpsys alarm 2>/dev/null; printf '\n__ds_alarm_rc=%s\n' "$?"; } |
    LC_ALL=C awk -v now="$1" -v win="$ALARM_GUARD_SEC" '
    # 不在 shell 里算毫秒。过期、截断、单位不明不能当作没有闹钟。
    function stamp(v, t) {
        if (v !~ /^[1-9][0-9]*$/ || (length(v)!=10 && length(v)!=13)) return 0
        t=v+0
        if (length(v)==13) t/=1000
        return (t>=1577836800 && t<2147483648) ? t : 0
    }
    function clockrow(s, v,t) {
        # user:0 pendingSend:false time:... = 日期 = +偏移；也有 user 10: 数字、
        # AlarmClockInfo{triggerTime=...}、mNextAlarmClockForUser 的映射格式。
        sub(/^[ \t:=,{}]+/,"",s)
        sub(/^(for[ ]+)?(user(id)?|u)[ \t:=]*[0-9]+[ \t:=]*/,"",s)
        if (match(s,/^[0-9]+[ \t]*[:=]/) && RLENGTH<10) s=substr(s,RLENGTH+1)
        sub(/^[ \t]+/,"",s)
        if (s ~ /^pendingsend[ :=]+true/) bad=1
        sub(/^pendingsend[ :=]+false[ \t,]*/,"",s)
        sub(/^m?nextalarmclock[ \t:={]*/,"",s)
        sub(/^alarmclockinfo[ \t:={]*/,"",s)
        sub(/^(m?triggertime(millis)?|trigger|time)[ \t:=]+/,"",s)
        if (s ~ /^(none|null|\(none\))[ }]*$/) { known=1; return }
        if (!match(s,/^[0-9]+/)) { bad=1; return }
        v=substr(s,1,RLENGTH); t=stamp(v)
        if (!t || t<now || substr(s,length(v)+1,1) ~ /[a-z_.]/) bad=1
        else if (t-now<=win) soon=1
        else future=1
        known=1
    }
    # UserWakeupStore 输出相对于 nowELAPSED 的 +1d2h3m4s5ms，不是 RTC。
    function duration(s, total,u,k,rank,last) {
        if (s !~ /^[+][0-9]/) return -1
        s=substr(s,2); last=6
        while (match(s,/^[0-9]+(ms|d|h|m|s)/)) {
            u=substr(s,1,RLENGTH); s=substr(s,RLENGTH+1); k=u; sub(/^[0-9]+/,"",k)
            rank=(k=="d"?5:k=="h"?4:k=="m"?3:k=="s"?2:1)
            if (rank>=last || length(u)>10) return -1
            last=rank; total+=(u+0)*(rank==5?86400:rank==4?3600:rank==3?60:rank==2?1:0.001)
        }
        return (s=="" && total<=315360000) ? total : -1
    }
    # 普通 RTC 闹钟不一定注册为 AlarmClock。只在同一条待发记录内关联
    # 包名、组件、tag 和 origWhen；不把 task、*walarm*、统计榜当作用户提醒。
    function finish( s,v,t,strong,wake,allow,delta) {
        if (rec=="") return
        s=rec; rec=""
        gsub(/(^|[ \t])alarmclock[ :=]+(null|false)([ \t}]|$)/," ",s)
        # WAKE_FROM_IDLE 是唤醒能力，不是“马上要响”。仅在这条记录内找时间。
        wake=(s ~ /[ \t]flags[ :=]+0x[0-9a-f]*[2367abef]([ \t}]|$)/ || s ~ /^next wake from idle:/)
        allow=(wake || s ~ /[ \t]flags[ :=]+0x[0-9a-f]*[456789abcdef]([ \t}]|$)/ || s ~ /alarmclockinfo[{]/)
        if (match(s,/[ \t]flags[ :=]+[0-9]+([ \t}]|$)/)) {
            v=substr(s,RSTART,RLENGTH); sub(/^[ \t]flags[ :=]+/,"",v)
            if (int((v+0)/2)%2) wake=1
            if (wake || int((v+0)/4)%4) allow=1
        }
        # 原生明细的 triggerTime 是本地日期，不能把年份当作 Unix 秒。
        # 日期只提供闹钟身份，仍由同条 origWhen 判定时间，缺失一律避让。
        if (s ~ /alarm clock: *triggertime=/) wake=allow=1
        if (match(s,/m?triggertime(millis)?[ :=]+/)) {
            v=substr(s,RSTART+RLENGTH)
            if (v !~ /^[0-9][0-9][0-9][0-9]-[01][0-9]-[0-3][0-9] [0-2][0-9]:[0-5][0-9]:[0-5][0-9][.][0-9][0-9][0-9]([ \t},]|$)/) {
                sub(/[ \t},].*$/,"",v); t=stamp(v)
                if (!t || t<=now+win) { soon=1; return }
                future=1; allow=1
            }
        }
        # 宽窗周期维护不是提醒，但明确的唤醒标志永远优先。
        if (!wake && s ~ /^elapsed(_realtime)?_wakeup[ \t]/ &&
            s ~ /tag=[*]walarm[*]:com[.](android|coloros)[.]providers[.]calendar[.]intent[.](calendarprovider2|taskprovider)([ \t}]|$)/ &&
            s ~ /window[ :=]+[+]4h30m0s0ms([ \t}]|$)/ && s ~ /repeatinterval[ :=]+21600000([ \t}]|$)/ &&
            s !~ /alarmclock|deskclock|alert|remind|notify|notification|alarm_fired|闹钟|提醒/) return
        # 非唤醒 RTC 的刷新动作不等于响铃。去掉该动作后仍需检查同一记录的其它提醒证据。
        if (s ~ /^rtc[ \t]/ && s !~ /type[ :=]+[023]([^0-9]|$)/)
            gsub(/(tag=[*]alarm[*]:|action[ :=]+)com[.]google[.]android[.]gms[.]reminders[.]notification[.]action_refresh_time_reminders([ \t}]|$)/," ",s)
        # .alarm. / .clock. 常是普通定时器的命名空间，不能单凭这一段认作时钟。
        strong=(wake || s ~ /alarmclock|deskclock|bbkclock|clockpackage|reminder|alarmalert|alarm_alert|alarm_fired|event[_ .]?(alert|notify)|闹钟|提醒/ ||
                s ~ /com[.](android|miui|xiaomi|vivo|bbk|oplus|coloros)[.](alarm|clock)([ \/}:,]|$)/)
        if (!strong) {
            if (s !~ /calendar|todo|ticktick|com[.]google[.]android[.]apps[.]tasks|待办/) return
            # 日历/待办的同步、清理、刷新不是提醒。带明确提醒动作时仍以前者为准。
            if (s ~ /calendarsync|syncadapter|[._:]sync|cleanup|maintenance|widgetupdate|refreshwidget|jobscheduler/ && s !~ /alert|remind|notify|notification/) return
        }
        if (match(s,/origwhen[ :=]+[0-9]+([ \t},]|$)/)) {
            v=substr(s,RSTART,RLENGTH); sub(/^origwhen[ :=]+/,"",v); sub(/[ \t},]$/,"",v)
            if (s ~ /^elapsed|type[ :=]+[23]([^0-9]|$)/) {
                if (elapsed>0 && length(v)<=13 && v+0>elapsed) delta=(v+0-elapsed)/1000
            } else if (s ~ /^rtc|type[ :=]+[01]([^0-9]|$)/) delta=stamp(v)-now
            if (delta>win && delta<=315360000) {
                if (allow) future=1
                else reminder=1
                return
            }
        }
        # 只有相对时间、时基不明或无法解码的可靠提醒，宁可让路。
        soon=1
    }
    {
        s=tolower($0); sub(/^[ \t]+/,"",s); sub(/[ \t\r]+$/,"",s)
        if (s=="") next
        if (s ~ /permission denial|securityexception|dump timeout|timed out|exception occurred|error dumping|dump of service .* failed/) bad=1
        if (s ~ /^nowrtc[ :=]/) {
            v=s; sub(/^nowrtc[ :=]+/,"",v); sub(/[ =\t].*/,"",v)
            t=stamp(v); if (!t || t<now-10 || t>now+10) bad=1
            rtc=1
        }
        if (match(s,/nowelapsed[ :=]+[0-9]+/)) {
            v=substr(s,RSTART,RLENGTH); sub(/^nowelapsed[ :=]+/,"",v); elapsed=v+0
        }
        # 部分版本的下一闹钟段没有 none。独立核对用户唤醒计划、完整待发列表和每条标志。
        # “0 个用户唤醒”本身并不排除当前用户设置了闹钟。
        if (users_left>0) {
            if (s !~ /^userid: *[0-9]+, *userstarttime: /) { bad=1; users_left=0 }
            else {
                uid=s; sub(/^userid: */,"",uid); sub(/,.*/,"",uid)
                if (seen_user[uid]++) bad=1
                sub(/^.*userstarttime: */,"",s); dt=duration(s)
                if (dt<0) bad=1
                else if (dt<=win) soon=1
                else future=1
                users_left--; next
            }
        }
        if (s == "scheduled user wakeups:") { if (userstore++) bad=1; usersection=1; next }
        if (usersection && s ~ /^user wakeup store file path:/) next
        if (usersection) {
            usersection=0
            if (s ~ /^[0-9]+ user wakeups? scheduled:$/) {
                users_left=s+0; users_known=1
                if (!users_left) zero_users++
                next
            } else bad=1
        }
        if (counted && s == "lazyalarmstore stats:") { finish(); closed=1; next }
        if (s == "pending user blocked background alarms:") { blocked=1; next }
        # 部分 Android 版本没有跨用户启动功能。只在完整 UID 段后直接转入历史时认此布局。
        if (s ~ /^pending alarms per uid: *\[[^]]*\]$/ && closed && no_blocked) { uidtail=1; next }
        if (uidtail) {
            if (s=="app alarm history:" && !userstore) no_user_store=1
            uidtail=0
        }
        if (blocked) { blocked=0; if (s=="none") no_blocked=1; else unsafe=1 }
        if (s == "alarm stats:") complete=1
        # 部分系统在没有注册闹钟时直接换段。只有墙钟和逐条待发计数都吻合，
        # 才允许白名单阶段；不能把空段当成系统明确报告无闹钟。
        if (s ~ /^[0-9]+[ \t]+pending alarms?:$/) {
            finish(); history=0
            if (counted) bad=1
            if (section && !rows) ordinary=1
            section=0; counted=1; expected=s+0; records=0
            next
        }
        if (s ~ /^m?next[ ]*alarm[ ]*clock([ ]*information|foruser)?[ \t:=\[]/) {
            if (section && !rows) bad=1
            finish(); section=1; rows=0
            sub(/^m?next[ ]*alarm[ ]*clock([ ]*information|foruser)?[ \t:=]*/,"",s)
            if (s=="") next
        } else if (section && (s ~ /^(pending |batch |alarm stats|top alarms|last |next |__ds_alarm_rc=)/ || s ~ /alarm[{]/)) {
            if (!rows) bad=1
            section=0
        }
        if (section) {
            gsub(/\[[0-9]+\]/,"",s)
            n=split(s,a,/,[ \t]*([0-9]+[ ]*=|user[ :=]+[0-9]+[ :=]+)/)
            for (i=1;i<=n;i++) clockrow(a[i])
            rows++; next
        }
        if (s ~ /^(top alarms:|alarm stats|.*alarm history:|past.due alarms:|recent .*alarms:|last .*alarms:)/) { finish(); history=1; next }
        if (s ~ /^next wake from idle:/) {
            finish(); history=0
            if (s !~ /: *(null|none)$/) rec=s
            next
        }
        if (s ~ /^past.due non.wakeup alarms:/) { finish(); history=1; next }
        if (s ~ /^pending alarm/) history=0
        if (history) next
        if (s ~ /alarm[{]/ || s ~ /^(rtc|elapsed(_realtime)?)(_wakeup)?[ ]+#/) {
            finish(); rec=s
            if (counted && s ~ /^(rtc|elapsed(_realtime)?)(_wakeup)?[ ]+#[0-9]+: *alarm[{][^}]+[}]/) {
                records++; split(s,h,/[ \t]+/); sub(/^#/,"",h[2]); sub(/:$/,"",h[2])
                # 原生 Alarm.toString 在包名右括号处结束；有的厂商会额外输出 uid 和动作。
                if (closed || h[2]+0!=records || s !~ / type [0-3] origwhen [0-9]+ whenelapsed [0-9]+ [^}]+[}]( uid [0-9]+( |$)|$)/) unsafe=1
                typeid=(h[1]=="rtc_wakeup"?0:h[1]=="rtc"?1:h[1] ~ /_wakeup$/?2:3)
                if (!index(s," type " typeid " origwhen ")) unsafe=1
                kind=h[1]; needflag=1
            } else if (counted) unsafe=1
        } else if (s ~ /^(batch |pending |__ds_alarm_rc=)/) finish()
        else if (rec!="") {
            if (counted && !closed && s ~ /^type=/) {
                if (!needflag || index(s,"type=" kind " ")!=1 || s !~ / origwhen=.+ flags=0x[0-9a-f]+([ \t]|$)/) unsafe=1
                else flags++
                needflag=0
            }
            rec=rec " " s
        }
        else if (s ~ /^(alarmclock|alarmclockinfo)[ :={]/ && s !~ /[ :=](null|false)$/) soon=1
    }
    END {
        finish()
        proof=(rtc && elapsed>0 && expected>0 && flags==records && !unsafe && closed && no_blocked && complete)
        if ($0!="__ds_alarm_rc=0" || bad || usersection || users_left || (counted && records!=expected)) print "unknown"
        else if (soon) print "soon"
        else if (counted && (!proof || (ordinary && !users_known && !no_user_store))) print (ordinary && rtc ? "ordinary" : "unknown")
        else if (!known && !ordinary) print "unknown"
        else if (reminder) print "reminder"
        else if (future) print "future"
        else if (known || (ordinary && proof && (zero_users==1 || no_user_store))) print "clear"
        else print "unknown"
    }'
}

ds_alarm_soon() {
    local nows result end
    ds_alarm_reason="闹钟信息不确定"
    ds_alarm_status=unknown
    nows=$(now) && ds_clock_valid "$nows" || return 0
    [ "$nows" -ge "$ds_alarm_checked" ] || return 0
    result=$(ds_alarm_scan "$nows") || return 0
    end=$(now) && ds_clock_valid "$end" || return 0
    [ "$end" -ge "$nows" ] && [ $((end - nows)) -le 10 ] || return 0
    ds_alarm_checked=$nows
    case "$result" in clear|soon|future|reminder|ordinary) ds_alarm_status=$result ;; *) return 0 ;; esac
    case "$result" in
        clear|future) return 1 ;;
        reminder) ds_alarm_reason="普通提醒未确认空闲豁免"; [ "${1:-}" = advance ] ;;
        ordinary) ds_alarm_reason="闹钟明细不完整"; [ "${1:-}" = advance ] ;;
        soon) ds_alarm_reason="闹钟或提醒临近" ;;
        *) return 0 ;;
    esac
}

# ============================ Doze 收口 =======================================

ds_doze_interval() {
    local want="${1:-0}" i=0 v last=60
    for v in $DS_DOZE_CHECK_MIN; do
        last=$v
        [ "$i" -eq "$want" ] && { echo $((v * 60)); return 0; }
        i=$((i + 1))
    done
    echo $((last * 60))
}

ds_doze_once() {
    local from="$1" src=cmd reply rc enabled at
    [ "$DS_DOZE_ENABLED:$ds_enabled:$ds_active:$ds_doze_sent:$ds_unforce_pending" = 1:1:1:0:0 ] || return 1
    case "$ds_alarm_status" in clear|future) ;; *) return 1 ;; esac
    case "$from" in INACTIVE|IDLE_PENDING|SENSING|LOCATING|QUICK_DOZE_DELAY) ;; *) return 1 ;; esac
    enabled=$(timeout 2 cmd deviceidle enabled deep 2>/dev/null) || enabled=''
    case "$enabled" in
        0|false) ds_phase=disabled; return 1 ;;
        1|true) ;;
        *) src=dumpsys; enabled=$(timeout 2 dumpsys deviceidle enabled deep 2>/dev/null) || return 1
           case "$enabled" in 1|true) ;; *) ds_phase=disabled; return 1 ;; esac ;;
    esac
    ds_force_boot=$(ds_boot_id) || return 1
    [ -n "$ds_force_boot" ] || return 1
    while :; do
        [ "$(ds_force_state)" = false ] && [ "$(ds_idle_get deep)" = "$from" ] || return 1
        if ds_screen_on verify || { ds_charging; [ $? != 1 ]; } || ds_game_active; then return 1; fi
        [ "$ds_scene_busy" = 0 ] && [ ! -e "$CONF_DIR/pause" ] && [ ! -e "$CONF_DIR/safemode" ] || return 1
        [ "$(ds_conf_opt enable 0)" = 1 ] || return 1
        at=$(now) && ds_clock_valid "$at" && [ "$at" -ge "$ds_alarm_checked" ] && [ $((at - ds_alarm_checked)) -le 15 ] || return 1
        ds_doze_sent=1
        ds_snap_write || { ds_doze_sent=0; return 1; }
        reply=$(timeout 2 "$src" deviceidle force-idle deep 2>&1); rc=$?
        case "$src:$reply" in
            cmd:*'Unknown command'*|cmd:*'not found'*)
                [ "$(ds_force_state)" = false ] || return 1
                ds_doze_sent=0; ds_snap_write || return 1
                src=dumpsys; continue ;;
        esac
        [ "$rc" = 0 ] && [ "$(ds_force_state)" = true ] && [ "$(ds_idle_get deep)" = IDLE ]
        return $?
    done
}

ds_alarm_yield() {
    local at="$1" why="$2"
    ds_idle_clear
    if [ "$ds_active" = 1 ]; then
        ds_exit "$ds_alarm_reason"
    fi
    ds_alarm_wait=1
    ds_phase=alarm
    ds_alarm_checked=$at
    if [ $((at - ds_alarm_logged)) -ge 600 ]; then
        ds_alarm_logged=$at
        log_ds "$ds_alarm_reason，$why"
    fi
    ds_state_write
}

ds_doze_check() {
    local st t force due=0 previous="$ds_phase" end expected=false
    t=$(now) && ds_clock_valid "$t" || { ds_exit "时钟异常"; return 1; }
    ds_verified=0; ds_doze_checked=$t
    if ds_alarm_soon advance; then
        case "$ds_alarm_status" in
            ordinary|reminder) ds_doze_yield observe; return $? ;;
        esac
        ds_alarm_yield "$t" "暂不进入系统 Doze"
        return 1
    fi
    [ "$t" -lt "$ds_doze_next" ] || due=1
    if ! force=$(ds_force_state) || ! st=$(ds_idle_get deep); then
        ds_doze_yield unavailable; return $?
    fi
    if [ "$force" = true ]; then
        [ "$ds_doze_sent" = 1 ] || { ds_doze_yield external; return $?; }
        expected=true
    elif [ "$ds_doze_sent" = 1 ]; then
        # 系统已解除：先撤销本地所有权；不能把后来的外部请求当成自己的。
        ds_doze_sent=0; ds_force_boot=''
        ds_snap_write || { ds_exit "无法更新快照"; return 1; }
    fi
    case "$st" in
        *MAINTENANCE) ds_doze_yield maintenance; return $? ;;
        IDLE) ;;
        INACTIVE|IDLE_PENDING|SENSING|LOCATING|QUICK_DOZE_DELAY)
            [ "$due" = 1 ] || { ds_doze_yield system; return $?; } ;;
        *) ds_doze_yield system; return $? ;;
    esac
    media_read=1
    if ! media=$(ds_media_playing) || ds_game_active || ! ds_sharing_clear; then ds_doze_yield busy; return $?; fi
    if ds_screen_on verify || { ds_charging; [ $? != 1 ]; }; then
        ds_exit "亮屏、充电或状态未知"; ds_screen_off_ts=0; return 1
    fi
    if [ "$ds_scene_busy" = 1 ]; then ds_doze_yield busy; return $?; fi
    if [ "$st" != IDLE ]; then
        if [ "$ds_doze_sent" = 1 ]; then ds_doze_yield system; return $?; fi
        ds_phase=system
        if ! ds_doze_once "$st"; then ds_doze_yield "$ds_phase"; return $?; fi
        expected=true; ds_power_fresh=0
        if ds_screen_on verify || { ds_charging; [ $? != 1 ]; }; then
            ds_exit "请求期间亮屏或插电"; ds_screen_off_ts=0; return 1
        fi
        if [ "$ds_scene_busy" = 1 ]; then ds_doze_yield busy; return $?; fi
    fi
    if [ "$(ds_force_state)" != "$expected" ] || [ "$(ds_idle_get deep)" != IDLE ] ||
       ! end=$(now) || ! ds_clock_valid "$end" || [ "$end" -lt "$ds_alarm_checked" ] ||
       [ $((end-ds_alarm_checked)) -gt 15 ]; then
        ds_doze_yield unavailable; return $?
    fi
    if [ "$due" = 1 ]; then
        ds_doze_next=$((end + $(ds_doze_interval "$ds_doze_step")))
        [ "$ds_doze_step" -ge 3 ] || ds_doze_step=$((ds_doze_step + 1))
    fi
    ds_phase=idle; ds_verified=1
    ds_idle_publish
    if [ "$previous" != idle ] || [ "$due" = 1 ]; then
        log_ds "已确认深度空闲（deep=IDLE，dsidle=$ds_idle，模块请求=$ds_doze_sent，闹钟=$ds_alarm_status）"
    fi
    return 0
}

ds_doze_yield() {
    ds_idle_clear
    if [ "$ds_doze_sent" = 1 ]; then
        ds_unforce && ds_snap_write || { ds_exit "恢复 Doze"; return 1; }
    fi
    ds_phase=$1; ds_doze_step=0
    ds_doze_next=$((ds_doze_checked + DS_DOZE_RETRY))
    return 0
}

ds_keep_doze() {
    local installed pkgs p current
    [ -f "$DSLEEP_CONF" ] || return 0
    if [ -d "/data/adb/modules/NoActive" ] || [ -d "/data/adb/modules/noactive" ]; then
        return 0
    fi
    ds_conf_load
    installed="$(pm list packages 2>/dev/null | sed 's/^package://' | tr -d '\r')"
    [ -n "$installed" ] || return 0
    pkgs=""
    pkgs="$pkgs $(echo "$DS_WHITE" | tr ',' ' ')"
    # push=com.tencent.mm:push -> 取冒号前的包名
    for p in $(echo "$DS_PUSH" | tr ',' ' '); do pkgs="$pkgs ${p%%:*}"; done
    # 只同步配置里的 white/push：微信 / QQ 默认已由 ds_seed_conf / ds_builtin_white_once
    # 写入 white=，用户在页面删除后不会在这里被硬编码加回。
    current=$(ds_white_snapshot)
    for p in $pkgs; do
        [ -n "$p" ] || continue
        case ",$current," in *",$p,"*) continue ;; esac
        printf '%s\n' "$installed" | grep -Fqx -- "$p" || continue
        current="$current,$p"
        timeout 2 dumpsys deviceidle whitelist "+$p" >/dev/null 2>&1
        timeout 2 cmd deviceidle whitelist "+$p" >/dev/null 2>&1
    done
    log_ds "永久豁免已同步到系统 Doze 白名单（深睡关闭也生效）"
}

# ============================ 白名单应用后台限制（appops） ====================
# ColorOS / OPPO 的「睡眠待机」可能不认 AOSP Doze 白名单，系统真正执行后台限制的是
# appops 的 RUN_IN_BACKGROUND / RUN_ANY_IN_BACKGROUND。只把 white=/push= 的包从
# deny 改成 allow，退出时按账本还原；默认就是 allow 的包不动（不写账本）。

ds_appops_get() {
    # 断开 stdin：调用方常在 while read < 账本 里，cmd 继承 fd 会读空。
    cmd appops get "$1" "$2" 2>/dev/null < /dev/null \
        | awk -v o="$2" '$1 == o":" { sub(/;.*/, "", $2); print $2; exit }'
}

ds_appops_allow() {
    local pkg="$1" op="$2" old
    old="$(ds_appops_get "$pkg" "$op")"
    [ -n "$old" ] || return 0          # 无显式条目 = 默认 allow
    [ "$old" = "allow" ] && return 0
    mkdir -p "$RUN_DIR" 2>/dev/null
    grep -qxF "$pkg|$op|$old" "$DS_APP_OPS_LEDGER" 2>/dev/null \
        || printf '%s|%s|%s\n' "$pkg" "$op" "$old" >> "$DS_APP_OPS_LEDGER"
    cmd appops set "$pkg" "$op" allow >/dev/null 2>&1 < /dev/null
}

ds_appops_boost() {
    ds_appops_allow "$1" RUN_IN_BACKGROUND
    ds_appops_allow "$1" RUN_ANY_IN_BACKGROUND
}

ds_appops_restore_if_any() {
    local pkg op old now keep=""
    [ -f "$DS_APP_OPS_LEDGER" ] || return 0
    while IFS='|' read -r pkg op old; do
        [ -n "$pkg" ] && [ -n "$op" ] || continue
        case "$old" in allow|deny|ignore|default) ;; *) old=default ;; esac
        cmd appops set "$pkg" "$op" "$old" >/dev/null 2>&1 < /dev/null
        now="$(ds_appops_get "$pkg" "$op")"
        [ "$now" = "$old" ] || keep="$keep$pkg|$op|$old
"
    done < "$DS_APP_OPS_LEDGER"
    if [ -n "$keep" ]; then
        printf '%s' "$keep" | atomic_write "$DS_APP_OPS_LEDGER" 0644
    else
        rm -f "$DS_APP_OPS_LEDGER" 2>/dev/null
    fi
    return 0
}

# ============================ 进入 / 退出 =====================================

ds_enter() {
    local old_white pkg n=0 sms inst
    old_white=""
    ds_added=""
    ds_white_seen=""
    # 未安装的包系统必然拒绝加白，提前跳过（参考 deep-sleep 的 ds_enter）
    inst=",$( { pm list packages 2>/dev/null; pm list packages --user all 2>/dev/null; } \
        | sed -n 's/^package://p' | tr -d '\r' | sort -u | tr '\n' ',')"
    [ "$DS_DOZE_ENABLED" = "1" ] && old_white="$(ds_white_snapshot)"
    for pkg in $(echo "$DS_WHITE" | tr ',' ' '); do
        [ -n "$pkg" ] || continue
        # 未安装的也记为已处理，避免 tick 里「深睡期间新增 white」块反复尝试加白
        ds_white_seen="$ds_white_seen $pkg"
        case "$inst" in *",$pkg,"*) ;; ",") ;; *) continue ;; esac
        n=$((n + 1)); [ "$n" -gt "$MAX_WHITE" ] && break
        ds_appops_boost "$pkg"
        [ "$DS_DOZE_ENABLED" = "1" ] || continue
        ds_white_add "$pkg" "$old_white"
    done
    if [ "$DS_DOZE_ENABLED" = "1" ]; then
        # push= 的包（去 :proc）进 Doze 白名单，降低熄屏消息延迟
        for pkg in $(ds_push_pkg_list | tr ',' ' '); do
            [ -n "$pkg" ] || continue
            case "$inst" in *",$pkg,"*) ;; ",") ;; *) continue ;; esac
            case " $ds_added " in *" $pkg "*) continue ;; esac
            ds_appops_boost "$pkg"
            ds_white_add "$pkg" "$old_white"
        done
        # 默认短信应用临时加白（避免 SMS 广播被压到出 Doze 才发）
        sms="$(ds_sms_pkg)"
        if [ -n "$sms" ]; then
            case ",$DS_WHITE," in
                *",$sms,"*) : ;;
                *) ds_white_add "$sms" "$old_white" ;;
            esac
        fi
        # 正在播放媒体的应用临时加白
        for pkg in $(ds_media_playing); do
            [ -n "$pkg" ] || continue
            case " $ds_added " in *" $pkg "*) continue ;; esac
            ds_white_add "$pkg" "$old_white"
        done
    fi
    ds_snap_write
    ds_doze_sent=0
    ds_doze_checked=0
    ds_doze_step=0
    ds_doze_next=0
    ds_wait_sec=0
    ds_alarm_wait=0
    ds_last_media=$(now)
    ds_last_white_check=$ds_last_media
    ds_active=1
    ds_phase=prepare
    log_ds "已准备通知白名单（$n 个配置项），等待系统深度空闲"
}

ds_exit() {
    local pkg
    ds_idle_clear
    ds_appops_restore_if_any
    [ "$ds_doze_sent" = 1 ] && ds_unforce
    for pkg in $ds_added; do ds_white_del "$pkg"; done
    ds_snap_finish
    ds_active=0
    ds_phase=waiting
    ds_added=""
    [ "$ds_unforce_pending" = 1 ] || ds_doze_sent=0
    ds_doze_checked=0
    ds_doze_step=0
    ds_doze_next=0
    ds_wait_sec=0
    ds_alarm_wait=0
    log_ds "结束深睡流程（$1）"
    ds_state_write
}

# ============================ 状态文件 ========================================

ds_state_write() {
    local new
    new="enable=${ds_enabled:-0}
dsactive=$ds_active
dsidle=$ds_idle
dsalarm=$ds_alarm_status
dsphase=$ds_phase
dsforce=$ds_doze_sent"
    [ "$new" = "$ds_state_last" ] && [ -f "$DS_STATE_FILE" ] && return 0
    if printf '%s\n' "$new" | atomic_write "$DS_STATE_FILE" 0644; then
        ds_state_last=$new
    fi
}

ds_state_val() {
    [ -f "$DS_STATE_FILE" ] || { echo ""; return 0; }
    awk -v k="$1" 'index($0, k "=") == 1 { print substr($0, length(k) + 2); exit }' "$DS_STATE_FILE" 2>/dev/null
}

# ============================ 主循环 ==========================================

ds_tick() {
    local t media pkg charging verify="" media_read=0 ds_power_fresh=0
    [ "$ds_active" = 1 ] || { ds_idle_clear; ds_phase=waiting; }
    ds_conf_load
    if [ "$ds_unforce_pending" = 1 ]; then
        ds_unforce || { ds_state_write; return 0; }
        ds_snap_finish
        ds_doze_sent=0
    fi
    if ! t=$(now) || ! ds_clock_valid "$t" || [ "$t" -lt "$ds_alarm_checked" ] || [ "$t" -lt "$ds_screen_off_ts" ]; then
        [ "$ds_active" = 1 ] && ds_exit "时钟异常"
        ds_alarm_status=unknown
        ds_screen_off_ts=0; ds_alarm_checked=0; ds_alarm_wait=0; ds_scr_checked=0
        ds_state_write
        return 0
    fi
    ds_charging
    case $? in 0) charging=1 ;; 1) charging=0 ;; *) charging=2 ;; esac

    if [ "$ds_enabled" != 1 ] || [ -e "$CONF_DIR/pause" ] || [ -e "$CONF_DIR/safemode" ] ||
       [ -d /data/adb/modules/NoActive ] || [ -d /data/adb/modules/noactive ]; then
        [ "$ds_active" = "1" ] && ds_exit "关开关"
        ds_alarm_status=unknown
        ds_screen_off_ts=0
        ds_alarm_checked=0
        ds_alarm_wait=0
        ds_game_checked=0
        ds_state_write
        ds_quit=1
        return 0
    fi

    [ "$ds_doze_sent" = 1 ] && verify=verify
    if [ "$charging" != 0 ] || ds_screen_on "$verify"; then
        [ "$ds_active" = 1 ] && ds_exit "亮屏、充电或状态未知"
        ds_alarm_status=unknown
        ds_screen_off_ts=0
        ds_alarm_checked=0
        ds_alarm_wait=0
        ds_game_checked=0
        ds_state_write
        return 0
    fi

    if [ "$ds_active" != "1" ]; then
        [ "$ds_screen_off_ts" = "0" ] && ds_screen_off_ts=$t
        if [ $((t - ds_screen_off_ts)) -ge "$SCREEN_OFF_DELAY" ]; then
            # 熄屏挂机（游戏在前台）：先不让位给 Doze
            if ds_game_active; then
                ds_state_write
                return 0
            fi
            # 闹钟挡下后缓存 60 秒再试，避免每轮都问 dumpsys alarm
            if [ "$ds_alarm_wait" = "1" ] && [ $((t - ds_alarm_checked)) -lt "$DS_DOZE_RETRY" ]; then
                ds_phase=alarm
                ds_state_write
                return 0
            fi
            if ds_alarm_soon; then
                ds_alarm_yield "$t" "暂不进入深睡"
                return 0
            fi
            ds_alarm_wait=0
            ds_enter
        fi
        ds_state_write
        return 0
    fi

    # 状态确认和推进分开：自然进入 IDLE 不认领；满足条件才请求
    if [ "$ds_doze_sent" = 1 ] || [ $((t - ds_screen_off_ts)) -ge "$DS_DOZE_AT" ]; then
        ds_doze_check || { ds_state_write; return 0; }
    fi

    # 深睡期间新加入的用户白名单立即生效
    local _snap="" _snap_done=0
    for pkg in $(echo "$DS_WHITE" | tr ',' ' '); do
        [ -n "$pkg" ] || continue
        case " $ds_white_seen " in *" $pkg "*) continue ;; esac
        ds_white_seen="$ds_white_seen $pkg"
        if [ "$DS_DOZE_ENABLED" = "1" ]; then
            [ "$_snap_done" = "1" ] || { _snap="$(ds_white_snapshot)"; _snap_done=1; }
            ds_white_add "$pkg" "$_snap"
        fi
        ds_snap_write
    done

    # 深睡期间每 5 分钟确认白名单还在（ROM 可能清掉系统条目）
    if [ $((t - ds_last_white_check)) -ge "$WHITE_RECHECK_INTERVAL" ]; then
        ds_last_white_check=$t
        if [ "$DS_DOZE_ENABLED" = "1" ]; then
            local _re_snap
            _re_snap="$(ds_white_snapshot)"
            for pkg in $(echo "$DS_WHITE" | tr ',' ' ') $(ds_push_pkg_list | tr ',' ' '); do
                [ -n "$pkg" ] || continue
                case ",$_re_snap," in
                    *",$pkg,"*) ;;
                    *) ds_white_add "$pkg" "$_re_snap"; ds_snap_write ;;
                esac
            done
        fi
    fi

    # 正在播放媒体：每 5 分钟复查并临时加白
    if [ $((t - ds_last_media)) -ge "$MEDIA_CHECK_INTERVAL" ]; then
        ds_last_media=$t
        if [ "$media_read" != 1 ]; then
            media_read=1
            media=$(ds_media_playing)
        fi
        for pkg in $media; do
            [ -n "$pkg" ] || continue
            case " $ds_added " in *" $pkg "*) continue ;; esac
            [ "$DS_DOZE_ENABLED" = "1" ] && ds_white_add "$pkg" "$(ds_white_snapshot)"
            ds_snap_write
        done
    fi

    ds_state_write
}

# ============================ 事件等待 ========================================

ds_event_wait() {
    local wsec="$1" w0 stamp lp
    [ "$wsec" -lt 1 ] && wsec=1
    if [ "$EV_MODE" = "sleep" ]; then
        [ "$wsec" -gt "$DS_ACTIVE_FALLBACK" ] && wsec=$DS_ACTIVE_FALLBACK
        sleep "$wsec" &
        EVW=$!
        wait $EVW 2>/dev/null
        EVW=""
        return 1
    fi
    : > "$DS_EVENT_TMP" 2>/dev/null
    w0=$(now)
    stamp=""
    [ "$EV_MODE" = "logcat" ] && stamp=$(date '+%m-%d %H:%M:%S.000')
    (
        rm -f "$EV_FIFO" 2>/dev/null
        mkfifo "$EV_FIFO" 2>/dev/null || exit 0
        if [ "$EV_MODE" = "inotify" ]; then
            inotifyd - $WATCH_LIST > "$EV_FIFO" 2>/dev/null &
        else
            logcat -b events -s screen_toggled -T "$stamp" > "$EV_FIFO" 2>/dev/null &
        fi
        lp=$!
        timeout "$wsec" head -n 1 "$EV_FIFO" > "$DS_EVENT_TMP" 2>/dev/null
        kill "$lp" 2>/dev/null
        wait "$lp" 2>/dev/null
        rm -f "$EV_FIFO" 2>/dev/null
    ) &
    EVW=$!
    wait "$EVW" 2>/dev/null
    EVW=""
    [ -s "$DS_EVENT_TMP" ] && return 0
    if [ $(( $(now) - w0 )) -lt 2 ]; then
        if [ "$EV_MODE" = "inotify" ] && [ "$EV_LOG_OK" = "1" ]; then
            EV_MODE=logcat
            log_ds "inotifyd 不可用，改用 logcat 事件"
        else
            EV_MODE=sleep
            log_ds "事件源不可用，改为定时巡检"
        fi
    fi
    return 1
}

# 等待首收口、重试、闹钟或 Doze 复查中最早的一项（事件优先，最长 300 秒）
ds_active_wait() {
    local t left w
    while [ "$ds_active" = "1" ] && [ "$ds_quit" != "1" ]; do
        if ! t=$(now) || ! ds_clock_valid "$t" || [ "$t" -lt "$ds_alarm_checked" ]; then
            ds_exit "时钟异常"
            ds_alarm_status=unknown
            ds_state_write
            return 0
        fi
        if [ "$ds_doze_checked" -gt 0 ]; then
            w=$((ds_doze_checked + DS_ACTIVE_TICK - t))
            if [ "$ds_doze_next" -gt 0 ]; then
                left=$((ds_doze_next - t))
                [ "$left" -lt "$w" ] && w=$left
            fi
        else
            w=$((ds_screen_off_ts + DS_DOZE_AT - t))
        fi
        [ "$w" -gt "$DS_ACTIVE_TICK" ] && w=$DS_ACTIVE_TICK
        [ "$w" -lt 1 ] && w=1
        ds_wait_sec=$w
        ds_event_wait "$ds_wait_sec"
        ds_tick
        [ "$ds_quit" = "1" ] && return 0
    done
}

# ============================ 进程 / 锁 =======================================

pid_is_ds() {
    local p="$1" cm cl
    case "$p" in ''|*[!0-9]*) return 1 ;; esac
    kill -0 "$p" 2>/dev/null || return 1
    IFS= read -r cm < "/proc/$p/comm" 2>/dev/null
    case "$cm" in EG_E) return 0 ;; esac
    cl=$(tr '\0' ' ' < "/proc/$p/cmdline" 2>/dev/null)
    case "$cl" in *egsc_deepsleep.sh*) return 0 ;; esac
    return 1
}

ds_pp=""
ds_alive_pid() {
    ds_pp=""
    [ -f "$PIDFILE" ] || return 1
    IFS= read -r ds_pp < "$PIDFILE" 2>/dev/null
    pid_is_ds "$ds_pp"
}

ds_lock_acquire() {
    local i p age
    i=0
    while [ "$i" -lt 10 ]; do
        if mkdir "$RUN_DIR/dsleep.lock.d" 2>/dev/null; then
            echo $$ > "$RUN_DIR/dsleep.lock.d/pid" 2>/dev/null
            return 0
        fi
        p=$(cat "$RUN_DIR/dsleep.lock.d/pid" 2>/dev/null)
        if pid_is_ds "$p"; then
            echo "$p" > "$PIDFILE" 2>/dev/null
            return 1
        fi
        sleep 0.2 2>/dev/null || sleep 1
        i=$((i + 1))
    done
    age=$(( $(now) - $(stat -c %Y "$RUN_DIR/dsleep.lock.d" 2>/dev/null || echo 0) ))
    if [ "$age" -lt 30 ]; then
        return 1
    fi
    rm -rf "$RUN_DIR/dsleep.lock.d" 2>/dev/null
    mkdir "$RUN_DIR/dsleep.lock.d" 2>/dev/null || return 1
    echo $$ > "$RUN_DIR/dsleep.lock.d/pid" 2>/dev/null
    return 0
}

ds_lock_release() {
    [ "$(cat "$RUN_DIR/dsleep.lock.d/pid" 2>/dev/null)" = "$$" ] && rm -rf "$RUN_DIR/dsleep.lock.d" 2>/dev/null
    return 0
}

ds_kill_children() {
    local p="$1" c
    [ -n "$p" ] || return 0
    for c in $(ps -A -o pid,ppid 2>/dev/null | awk -v pp="$p" '$2 == pp {print $1}'); do
        ds_kill_children "$c"
    done
    kill "$p" 2>/dev/null
}

ds_shutdown() {
    [ "$ds_shut" = "1" ] && exit 0
    ds_shut=1
    ds_idle_clear
    ds_alarm_status=unknown
    [ -n "$EVW" ] && kill "$EVW" 2>/dev/null
    [ -n "$ds_wait_pid" ] && ds_kill_children "$ds_wait_pid"
    [ -n "$BL_NODE" ] && pkill -f "inotifyd - $BL_NODE" 2>/dev/null
    pkill -f "logcat -b events -s screen_toggled" 2>/dev/null
    rm -f "$EV_FIFO" 2>/dev/null
    [ "$ds_active" = "1" ] && ds_exit "停止"
    ds_state_write
    rm -f "$PIDFILE" "$DS_EVENT_TMP" 2>/dev/null
    ds_lock_release
    exit 0
}

# ============================ 启动 / 停止辅助 =================================

ds_start_daemon() {
    ds_seed_conf
    ds_conf_load
    [ "$ds_enabled" = "1" ] || return 0
    ds_alive_pid && return 0
    mkdir -p "$RUN_DIR" 2>/dev/null
    rm -f "$PIDFILE" 2>/dev/null
    if command -v EG_E >/dev/null 2>&1; then
        if command -v setsid >/dev/null 2>&1; then
            EGSC_MODDIR="$MODDIR" setsid EG_E -s daemon < "$MODDIR/egsc_deepsleep.sh" >/dev/null 2>&1 &
        else
            EGSC_MODDIR="$MODDIR" EG_E -s daemon < "$MODDIR/egsc_deepsleep.sh" >/dev/null 2>&1 &
        fi
    else
        if command -v setsid >/dev/null 2>&1; then
            setsid sh "$MODDIR/egsc_deepsleep.sh" daemon </dev/null >/dev/null 2>&1 &
        else
            sh "$MODDIR/egsc_deepsleep.sh" daemon </dev/null >/dev/null 2>&1 &
        fi
    fi
    local i=0
    while [ "$i" -lt 10 ] && ! ds_alive_pid; do
        sleep 0.2 2>/dev/null || sleep 1
        i=$((i + 1))
    done
    return 0
}

ds_state_active_off() {
    rm -f "$DS_IDLE_FILE" 2>/dev/null
    [ -f "$DS_STATE_FILE" ] || return 0
    awk '/^dsphase=/{print "dsphase=waiting"; next} /^dsidle=/{print "dsidle=0"; next} /^dsalarm=/{print "dsalarm=unknown"; next} /^dsactive=/{print "dsactive=0"; next} {print}' \
        "$DS_STATE_FILE" | atomic_write "$DS_STATE_FILE" 0644
    ds_state_last=""
}

ds_stop_daemon() {
    if ds_alive_pid; then
        local p="$ds_pp" i=0
        kill -TERM "$p" 2>/dev/null
        while [ "$i" -lt 30 ] && kill -0 "$p" 2>/dev/null; do
            sleep 0.2 2>/dev/null || sleep 1
            i=$((i + 1))
        done
        kill -0 "$p" 2>/dev/null && kill -9 "$p" 2>/dev/null
    fi
    rm -f "$PIDFILE" 2>/dev/null
    # 兜底：进程被强杀没走 trap 时，按配置/快照还原
    ds_conf_load
    [ -f "$DS_SNAP" ] && ds_snap_restore_if_any
    ds_state_active_off
    return 0
}

# ============================ 主函数 ==========================================

ds_main() {
    mkdir -p "$RUN_DIR" 2>/dev/null
    ds_seed_conf
    ds_builtin_white_once
    ds_alive_pid && exit 0
    ds_shut=0
    ds_lock_acquire || exit 0
    ds_idle_clear
    echo $$ > "$PIDFILE" 2>/dev/null
    chmod 644 "$PIDFILE" 2>/dev/null
    trap 'ds_shutdown' 0 1 2 3 15
    ds_conf_load
    # 即使开关已关闭，也先处理上次异常退出留下的快照
    ds_snap_restore_if_any
    if [ -d "/data/adb/modules/NoActive" ] || [ -d "/data/adb/modules/noactive" ]; then
        exit 0
    fi
    if [ "$ds_enabled" != "1" ]; then
        exit 0
    fi
    ds_keep_doze
    # 事件源：inotifyd（背光/配置）> logcat screen_toggled > 定时
    EV_MODE="sleep"; WATCH_LIST=""; EV_LOG_OK=0
    if command -v inotifyd >/dev/null 2>&1; then
        [ -n "$BL_NODE" ] && WATCH_LIST="$BL_NODE:w"
        [ -f "$DSLEEP_CONF" ] && WATCH_LIST="${WATCH_LIST:+$WATCH_LIST }$DSLEEP_CONF:w"
        [ -n "$WATCH_LIST" ] && EV_MODE="inotify"
    fi
    command -v logcat >/dev/null 2>&1 && EV_LOG_OK=1
    [ "$EV_MODE" = "sleep" ] && [ "$EV_LOG_OK" = "1" ] && EV_MODE="logcat"
    ds_wait_pid=""
    rm -f "$DS_EVENT_TMP" "$EV_FIFO" 2>/dev/null
    while true; do
        ds_quit=0
        ds_tick
        [ "$ds_quit" = "1" ] && ds_shutdown
        if [ "$ds_active" = "1" ]; then
            ds_active_wait
            [ "$ds_quit" = "1" ] && ds_shutdown
        else
            sleep "$POLL_INTERVAL" &
            ds_wait_pid=$!
            wait $!
            ds_wait_pid=""
        fi
    done
}

# ============================ 命令接口 ========================================

cmd_get() {
    ds_seed_conf
    ds_builtin_white_once
    ds_conf_load
    local en run=0 st=off ph=waiting al=unknown idle=0 act=0 force=0
    en=${ds_enabled:-0}
    if ds_alive_pid; then run=1; fi
    if [ "$run" = "1" ] && [ -f "$DS_STATE_FILE" ]; then
        act=$(ds_state_val dsactive); idle=$(ds_state_val dsidle)
        ph=$(ds_state_val dsphase); al=$(ds_state_val dsalarm)
        force=$(ds_state_val dsforce)
        case "$act" in 0|1) ;; *) act=0 ;; esac
        case "$idle" in 0|1) ;; *) idle=0 ;; esac
        [ -n "$ph" ] || ph=waiting
        [ -n "$al" ] || al=unknown
        case "$force" in 0|1) ;; *) force=0 ;; esac
    fi
    if [ "$en" != "1" ]; then
        st=off; idle=0; act=0
    elif [ "$run" != "1" ]; then
        st=starting; idle=0; act=0
    elif [ "$idle" = "1" ]; then
        st=dozing
    elif [ "$act" = "1" ]; then
        st=armed
    else
        st=waiting
    fi
    echo "enable=$en"
    echo "running=$run"
    echo "state=$st"
    echo "phase=$ph"
    echo "alarm=$al"
    echo "idle=$idle"
    echo "active=$act"
    echo "force=$force"
    echo "white=$DS_WHITE"
    echo "push=$DS_PUSH"
}

cmd_set_enable() {
    local k="$1" v="$2"
    [ "$k" = "enable" ] || { echo "ERR key"; return 2; }
    case "$v" in 0|1) ;; *) echo "ERR value"; return 2 ;; esac
    ds_seed_conf
    ds_builtin_white_once
    if grep -q '^[[:space:]]*enable[[:space:]]*=' "$DSLEEP_CONF" 2>/dev/null; then
        awk -v v="$v" '{ t=$0; sub(/^[[:space:]]*/,"",t); if (t ~ /^enable[[:space:]]*=/) { print "enable=" v; next } print }' \
            "$DSLEEP_CONF" > "$DSLEEP_CONF.tmp" 2>/dev/null && mv -f "$DSLEEP_CONF.tmp" "$DSLEEP_CONF" 2>/dev/null
    else
        printf 'enable=%s\n' "$v" >> "$DSLEEP_CONF" 2>/dev/null
    fi
    chmod 644 "$DSLEEP_CONF" 2>/dev/null
    ds_conf_load
    if [ "$v" = "1" ]; then
        ds_start_daemon
    else
        ds_stop_daemon
        ds_conf_load
        ds_keep_doze
    fi
    echo OK
}

cmd_add() {
    local k="$1" p="$2" last
    case "$k" in white|push|nice) ;; *) echo "ERR key"; return 2 ;; esac
    if [ "$k" = "push" ]; then
        is_push_entry "$p" || { echo "ERR pkg"; return 2; }
    else
        is_pkg_name "$p" || { echo "ERR pkg"; return 2; }
    fi
    ds_seed_conf
    ds_builtin_white_once
    ds_conf_load
    case "$k" in
        white) ds_list_has "$DS_WHITE" "$p" && { echo OK; return 0; } ;;
        push)  ds_list_has "$DS_PUSH" "$p" && { echo OK; return 0; } ;;
        nice)  ds_list_has "$DS_NICE" "$p" && { echo OK; return 0; } ;;
    esac
    last=""
    [ -f "$DSLEEP_CONF" ] && last=$(tail -c 1 "$DSLEEP_CONF" 2>/dev/null)
    [ -n "$last" ] && printf '\n' >> "$DSLEEP_CONF" 2>/dev/null
    printf '%s=%s\n' "$k" "$p" >> "$DSLEEP_CONF" 2>/dev/null
    chmod 644 "$DSLEEP_CONF" 2>/dev/null
    if [ "$k" = "white" ]; then
        timeout 2 dumpsys deviceidle whitelist "+$p" >/dev/null 2>&1
        timeout 2 cmd deviceidle whitelist "+$p" >/dev/null 2>&1
    fi
    echo OK
}

cmd_del() {
    local k="$1" p="$2" hit=0
    case "$k" in white|push|nice) ;; *) echo "ERR key"; return 2 ;; esac
    if [ "$k" = "push" ]; then
        is_push_entry "$p" || { echo "ERR pkg"; return 2; }
    else
        is_pkg_name "$p" || { echo "ERR pkg"; return 2; }
    fi
    ds_seed_conf
    ds_builtin_white_once
    ds_conf_load
    case "$k" in
        white) ds_list_has "$DS_WHITE" "$p" && hit=1 ;;
        push)  ds_list_has "$DS_PUSH" "$p" && hit=1 ;;
        nice)  ds_list_has "$DS_NICE" "$p" && hit=1 ;;
    esac
    [ "$hit" = 1 ] || { echo OK; return 0; }
    awk -v k="$k" -v p="$p" '
        { line=$0; sub(/^[[:space:]]*/,"",line)
          if (index(line, k"=") == 1) {
              v=substr(line, length(k)+2); sub(/[[:space:]]*#.*$/,"",v); gsub(/[[:space:]]/,"",v)
              n=split(v, a, ","); keep=""
              for (i=1;i<=n;i++) if (a[i] != p && a[i] != "") keep = keep (keep==""?"":",") a[i]
              if (keep == "") next
              print k"="keep; next
          }
          print
        }' "$DSLEEP_CONF" > "$DSLEEP_CONF.tmp" 2>/dev/null && mv -f "$DSLEEP_CONF.tmp" "$DSLEEP_CONF" 2>/dev/null
    chmod 644 "$DSLEEP_CONF" 2>/dev/null
    if [ "$k" = "white" ]; then
        ds_conf_load
        ds_white_del "$p"
    fi
    echo OK
}

cmd_boot() {
    ds_seed_conf
    ds_builtin_white_once
    mkdir -p "$RUN_DIR" 2>/dev/null
    ds_conf_load
    # 上次异常退出留下的快照/强制空闲先还原
    [ -f "$DS_SNAP" ] && ds_snap_restore_if_any
    if [ "$ds_enabled" = "1" ]; then
        ds_keep_doze
        ds_start_daemon
    else
        ds_doze_sent=0
        ds_keep_doze
    fi
}

cmd_ensure() {
    ds_seed_conf
    ds_builtin_white_once
    ds_conf_load
    if [ "$ds_enabled" = "1" ]; then
        ds_alive_pid || ds_start_daemon
    else
        ds_alive_pid && ds_stop_daemon
    fi
}

cmd_keep() {
    ds_seed_conf
    ds_builtin_white_once
    ds_conf_load
    ds_keep_doze
    echo OK
}

case "${1:-}" in
    daemon) ds_main ;;
    boot) cmd_boot ;;
    ensure) cmd_ensure ;;
    get) cmd_get ;;
    set) cmd_set_enable "${2:-}" "${3:-}" ;;
    add) cmd_add "${2:-}" "${3:-}" ;;
    del) cmd_del "${2:-}" "${3:-}" ;;
    stop) ds_stop_daemon ;;
    sync|keep|--keep) cmd_keep ;;
    *)
        echo "usage: $0 daemon|boot|ensure|get|set enable 0|1|add white|push|nice pkg|del white|push|nice pkg|stop|sync"
        exit 2
        ;;
esac
exit 0
