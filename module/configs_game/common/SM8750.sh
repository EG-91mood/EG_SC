policy_num=(0 6)
counters=(0 1)
cpu_groups=(background system-background foreground top-app)
cpu_govers=(
    "freq=(walt walt walt performance)"
    "freq=(walt walt walt performance)"
)
min_freqs=(
    "freq=(556800 748000 960000 960000)"
    "freq=(1017600 1017600 1017600 1017600)"
)

max_freqs=(
    "freq=(2227200 2400000 2918400 3532800)"
    "freq=(2438400 2649600 3283600 4340000)"
)

cpu_sets=(
    "group=('0-3' '0-3' '0-3' '0-3')"
    "group=('0-3' '0-3' '0-3' '0-3')"
    "group=('0-7' '0-7' '0-7' '0-7')"
    "group=('0-7' '0-7' '0-7' '0-7')"
)

gpu_freqs=(
    "freq=(607 660 1100 1100)"
)

gpu_pwrlevels=(
    "freq=(0 0 0 0)"
)
gpu_boost=(
    "freq=(1 1 1 1)"
)

cpu_online=(
    "core=7 freq=(1 1 1 1)"
)

uclamp_min=(
    "grp=top-app freq=(10 10 10 10)"
    "grp=foreground freq=(10 10 10 10)"
    "grp=dex2oat freq=(10 10 10 10)"
)

powersave_func() {
     	sys_write "90" /sys/devices/system/cpu/cpu0/cpufreq/walt/hispeed_load
     	sys_write "90" /sys/devices/system/cpu/cpu6/cpufreq/walt/hispeed_load
     	sys_write "1" /sys/devices/system/cpu/cpu0/cpufreq/walt/pl
     	sys_write "1" /sys/devices/system/cpu/cpu6/cpufreq/walt/pl
     	sys_write "0" /sys/devices/system/cpu/cpu0/cpufreq/walt/rtg_boost_freq
     	sys_write "0" /sys/devices/system/cpu/cpu6/cpufreq/walt/rtg_boost_freq
     	sys_write "1363200" /sys/devices/system/cpu/cpu0/cpufreq/walt/hispeed_freq
     	sys_write "1401600" /sys/devices/system/cpu/cpu6/cpufreq/walt/hispeed_freq
}

balance_func() {
     	sys_write "85" /sys/devices/system/cpu/cpu0/cpufreq/walt/hispeed_load
     	sys_write "85" /sys/devices/system/cpu/cpu6/cpufreq/walt/hispeed_load
     	sys_write "1" /sys/devices/system/cpu/cpu0/cpufreq/walt/pl
     	sys_write "1" /sys/devices/system/cpu/cpu6/cpufreq/walt/pl
     	sys_write "0" /sys/devices/system/cpu/cpu0/cpufreq/walt/rtg_boost_freq
     	sys_write "0" /sys/devices/system/cpu/cpu6/cpufreq/walt/rtg_boost_freq
     	sys_write "1363200" /sys/devices/system/cpu/cpu0/cpufreq/walt/hispeed_freq
     	sys_write "1689600" /sys/devices/system/cpu/cpu6/cpufreq/walt/hispeed_freq
}



performance_func() {
        sys_write "1" /sys/devices/system/cpu/cpu0/cpufreq/walt/pl
     	sys_write "1" /sys/devices/system/cpu/cpu6/cpufreq/walt/pl
        sys_write "80" /sys/devices/system/cpu/cpu0/cpufreq/walt/hispeed_load
     	sys_write "80" /sys/devices/system/cpu/cpu6/cpufreq/walt/hispeed_load
     	sys_write "1363200" /sys/devices/system/cpu/cpu0/cpufreq/walt/hispeed_freq
     	sys_write "1689600" /sys/devices/system/cpu/cpu6/cpufreq/walt/hispeed_freq
}

fast_func() {
}
