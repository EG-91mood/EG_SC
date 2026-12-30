policy_num=(0 6)
counters=(0 1)
cpu_groups=(background system-background foreground top-app)
cpu_govers=(
    "freq=(scx scx walt performance)"
    "freq=(scx scx walt performance)"
)
min_freqs=(
    "freq=(556800 556800 556800 556800)"
    "freq=(1017600 1017600 1017600 1017600)"
)

max_freqs=(
    "freq=(2745600 3532800 3532800 3532800)"
    "freq=(2841600 4340000 4340000 4340000)"
)

cpu_sets=(
    "group=('0-2' '0-2' '0-3' '0-3')"
    "group=('0-2' '0-2' '0-3' '0-3')"
    "group=('0-7' '0-7' '0-7' '0-7')"
    "group=('0-7' '0-7' '0-7' '0-7')"
)

gpu_freqs=(
    "freq=(1100 1100 1100 1100)"
)

gpu_pwrlevels=(
    "freq=(6 6 0 0)"
)
gpu_boost=(
    "freq=(1 1 1 1)"
)

cpu_online=(
    "core=7 freq=(1 1 1 1)"
)

uclamp_min=(
    "grp=top-app freq=(50 50 10 10)"
    "grp=foreground freq=(50 50 10 10)"
    "grp=dex2oat freq=(50 50 10 10)"
)

powersave_func() {
        sys_write "80" /sys/devices/system/cpu/cpu0/cpufreq/scx/target_loads
        sys_write "80" /sys/devices/system/cpu/cpu6/cpufreq/scx/target_loads
}

balance_func() {
        sys_write "80" /sys/devices/system/cpu/cpu0/cpufreq/scx/target_loads
        sys_write "80" /sys/devices/system/cpu/cpu6/cpufreq/scx/target_loads
}



performance_func() {
        sys_write "80" /sys/devices/system/cpu/cpu0/cpufreq/walt/hispeed_load
     	sys_write "80" /sys/devices/system/cpu/cpu6/cpufreq/walt/hispeed_load
     	sys_write "1363200" /sys/devices/system/cpu/cpu0/cpufreq/walt/hispeed_freq
     	sys_write "1689600" /sys/devices/system/cpu/cpu6/cpufreq/walt/hispeed_freq
}

fast_func() {
}
