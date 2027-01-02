#!/system/bin/sh
ui_print '调度介绍'
ui_print "=============================================="
ui_print '适配骁龙8E/8E5机型'
ui_print '请保证手机使用原厂GPU降压'
ui_print '在日用配置中调度自带全局日用线程'
ui_print '日用配置统一：通用版与 ColorOS 专用版共用同一套（按 WALT / Conservative 调度器分两套）'
ui_print '刷入时可选择：CPU 调速器 / 游戏配置版本 / 调度接管方式（60 秒未按键沿用上次）'
ui_print '只区分通用版和 ColorOS 版游戏配置，可在 App 控制页随时切换'
ui_print '--------------------------------------------------'

ui_print '游戏配置版本介绍和使用教程'
ui_print '--------------------------------------------------'
ui_print '通用版'
ui_print '适配各种系统相当于第三方调度'
ui_print '日用配置支持 省电 / 均衡 / 性能 / 极速 四种模式可切换'
ui_print '游戏配置独立，识别到的游戏统一使用游戏配置（支持省电/均衡/性能/性能拉满，应用可单独指定任意档位）'
ui_print '游戏默认：王者荣耀默认均衡，其他游戏默认性能'
ui_print "=================="
ui_print '均衡模式'
ui_print '适用于负载比较小的比如王者荣耀等游戏'
ui_print "=================="
ui_print '性能模式'
ui_print '适用于中负载FPS类等游戏'
ui_print "=================="
ui_print '性能拉满'
ui_print '适用于高负载游戏'
ui_print "=================="
ui_print '游戏需要搭配第三方游戏线程使用'
ui_print '-----------------------------------------------------------------'
ui_print 'ColorOS 专用版'
ui_print '专门为ColorOS系统适配调度'
ui_print '使用该调度请保证gameopt(官方线程) Horae(温控) oiface(官方调度)这些进程运行正常'
ui_print '日用配置与通用版完全一致，同样支持 省电 / 均衡 / 性能 / 极速 四种模式'
ui_print '游戏配置独立，识别到的游戏统一使用游戏配置（支持限频风驰/原版增强风驰/原版 Walt调度/性能拉满，应用可单独指定任意档位）'
ui_print '游戏默认：王者荣耀默认限频风驰，其他游戏默认原版 Walt调度'
ui_print "=================="
ui_print '限频风驰'
ui_print '适用于负载比较小的游戏（原省电档）'
ui_print "=================="
ui_print '原版增强风驰'
ui_print '适用于中低负载游戏（原均衡档）'
ui_print "=================="
ui_print '原版 Walt调度'
ui_print '适用于中高负载游戏（原性能档）'
ui_print "=================="
ui_print '性能拉满'
ui_print '适用于高负载游戏（原极速档）'
ui_print "=============================================="
ui_print '组织726722833'


soc_model=`getprop ro.soc.model`
soc_key=$soc_model
case "$soc_key" in
    *-*) soc_key=${soc_key%%-*} ;;
esac
ui_print "处理器的型号为：$soc_model"

if [ ! -f $MODPATH/configs/walt/$soc_model.sh ] \
   && [ ! -f $MODPATH/configs/walt/$soc_key.sh ]; then
    ui_print 你的处理器不受支持！
    abort
fi

read_key_event() {
    if command -v timeout >/dev/null 2>&1; then
        timeout "$1" getevent -c 1 2>/dev/null | grep -m1 -E '0001 007[23] (00000001|1)([[:space:]]|$)|KEY_VOLUME(UP|DOWN) +DOWN([[:space:]]|$)'
        return
    fi
    # 兜底：环境没有 timeout 命令时，用后台进程 + sleep 计时
    _tmp="${TMPDIR:-/tmp}/.vk_event_$$"
    rm -f "$_tmp"
    getevent -c 1 > "$_tmp" 2>/dev/null &
    _pid=$!
    sleep "$1"
    kill "$_pid" 2>/dev/null
    wait "$_pid" 2>/dev/null
    cat "$_tmp" 2>/dev/null | grep -m1 -E '0001 007[23] (00000001|1)([[:space:]]|$)|KEY_VOLUME(UP|DOWN) +DOWN([[:space:]]|$)'
    rm -f "$_tmp"
}

