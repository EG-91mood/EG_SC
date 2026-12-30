policy_num=(0 6)
counters=(0 1)
cpu_groups=(background system-background foreground top-app)
cpu_govers=(
    "freq=(conservative conservative walt walt)"
    "freq=(conservative conservative walt walt)"
)
min_freqs=(
    "freq=(556800 556800 748800 748800)"
    "freq=(1017600 1017600 1017600 1017600)"
)

max_freqs=(
    "freq=(1996800 2227200 2400000 2918400)"
    "freq=(2296800 2438400 2649600 3283200)"
)

cpu_sets=(
    "group=('0-2' '0-2' '0-3' '0-3')"
    "group=('0-3' '0-3' '0-3' '0-3')"
    "group=('0-5' '0-5' '0-5' '0-7')"
    "group=('0-5' '0-5' '0-5' '0-7')"
)

gpu_freqs=(
    "freq=(389 443 525 607)"
)

gpu_pwrlevels=(
    "freq=(0 0 0 0)"
)
gpu_boost=(
    "freq=(0 0 0 0)"
)

cpu_online=(
    "core=7 freq=(0 0 0 1)"
)

uclamp_min=(
    "grp=top-app freq=(5 5 5 10)"
    "grp=foreground freq=(5 5 5 10)"
    "grp=dex2oat freq=(5 5 5 10)"
)

powersave_func() {
     	sys_write "90" /sys/devices/system/cpu/cpu0/cpufreq/conservative/up_threshold
	    sys_write "90" /sys/devices/system/cpu/cpu6/cpufreq/conservative/up_threshold
	    sys_write "1" /sys/devices/system/cpu/cpu0/cpufreq/conservative/freq_step
	    sys_write "1" /sys/devices/system/cpu/cpu6/cpufreq/conservative/freq_step
     	sys_write "60" /sys/devices/system/cpu/cpu0/cpufreq/conservative/down_threshold
        sys_write "60" /sys/devices/system/cpu/cpu6/cpufreq/conservative/down_threshold
	    sys_write "1" /sys/devices/system/cpu/cpu0/cpufreq/conservative/sampling_down_factor
	    sys_write "1" /sys/devices/system/cpu/cpu6/cpufreq/conservative/sampling_down_factor
	    sys_write "1" /sys/devices/system/cpu/cpu0/cpufreq/conservative/ignore_nice_load
	    sys_write "1" /sys/devices/system/cpu/cpu6/cpufreq/conservative/ignore_nice_load
}

balance_func() {
     	sys_write "90" /sys/devices/system/cpu/cpu0/cpufreq/conservative/up_threshold
	    sys_write "90" /sys/devices/system/cpu/cpu6/cpufreq/conservative/up_threshold
	    sys_write "1" /sys/devices/system/cpu/cpu0/cpufreq/conservative/freq_step
	    sys_write "1" /sys/devices/system/cpu/cpu6/cpufreq/conservative/freq_step
     	sys_write "55" /sys/devices/system/cpu/cpu0/cpufreq/conservative/down_threshold
        sys_write "55" /sys/devices/system/cpu/cpu6/cpufreq/conservative/down_threshold
	    sys_write "1" /sys/devices/system/cpu/cpu0/cpufreq/conservative/sampling_down_factor
	    sys_write "1" /sys/devices/system/cpu/cpu6/cpufreq/conservative/sampling_down_factor
	    sys_write "1" /sys/devices/system/cpu/cpu0/cpufreq/conservative/ignore_nice_load
	    sys_write "1" /sys/devices/system/cpu/cpu6/cpufreq/conservative/ignore_nice_load
}



performance_func() {
        sys_write "85" /sys/devices/system/cpu/cpu0/cpufreq/walt/hispeed_load
     	sys_write "85" /sys/devices/system/cpu/cpu6/cpufreq/walt/hispeed_load
     	sys_write "960000" /sys/devices/system/cpu/cpu0/cpufreq/walt/hispeed_freq
     	sys_write "0" /sys/devices/system/cpu/cpu6/cpufreq/walt/hispeed_freq
}

fast_func() {
        sys_write "80" /sys/devices/system/cpu/cpu0/cpufreq/walt/hispeed_load
     	sys_write "80" /sys/devices/system/cpu/cpu6/cpufreq/walt/hispeed_load
     	sys_write "1363200" /sys/devices/system/cpu/cpu0/cpufreq/walt/hispeed_freq
     	sys_write "1401600" /sys/devices/system/cpu/cpu6/cpufreq/walt/hispeed_freq
}