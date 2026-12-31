#!/system/bin/sh
# EG_SC 的 Scene 接管入口（刷入时选择「Scene 接管」后由模块复制到 /data/powercfg.sh）
# Scene 通过 `sh /data/powercfg.sh <mode>` 切换档位：
#   init -> balance（Scene 初始化/切换配置时调用）
#   powersave / balance / performance / fast -> 对应 EG_SC 日用四档
#   pedestal -> performance；auto -> balance
# Scene 接管只切换 EG_SC 的日用基础配置；EG_SC App 的应用规则/游戏配置自动切档在 Scene 接管下停用。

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

EGSC_FORCE_APPLY=1 EGSC_QUIET=1 sh "$MOD/power_switch.sh" "$mode" daily >/dev/null 2>&1
exit 0