# 等待一次音量键选择，$1=超时秒数；输出 up / down / timeout
wait_volumekey() {
    _start=$(date +%s)
    while :; do
        _ev=$(read_key_event 3)
        case "$_ev" in
            *KEY_VOLUMEUP*|*"0001 0073"*)
                echo up
                return 0
                ;;
            *KEY_VOLUMEDOWN*|*"0001 0072"*)
                echo down
                return 0
                ;;
        esac
        _now=$(date +%s)
        [ $((_now - _start)) -ge "$1" ] && { echo timeout; return 0; }
        [ -n "$_ev" ] && sleep 1
    done
}

HAS_GETEVENT=0
command -v getevent >/dev/null 2>&1 && HAS_GETEVENT=1

EGSC_DIR=/data/adb/EG_SC
mkdir -p $EGSC_DIR 2>/dev/null
# 清理历史调试日志（保留 power-*.log：App 耗电统计要导入）
for _lf in "$EGSC_DIR"/*.log; do
    [ -f "$_lf" ] || continue
    case "${_lf##*/}" in power-*.log) continue ;; esac
    rm -f "$_lf" 2>/dev/null
done
rm -f $EGSC_DIR/*.log.tmp $MODPATH/debug.log $MODPATH/debug.log.tmp /data/adb/modules/EG_SC/debug.log 2>/dev/null

# 读取上次选择（variant 持久化在 /data/adb/EG_SC/variant：<base>_<gov>）
OLD_BASE=""
OLD_GOV="walt"
_old=$(cat $EGSC_DIR/variant 2>/dev/null | tr -d '\r\n')
[ -z "$_old" ] && _old=$(cat $MODPATH/variant 2>/dev/null | tr -d '\r\n')
case "$_old" in
    common*)  OLD_BASE=common ;;
    coloros*) OLD_BASE=coloros ;;
esac
case "$_old" in
    *_conservative) OLD_GOV=conservative ;;
    *) OLD_GOV=walt ;;
esac

# 1) CPU 调速器（最高优先级：第一位询问）
GOV=""
if [ "$HAS_GETEVENT" = "1" ]; then
    ui_print ""
    ui_print "=============================================="
    ui_print "  选择 CPU 调速器"
    ui_print "    音量上键  ->  WALT"
    ui_print "    音量下键  ->  Conservative（保守）"
    ui_print "  超时未按键沿用上次：$([ "$OLD_GOV" = "conservative" ] && echo "Conservative（保守）" || echo "WALT")"
    ui_print "=============================================="
    ui_print ""
    _key=$(wait_volumekey 60)
    case "$_key" in
        up)      GOV=walt ;;
        down)    GOV=conservative ;;
        timeout) GOV=$OLD_GOV ;;
    esac
fi
if [ -z "$GOV" ]; then
    GOV=$OLD_GOV
fi
ui_print "CPU 调速器已选择：$([ "$GOV" = "conservative" ] && echo "Conservative（保守）" || echo "WALT")"

# 2) 游戏配置版本
BASE=""
if [ "$HAS_GETEVENT" = "1" ]; then
    ui_print ""
    ui_print "=============================================="
    ui_print "  选择游戏配置版本（按对应音量键，日用配置已统一）"
    ui_print "    音量上键  ->  通用版"
    ui_print "    音量下键  ->  ColorOS 专用版"
    ui_print "  超时未按键沿用上次：$([ "$OLD_BASE" = "common" ] && echo "通用版" || echo "ColorOS 专用版")"
    ui_print "=============================================="
    ui_print ""
    _key=$(wait_volumekey 60)
    case "$_key" in
        up)      BASE=common ;;
        down)    BASE=coloros ;;
        timeout) BASE=${OLD_BASE:-coloros} ;;
    esac
fi
if [ -z "$BASE" ]; then
    if [ -n "$OLD_BASE" ]; then
        BASE=$OLD_BASE
        ui_print "未检测到音量键，游戏配置版本沿用上次：$([ "$BASE" = "common" ] && echo 通用版 || echo ColorOS 专用版)"
    else
        BASE=coloros
        ui_print "未检测到音量键，游戏配置版本默认：ColorOS 专用版"
    fi
else
    ui_print "游戏配置版本已选择：$([ "$BASE" = "common" ] && echo 通用版 || echo ColorOS 专用版)"
fi

# 接管方式：app = 本 App 接管（默认）；scene = Scene 接管（生成 /data/powercfg.sh 供 Scene 调档）
OLD_TAKEOVER=""
if [ -f "$EGSC_DIR/takeover" ]; then
    OLD_TAKEOVER=$(cat "$EGSC_DIR/takeover" 2>/dev/null | tr -d ' \r\n')
fi
case "$OLD_TAKEOVER" in
    scene|app) ;;
    *) OLD_TAKEOVER=app ;;
esac
TAKEOVER=""
if [ "$HAS_GETEVENT" = "1" ]; then
    ui_print ""
    ui_print "=============================================="
    ui_print "  选择调度接管方式"
    ui_print "    音量上键  ->  本 App 接管（EG_SC 自动识别前台并切档）"
    ui_print "    音量下键  ->  Scene 接管（生成 /data/powercfg.sh，由 Scene 调档）"
    ui_print "  超时未按键沿用上次：$([ "$OLD_TAKEOVER" = "scene" ] && echo "Scene 接管" || echo "本 App 接管")"
    ui_print "=============================================="
    ui_print ""
    _key=$(wait_volumekey 60)
    case "$_key" in
        up)   TAKEOVER=app ;;
        down) TAKEOVER=scene ;;
    esac
fi
if [ -z "$TAKEOVER" ]; then
    TAKEOVER=$OLD_TAKEOVER
fi
if [ "$TAKEOVER" = "scene" ]; then
    ui_print "调度接管方式：Scene 接管"
else
    TAKEOVER=app
    ui_print "调度接管方式：本 App 接管"
fi

# 组合 variant：游戏配置版本 + 调速器
VARIANT="${BASE}_${GOV}"
ui_print ""
ui_print "最终配置：$VARIANT ($soc_model)"

echo $VARIANT > $MODPATH/variant
echo $VARIANT > $EGSC_DIR/variant
echo $TAKEOVER > $EGSC_DIR/takeover
chmod 644 $MODPATH/variant $EGSC_DIR/variant $EGSC_DIR/takeover 2>/dev/null

# 接管方式落地：Scene 接管复制 powercfg 入口到 /data；本 App 接管清理旧入口
if [ "$TAKEOVER" = "scene" ] && [ -f "$MODPATH/powercfg.sh" ] && [ -f "$MODPATH/powercfg.json" ]; then
    command -v chattr >/dev/null 2>&1 && chattr -i /data/powercfg.sh /data/powercfg.json 2>/dev/null
    cp -f "$MODPATH/powercfg.sh" /data/powercfg.sh 2>/dev/null
    cp -f "$MODPATH/powercfg.json" /data/powercfg.json 2>/dev/null
    chmod 755 /data/powercfg.sh 2>/dev/null
    chmod 644 /data/powercfg.json 2>/dev/null
    if [ -s /data/powercfg.sh ]; then
        ui_print "Scene 接管入口已生成：/data/powercfg.sh"
    else
        ui_print "提示：/data/powercfg.sh 写入失败，开机后会重试"
    fi
else
    rm -f /data/powercfg.sh /data/powercfg.json 2>/dev/null
fi

set_perm_recursive $MODPATH 0 0 0755 0644

# ---------- 刷入时自动安装内置配置 App ----------
if [ -f $MODPATH/EG_SC.apk ]; then
    ui_print ""
    ui_print "正在安装 EG_SC 配置 App..."
    if pm install -r -d $MODPATH/EG_SC.apk >/dev/null 2>&1 \
       || cmd package install -r -d $MODPATH/EG_SC.apk >/dev/null 2>&1; then
        ui_print "EG_SC 已安装（若未生效，开机后会自动再安装一次）"
    else
        ui_print "刷入阶段暂未安装成功，开机后会自动补装"
    fi
fi
