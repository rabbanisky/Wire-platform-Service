#!/usr/bin/env bash
# Watches one colour during a release; exit 1 = roll back.
#   monitor.sh <base-url> <minutes> <blue|green>
# With WIRE_ID_TOKEN set (a Google ID token for the deployer), every call carries it: the public API needs sign-in.
# 1. Calls the application through the Gateway, pinned to that colour (x-wire-track): reads every 10 s, and once a
#    minute a new $1 wire (id SMOKE-...) that must come back SETTLED. Reads alone cannot show that a wire still
#    goes through verification, clearance and the ledger.
# 2. At the end, reads from Managed Prometheus, which covers both clusters and real traffic: that colour's 5xx ratio,
#    the public API's p90 latency and the number of FAILED wires. No answer counts as unhealthy: a release is not
#    passed blind.
set -euo pipefail
BASE="${1:?base url}"; MIN="${2:?minutes}"; COLOR="${3:?colour}"
PROJECT="${PROJECT:-wireplatformservice}"
MAX_ERROR_RATIO="${MAX_ERROR_RATIO:-0.05}"
MAX_P90_SECONDS="${MAX_P90_SECONDS:-1}"
PATHS=(/actuator/health/readiness "/api/v1/wires?limit=1" /api/v1/customers)
AUTH=(); [ -z "${WIRE_ID_TOKEN:-}" ] || AUTH=(-H "Authorization: Bearer $WIRE_ID_TOKEN")

# submit: send a new wire; anything but SETTLED in the answer means this colour cannot complete a wire
submit() {
  local id answer
  id="SMOKE-$(date -u +%Y%m%d%H%M%S)-$RANDOM$RANDOM"
  answer=$(curl -s --max-time 30 ${AUTH[@]+"${AUTH[@]}"} -H "x-wire-track: $COLOR" -H 'Content-Type: application/json' \
    -d "{\"transaction_id\":\"$id\",\"customer_id\":\"C1001\",\"trans_amount\":1,\"currency\":\"CAD\",\"location\":{\"city\":\"Calgary\",\"country\":\"CA\"},\"timestamp\":\"$(date -u -d yesterday +%Y-%m-%d)T12:00:00-07:00\"}" \
    "$BASE/api/v1/wires" || true)
  if [[ "$answer" != *'"status":"SETTLED"'* ]]; then echo "monitor: $COLOR new wire $id was not settled -> ROLLBACK"; exit 1; fi
  echo "monitor: $COLOR new wire $id settled"
}

fail=0; total=0
for ((i = 0; i < MIN * 6; i++)); do
  if ((i % 6 == 0)); then submit; fi
  for path in "${PATHS[@]}"; do
    code=$(curl -s -o /dev/null -w '%{http_code}' --max-time 10 ${AUTH[@]+"${AUTH[@]}"} -H "x-wire-track: $COLOR" "$BASE$path" || true)
    total=$((total + 1))
    if [ "$code" != 200 ]; then fail=$((fail + 1)); echo "monitor: $COLOR $path -> ${code:-no answer}"; fi
  done
  if [ "$fail" -ge 3 ]; then echo "monitor: $fail/$total checks failed -> ROLLBACK"; exit 1; fi
  sleep 10
done
echo "monitor: $fail/$total checks failed over ${MIN}m"

SEL="track=\"$COLOR\",uri!~\"/actuator.*\""
TOKEN=$(gcloud auth print-access-token)

# gate <name> <query> <limit>: roll back if the value is missing or above the limit
gate() {
  local answer value
  answer=$(curl -sf --max-time 30 -H "Authorization: Bearer $TOKEN" --data-urlencode "query=$2" \
    "https://monitoring.googleapis.com/v1/projects/$PROJECT/location/global/prometheus/api/v1/query" || true)
  value=$(printf '%s' "$answer" | sed -n 's/.*"value":\[[^,]*,"\([0-9.eE+-]*\)"\].*/\1/p')
  if [ -z "$value" ]; then echo "monitor: no $1 data for $COLOR -> ROLLBACK"; exit 1; fi
  if awk -v r="$value" -v max="$3" 'BEGIN { exit !(r + 0 > max + 0) }'; then
    echo "monitor: $COLOR $1 $value is above $3 -> ROLLBACK"; exit 1
  fi
  echo "monitor: $COLOR $1 $value -> OK"
}

gate "5xx ratio" "(sum(rate(http_server_requests_seconds_count{$SEL,status=~\"5..\"}[${MIN}m])) or vector(0)) / sum(rate(http_server_requests_seconds_count{$SEL}[${MIN}m]))" "$MAX_ERROR_RATIO"
gate "public p90 latency" "histogram_quantile(0.9, sum by (le) (rate(http_server_requests_seconds_bucket{service=\"user-wire-transaction\",$SEL}[${MIN}m])))" "$MAX_P90_SECONDS"
gate "failed wires" "sum(increase(wire_user_submissions_total{track=\"$COLOR\",outcome=\"FAILED\"}[${MIN}m])) or vector(0)" 0
