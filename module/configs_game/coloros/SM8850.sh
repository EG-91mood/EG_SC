policy_num=(0 6)
counters=(0 1)
cpu_groups=(background system-background foreground top-app)
cpu_govers=(
    "freq=(hmbird hmbird walt performance)"
    "freq=(hmbird hmbird walt performance)"
)

min_freqs=(
    "freq=(537600 537600 537600 537600)"
    "freq=(768000 768000 768000 768000)"
)

max_freqs=(
    "freq=(2745600 3628800 3628800 3628800)"
    "freq=(2899200 4396800 4396800 4396800)"
)

cpu_sets=(
    "group=('0-2' '0-2' '0-3' '0-3')"
    "group=('0-2' '0-2' '0-3' '0-3')"
    "group=('0-7' '0-7' '0-7' '0-7')"
    "group=('0-7' '0-7' '0-7' '0-7')"
)

gpu_freqs=(
    "freq=(1200 1200 1200 1200)"
)

gpu_pwrlevels=(
    "freq=(6 6 0 0)"
)
gpu_boost=(
    "freq=(1 1 1 1)"
)

cpu_online=(
    "core=6 freq=(1 1 1 1)"
    "core=7 freq=(1 1 1 1)"
)

uclamp_min=(
    "grp=top-app freq=(50 50 10 10)"
    "grp=foreground freq=(50 50 10 10)"
    "grp=dex2oat freq=(50 50 10 10)"
)

powersave_func() {
        sys_write "80" /sys/devices/system/cpu/cpu0/cpufreq/hmbird/target_loads
        sys_write "80" /sys/devices/system/cpu/cpu6/cpufreq/hmbird/target_loads
}

balance_func() {
        sys_write "80" /sys/devices/system/cpu/cpu0/cpufreq/hmbird/target_loads
        sys_write "80" /sys/devices/system/cpu/cpu6/cpufreq/hmbird/target_loads
}



performance_func() {
        sys_write "80" /sys/devices/system/cpu/cpu0/cpufreq/walt/hispeed_load
        sys_write "80" /sys/devices/system/cpu/cpu6/cpufreq/walt/hispeed_load
       sys_write "1440000" /sys/devices/system/cpu/cpu0/cpufreq/walt/hispeed_freq
       sys_write "1632000" /sys/devices/system/cpu/cpu6/cpufreq/walt/hispeed_freq
}

fast_func() {
}
