#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Unrooted Termux thermal, battery, and RAM duty-cycle logger for POCO X6 Pro (MT6897)
# Usage: ./scripts/bench-thermals.sh <label> [duration_sec=600] [interval_sec=15]
set -euo pipefail

LABEL="${1:-run}"
DURATION="${2:-600}"
INTERVAL="${3:-15}"
OUT_DIR="$HOME/ios-mc/.cache/bench"
mkdir -p "$OUT_DIR"
CSV="$OUT_DIR/bench-${LABEL}-$(date -u +%Y%m%dT%H%M%SZ).csv"

read_zone() {
  local name="$1"
  for z in /sys/class/thermal/thermal_zone*; do
    if [ -r "$z/type" ] && [ "$(cat "$z/type" 2>/dev/null)" = "$name" ]; then
      cat "$z/temp" 2>/dev/null || echo -1
      return
    fi
  done
  echo -1
}

echo "elapsed_s,bms_c,soc_top_c,cpu_big_c,mem_avail_mb,swap_used_mb" | tee "$CSV"
START="$(date +%s)"
while true; do
  NOW="$(date +%s)"
  ELAPSED=$((NOW - START))
  BMS="$(awk -v t="$(read_zone bms)" 'BEGIN{printf "%.1f", t/1000.0}')"
  SOC="$(awk -v t="$(read_zone soc-top1)" 'BEGIN{printf "%.1f", t/1000.0}')"
  BIG="$(awk -v t="$(read_zone cpu-big-core7-1)" 'BEGIN{printf "%.1f", t/1000.0}')"
  MEM_AVAIL="$(awk '/^MemAvailable:/{printf "%d", $2/1024}' /proc/meminfo)"
  SWAP_USED="$(awk '/^SwapTotal:/{t=$2} /^SwapFree:/{f=$2} END{printf "%d", (t-f)/1024}' /proc/meminfo)"
  printf '%d,%s,%s,%s,%s,%s\n' "$ELAPSED" "$BMS" "$SOC" "$BIG" "$MEM_AVAIL" "$SWAP_USED" | tee -a "$CSV"
  [ "$ELAPSED" -ge "$DURATION" ] && break
  sleep "$INTERVAL"
done

echo "=== SUMMARY ($LABEL) ==="
awk -F, 'NR==2{sb=$2;pb=$2;ss=$3;ps=$3;sc=$4;pc=$4;minm=$5}
NR>1{
  if($2>pb)pb=$2; eb=$2;
  if($3>ps)ps=$3; es=$3;
  if($4>pc)pc=$4; ec=$4;
  if($5<minm)minm=$5;
}
END{
  printf "Battery(bms): start=%.1fC peak=%.1fC end=%.1fC\n", sb, pb, eb;
  printf "SoC(top1):    start=%.1fC peak=%.1fC end=%.1fC\n", ss, ps, es;
  printf "CPU(big7):    start=%.1fC peak=%.1fC end=%.1fC\n", sc, pc, ec;
  printf "Min MemAvail: %d MB\n", minm;
}' "$CSV"
echo "Saved: $CSV"
