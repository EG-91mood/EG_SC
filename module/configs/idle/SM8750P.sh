idle_min_freqs=(
    "freq=(384000 384000 556800 556800)"
    "freq=(1017600 1017600 1017600 1017600)"
)
idle_max_freqs=(
    "freq=(1785600 1785600 1996800 2227200)"
    "freq=(1958400 1958400 2296800 2438400)"
)
idle_cpu_sets=(
    "group=('0-2' '0-2' '0-2' '0-3')"
    "group=('0-2' '0-2' '0-2' '0-3')"
    "group=('1-5' '0-5' '0-5' '0-5')"
    "group=('1-5' '0-5' '0-5' '0-5')"
)
idle_uclamp_min=(
    "grp=top-app freq=(0 0 0 0)"
    "grp=foreground freq=(0 0 0 0)"
    "grp=dex2oat freq=(0 0 0 0)"
)
idle_gpu_freqs=(
    "freq=(342 389 443 525)"
)
