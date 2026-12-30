#!/system/bin/sh


{
	until [ -d /data ]; do
		sleep 1
	done

	rm -f /data/powercfg.json
	rm -f /data/powercfg.sh
	# 停止无障碍守护进程
	if [ -f /data/adb/EG_SC/guard.pid ]; then
		_gp=$(cat /data/adb/EG_SC/guard.pid 2>/dev/null | tr -cd '0-9')
		[ -n "$_gp" ] && kill "$_gp" 2>/dev/null
	fi
	# 停止耗电采样守护进程（EG_D）
	if [ -f /data/adb/EG_SC/power.pid ]; then
		_pp=$(cat /data/adb/EG_SC/power.pid 2>/dev/null | tr -cd '0-9')
		[ -n "$_pp" ] && kill "$_pp" 2>/dev/null
	fi
	# 停止深度睡眠守护并还原（撤销 force-idle、临时白名单）
	if [ -f /data/adb/modules/EG_SC/egsc_deepsleep.sh ]; then
		sh /data/adb/modules/EG_SC/egsc_deepsleep.sh stop >/dev/null 2>&1
	elif [ -f /data/adb/EG_SC/ds.pid ]; then
		_dp=$(cat /data/adb/EG_SC/ds.pid 2>/dev/null | tr -cd '0-9')
		[ -n "$_dp" ] && kill "$_dp" 2>/dev/null
	fi
	# 停止日用静止配置守护（若处于静止状态会先恢复当前日用配置）
	if [ -f /data/adb/modules/EG_SC/egsc_idle.sh ]; then
		sh /data/adb/modules/EG_SC/egsc_idle.sh stop >/dev/null 2>&1
	elif [ -f /data/adb/EG_SC/idle.pid ]; then
		_ip=$(cat /data/adb/EG_SC/idle.pid 2>/dev/null | tr -cd '0-9')
		[ -n "$_ip" ] && kill "$_ip" 2>/dev/null
	fi
	# 卸载前还原 GPU boost 节点（若用户开启过禁止 GPU Boost）
	if [ -f /data/adb/modules/EG_SC/egsc_gpuboost.sh ]; then
		sh /data/adb/modules/EG_SC/egsc_gpuboost.sh restore >/dev/null 2>&1
	fi
	# 停止刷新率守护并恢复系统自动刷新率（关闭用户自选的面板锁定与档位键）
	if [ -f /data/adb/modules/EG_SC/egsc_refresh.sh ]; then
		sh /data/adb/modules/EG_SC/egsc_refresh.sh off >/dev/null 2>&1
	fi
	# 脚本已不存在时兜底清理刷新率守护/输入监听进程
	for _pf in /data/adb/EG_SC/refresh.pid /data/adb/EG_SC/refresh_touch.pid /data/adb/EG_SC/refresh_getevent.pid; do
		[ -f "$_pf" ] || continue
		_pid=$(tr -cd '0-9' < "$_pf" 2>/dev/null)
		[ -n "$_pid" ] && kill "$_pid" 2>/dev/null
	done
	rm -rf /data/adb/EG_SC
} & # do not block boot
