#!/usr/bin/env bash
# Measures the installed bench app on a phone over adb. It only does dry runs: nothing is ever sent.
# Usage: bench/run.sh <label> [dry runs, default 3]     Results are appended to bench/results.csv
set -euo pipefail
pkg=com.fen.loid.bench; label=${1:?label, for example maui or native}; runs=${2:-3}
out="$(dirname "$0")/results.csv"
sh() { adb shell "$@" </dev/null | tr -d '\r'; }
median() { sort -n | awk '{a[NR]=$1} END {print a[int((NR+1)/2)]}'; }
save() { echo "$label,$1,$2" | tee -a "$out"; }
sh pm path $pkg >/dev/null || { echo "$pkg is not installed"; exit 1; }
sh pm grant $pkg android.permission.POST_NOTIFICATIONS 2>/dev/null || true   # its popup would cover the app
activity=$(sh cmd package resolve-activity --brief $pkg | tail -1)
# CPU ticks used so far by the app process
ticks() { local p; p=$(sh pidof $pkg | cut -d' ' -f1); [ -n "$p" ] || { echo "$pkg is not running" >&2; return 1; }; sh cat "/proc/$p/stat" | sed 's/.*) //' | awk '{print $12+$13}'; }
pss() { sh dumpsys meminfo "$1" | awk '/TOTAL PSS:/{print $3; exit} /^ *TOTAL /{print $2; exit}'; }

save apk_bytes "$(sh stat -c %s "$(sh pm path $pkg | head -1 | cut -d: -f2)")"
for _ in $(seq 10); do sh am force-stop $pkg; sleep 1; sh am start -W -n "$activity" | awk -F': ' '/TotalTime/{print $2}'; done | median | { read -r v; save cold_start_ms "$v"; }

sleep 8; a=$(ticks); sleep 30; b=$(ticks)
save idle_dashboard_cpu_ms_per_min $(((b - a) * 10 * 2))
save dashboard_pss_kb "$(pss $pkg)"

for i in $(seq "$runs"); do
  sh am force-stop $pkg; adb logcat -c; sleep 2
  sh am start-foreground-service -n $pkg/com.fen.loid.Services.StreakService >/dev/null 2>&1 || true
  sh am start-foreground-service -n $pkg/com.fen.loid.StreakService >/dev/null 2>&1 || true
  peak=0; line=
  for _ in $(seq 720); do
    sleep 5
    now=$(pss $pkg); page=$(sh ps -A -o PID,NAME | awk '/webview.*sandboxed|sandboxed_process/{print $1}' | while read -r p; do pss "$p"; done | sort -n | tail -1)
    total=$((${now:-0} + ${page:-0})); [ $total -gt $peak ] && peak=$total
    line=$(adb logcat -d -s FeenerBench:I | grep -m1 'impl=' || true); [ -n "$line" ] && break
  done
  [ -n "$line" ] || { echo "run $i did not finish within an hour"; continue; }
  for k in ms rx tx ok total; do save "run${i}_$k" "$(sed -E "s/.* $k=([0-9-]+).*/\1/" <<<"$line")"; done
  save "run${i}_peak_pss_kb" $peak
done
