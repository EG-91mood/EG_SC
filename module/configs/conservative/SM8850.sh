policy_num=(0 6)
counters=(0 1)
cpu_groups=(background system-background foreground top-app)
cpu_govers=(
    "freq=(conservative conservative walt walt)"
    "freq=(conservative conservative walt walt)"
)

min_freqs=(
    "freq=(537600 691200 787200 883200)"
    "freq=(768000 768000 1017600 1017600)"
)

max_freqs=(
    "freq=(2112000 2361600 2611200 2899200)"
    "freq=(1977600 2227200 3398400 3129600)"
)

cpu_sets=(
    "group=('0-2' '0-2' '0-3' '0-3')"
    "group=('0-2' '0-2' '0-3' '0-3')"
    "group=('0-5' '0-5' '0-5' '0-7')"
    "group=('0-5' '0-5' '0-5' '0-7')"
)

gpu_freqs=(
    "freq=(382 422 461 578)"
)

gpu_pwrlevels=(
    "freq=(0 0 0 0)"
)
gpu_boost=(
    "freq=(0 0 0 0)"
)

cpu_online=(
    "core=6 freq=(0 0 0 1)"
    "core=7 freq=(0 0 0 1)"
)

uclamp_min=(
    "grp=top-app freq=(5 5 5 10)"
    "grp=foreground freq=(5 5 5 10)"
    "grp=dex2oat freq=(5 5 5 10)"
)

powersave_func() {
     	sys_write "90" /sys/devices/system/cpu/cpu0/cpufreq/conservative/up_threshold
	    sys_write "1" /sys/devices/system/cpu/cpu0/cpufreq/conservative/freq_step
     	sys_write "60" /sys/devices/system/cpu/cpu0/cpufreq/conservative/down_threshold
	    sys_write "1" /sys/devices/system/cpu/cpu0/cpufreq/conservative/sampling_down_factor
	    sys_write "1" /sys/devices/system/cpu/cpu0/cpufreq/conservative/ignore_nice_load
}

balance_func() {
     	sys_write "90" /sys/devices/system/cpu/cpu0/cpufreq/conservative/up_threshold
	    sys_write "1" /sys/devices/system/cpu/cpu0/cpufreq/conservative/freq_step
     	sys_write "55" /sys/devices/system/cpu/cpu0/cpufreq/conservative/down_threshold
	    sys_write "1" /sys/devices/system/cpu/cpu0/cpufreq/conservative/sampling_down_factor
	    sys_write "1" /sys/devices/system/cpu/cpu0/cpufreq/conservative/ignore_nice_load
}



performance_func() {
        sys_write "85" /sys/devices/system/cpu/cpu0/cpufreq/walt/hispeed_load
     	sys_write "1" /sys/devices/system/cpu/cpu0/cpufreq/walt/pl
     	sys_write "0" /sys/devices/system/cpu/cpu0/cpufreq/walt/rtg_boost_freq
     	sys_write "998400" /sys/devices/system/cpu/cpu0/cpufreq/walt/hispeed_freq
}

fast_func() {
       sys_write "80" /sys/devices/system/cpu/cpu0/cpufreq/walt/hispeed_load
       sys_write "80" /sys/devices/system/cpu/cpu6/cpufreq/walt/hispeed_load
     	sys_write "1" /sys/devices/system/cpu/cpu6/cpufreq/walt/pl
       sys_write "1440000" /sys/devices/system/cpu/cpu0/cpufreq/walt/hispeed_freq
       sys_write "1497600" /sys/devices/system/cpu/cpu6/cpufreq/walt/hispeed_freq
}