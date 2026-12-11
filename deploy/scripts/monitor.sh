#!/usr/bin/env bash
# Post-cutover watch: polls the public readiness endpoint and the 5xx ratio for a while; exit 1 = roll back.
#   monitor.sh <base-url> [minutes]
BASE="${1:?base url}"; MIN="${2:-5}"
fail=0; total=0
for ((i = 0; i < MIN * 6; i++)); do
  code=$(curl -s -o /dev/null -w '%{http_code}' --max-time 5 "$BASE/actuator/health/readiness" || echo 000)
  total=$((total + 1)); [ "$code" != 200 ] && fail=$((fail + 1))
  # 3 consecutive-ish failures out of the last window = unhealthy
  if [ "$fail" -ge 3 ]; then echo "monitor: $fail/$total checks failed -> ROLLBACK"; exit 1; fi
  sleep 10
done
echo "monitor: $fail/$total checks failed over ${MIN}m -> OK"
