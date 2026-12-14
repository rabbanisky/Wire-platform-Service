#!/usr/bin/env bash
# Watches one colour during a release; exit 1 = roll back.
#   monitor.sh <base-url> <minutes> <blue|green>
# 1. Calls the application through the Gateway, pinned to that colour (x-wire-track). Read-only calls that go
#    through App 1, App 2 and MongoDB.
# 2. At the end, reads that colour's 5xx ratio from Managed Prometheus, which covers both clusters and real traffic.
#    No answer counts as unhealthy: a release is not passed blind.
set -euo pipefail
BASE="${1:?base url}"; MIN="${2:?minutes}"; COLOR="${3:?colour}"
PROJECT="${PROJECT:-wireplatformservice}"
MAX_ERROR_RATIO="${MAX_ERROR_RATIO:-0.05}"
PATHS=(/actuator/health/readiness "/api/v1/wires?limit=1" /api/v1/customers)

fail=0; total=0
for ((i = 0; i < MIN * 6; i++)); do
  for path in "${PATHS[@]}"; do
    code=$(curl -s -o /dev/null -w '%{http_code}' --max-time 10 -H "x-wire-track: $COLOR" "$BASE$path" || true)
    total=$((total + 1))
    if [ "$code" != 200 ]; then fail=$((fail + 1)); echo "monitor: $COLOR $path -> ${code:-no answer}"; fi
  done
  if [ "$fail" -ge 3 ]; then echo "monitor: $fail/$total checks failed -> ROLLBACK"; exit 1; fi
  sleep 10
done
echo "monitor: $fail/$total checks failed over ${MIN}m"

SEL="track=\"$COLOR\",uri!~\"/actuator.*\""
QUERY="(sum(rate(http_server_requests_seconds_count{$SEL,status=~\"5..\"}[${MIN}m])) or vector(0)) / sum(rate(http_server_requests_seconds_count{$SEL}[${MIN}m]))"
ANSWER=$(curl -sf --max-time 30 -H "Authorization: Bearer $(gcloud auth print-access-token)" --data-urlencode "query=$QUERY" \
  "https://monitoring.googleapis.com/v1/projects/$PROJECT/location/global/prometheus/api/v1/query" || true)
RATIO=$(printf '%s' "$ANSWER" | sed -n 's/.*"value":\[[^,]*,"\([0-9.eE+-]*\)"\].*/\1/p')
if [ -z "$RATIO" ]; then echo "monitor: no error-ratio data for $COLOR -> ROLLBACK"; exit 1; fi
if awk -v r="$RATIO" -v max="$MAX_ERROR_RATIO" 'BEGIN { exit !(r + 0 > max + 0) }'; then
  echo "monitor: $COLOR 5xx ratio $RATIO is above $MAX_ERROR_RATIO -> ROLLBACK"; exit 1
fi
echo "monitor: $COLOR 5xx ratio $RATIO -> OK"
