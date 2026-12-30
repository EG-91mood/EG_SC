idle_min_freqs=(
    "freq=(384000 384000 537600 537600)"
    "freq=(768000 768000 1017600 1017600)"
)
idle_max_freqs=(
    "freq=(1785600 1785600 1996800 2227200)"
    "freq=(1632000 1497600 1977600 2227200)"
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
    "freq=(342 382 422 461)"
)
