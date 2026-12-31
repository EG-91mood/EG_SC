#!/system/bin/sh
# EG_SC 的 Scene 接管入口（刷入时选择「Scene 接管」后由模块复制到 /data/powercfg.sh）
# Scene 通过 `sh /data/powercfg.sh <mode>` 切换档位：
#   init -> balance（Scene 初始化/切换配置时调用）
#   powersave / balance / performance / fast -> 对应 EG_SC 四档
#   pedestal -> performance；auto -> balance
#
# 配置类型：
#   - 前台是游戏（Scene strict 模式 top_app 环境变量 / EG_SC foreground.state / games.list 判定）
#     -> profile=game（游戏配置）
#   - 其它应用 -> profile=daily（日用配置）
# 这样 Scene 接管下打开游戏会走游戏配置，打开普通应用走日用配置。

EGSC_DIR=/data/adb/EG_SC

for _d in /data/adb/modules/EG_SC /data/adb/modules_update/EG_SC; do
    if [ -f "$_d/power_switch.sh" ]; then
        MOD="$_d"
        break
    fi
done
[ -n "$MOD" ] || exit 0

case "$1" in
    init|auto)                          mode=balance ;;
    pedestal)                           mode=performance ;;
    powersave|balance|performance|fast) mode="$1" ;;
    *) exit 0 ;;
esac

# 当前前台包名判定：
#   1) Scene strict 模式会 export top_app=<前台包名>
#   2) 回退 EG_SC App 发布的 foreground.state（<wallMs> <pkg> <game>，15 秒内有效）
#   3) 最后回退 Scene 属性 vtools.powercfg_app（旧版在脚本返回后才写入，可能滞后）
APP=""
GAME=0
STATE="$EGSC_DIR/foreground.state"
_ts=0
_fp=""
_fg=0
if [ -r "$STATE" ]; then
    IFS=' ' read -r _ts _fp _fg < "$STATE" 2>/dev/null
    case "$_ts" in ''|*[!0-9]*) _ts=0 ;; esac
fi

case "${top_app:-}" in
    ''|*[!A-Za-z0-9_.]*) ;;
    *) APP="$top_app" ;;
esac

if [ -z "$APP" ] && [ -n "$_fp" ] && [ "$_ts" -gt 0 ]; then
    _now=$(date +%s 2>/dev/null)
    case "$_now" in ''|*[!0-9]*) _now=0 ;; esac
    _age=$((_now * 1000 - _ts))
    if [ "$_age" -le 15000 ] && [ "$_age" -ge -5000 ]; then
        APP="$_fp"
    fi
fi

if [ -z "$APP" ]; then
    _pp=$(getprop vtools.powercfg_app 2>/dev/null | tr -d '\r\n')
    case "$_pp" in
        ''|*[!A-Za-z0-9_.]*) ;;
        *) APP="$_pp" ;;
    esac
fi

if [ -n "$APP" ]; then
    # foreground.state 中包名一致时直接采用其游戏标记
    if [ "$_fp" = "$APP" ]; then
        case "$_fg" in 1) GAME=1 ;; esac
    fi
    # 再查 EG_SC App 发布的游戏清单（新增/手动游戏也能识别）
    if [ "$GAME" != "1" ] && [ -f "$EGSC_DIR/games.list" ]; then
        grep -qxF "$APP" "$EGSC_DIR/games.list" 2>/dev/null && GAME=1
    fi
fi

if [ "$GAME" = "1" ]; then
    profile=game
else
    profile=daily
fi

EGSC_FORCE_APPLY=1 EGSC_QUIET=1 sh "$MOD/power_switch.sh" "$mode" "$profile" >/dev/null 2>&1
exit 0
