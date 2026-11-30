#!/bin/bash
#
# Licensed to the vecbricks contributors under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License. You may obtain a copy of the
# License at http://www.apache.org/licenses/LICENSE-2.0. Software distributed under the License
# is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either
# express or implied. See the License for the specific language governing permissions and
# limitations under the License.
#
# Collects data/frame-position-*.txt: frame-position.c's sweeps and counters, on one core of one
# type (CPU $1, default 0), twice each. Run it on an idle machine; it records the load before and
# after. The counters need perf and a kernel.perf_event_paranoid of 1 or less.
set -eu
cpu=${1:-0}
here=$(cd "$(dirname "$0")" && pwd)
out=$here/data
mkdir -p "$out"
tmp=$(mktemp -d)
gcc -O2 -mavx2 -DMODE=1 -DOFF=8 -o "$tmp/off8" "$here/frame-position.c"
gcc -O2 -mavx2 -DMODE=1 -DOFF=0 -o "$tmp/off0" "$here/frame-position.c"
sha=$(sha256sum "$here/frame-position.c" | cut -d' ' -f1)
flags=$(grep -m1 '^flags' /proc/cpuinfo | tr ' ' '\n' | grep -E '^(avx2|avx512f|avx512dq|fma)$' | sort | tr '\n' ' ')
header() {
  echo "# $1"
  echo "# Laptop data of the post's author, from one core, to show the effect without a JVM: a diagnostic, not a"
  echo "# headline, and no figure here is a performance claim about vfdlibm."
  echo "# frame-position.c sha256 $sha"
  echo "# built with: gcc -O2 -mavx2 -DMODE=1 -DOFF=<the offset named below> frame-position.c; cpu flags of interest: ${flags}"
  echo "# collected by collect.sh on $(date -u +%F' '%H:%MZ), pinned to cpu $cpu"
  echo "# machine: $(grep -m1 'model name' /proc/cpuinfo | cut -d: -f2- | sed 's/^ //'), microcode $(grep -m1 microcode /proc/cpuinfo | cut -d: -f2- | sed 's/^ //')"
  echo "# kernel: $(uname -r), governor $(cat /sys/devices/system/cpu/cpu$cpu/cpufreq/scaling_governor 2>/dev/null || echo unknown), $(gcc --version | head -1)"
  echo "# load average at the start: $(cut -d' ' -f1-3 /proc/loadavg)"
}
# The stack base is randomized, so a launch has the array at 0 or 16 modulo 32. The figures need 16
# (with 0 the 16-aligned variant's slots sit on 32-byte boundaries and never cross a page, which is
# true and is the point, but a different sweep): a launch is repeated until the program reports 16.
for off in 0 8; do
  for launch in 1 2; do
    f=$out/frame-position-sweep-off$off-launch$launch.txt
    ok=0
    for try in 1 2 3 4 5 6 7 8 9 10; do
      if taskset -c "$cpu" "$tmp/off$off" > "$tmp/sweep.out" 2>/dev/null \
          && grep -q '^# array address modulo 32 in this launch: 16$' "$tmp/sweep.out"; then ok=1; break; fi
    done
    if [ "$ok" != 1 ]; then echo "collect.sh: no run of the sweep (taskset -c $cpu) had the array at 16 modulo 32 in 10 tries, or it failed" >&2; exit 1; fi
    { header "frame-position.c, slots at array offset $off, launch $launch of 2 (launch tries: $try)"
      cat "$tmp/sweep.out"
      echo "# load average at the end: $(cut -d' ' -f1-3 /proc/loadavg)"; } > "$f"
  done
done
f=$out/frame-position-counters.txt
{ header "frame-position.c --want, slots at array offset 8: the array at a page offset of 0xf10 (3856, where it straddles a page) and 0x510 (1296, where it does not), two launches each"
  for launch in 1 2; do
    for band in "3856 3870" "1200 1300"; do
      set -- $band
      echo "## launch $launch, array at page offset in [$1, $2]"
      ok=0
      for try in 1 2 3 4 5 6; do
        # the position is found inside the process, and ASLR can leave none in the band: retry
        if perf stat -x, -o "$tmp/perf.out" -e cycles,ls_misal_loads.ma4k,ls_misal_loads.ma64,ls_bad_status2.stli_other,ls_stlf \
            taskset -c "$cpu" "$tmp/off8" --want "$1" "$2" --iters 100 --reps 30000 > "$tmp/run.out" 2>/dev/null; then ok=1; break; fi
      done
      if [ "$ok" != 1 ]; then
        echo "collect.sh: perf stat failed 6 times for the band [$1, $2] (is kernel.perf_event_paranoid at 1 or less?)" >&2
        rm -f "$f"
        exit 1
      fi
      cat "$tmp/run.out"
      awk -F, 'NF>3 {printf "%-30s %s\n", $3, $1}' "$tmp/perf.out"
    done
  done
  echo "# load average at the end: $(cut -d' ' -f1-3 /proc/loadavg)"; } > "$f"
rm -rf "$tmp"
