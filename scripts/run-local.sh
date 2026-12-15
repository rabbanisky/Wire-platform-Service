#!/usr/bin/env bash
# Runs the four services locally against a MongoDB replica set (change streams and transactions need one).
#   MONGO_URI      default mongodb://127.0.0.1:27027/?replicaSet=rs0
#   SHARED_SECRET  default local-dev-secret (local only; GCP reads it from Secret Manager)
# Usage: scripts/run-local.sh [start|stop|status]     logs: .local/logs/<service>.log
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
RUN="$ROOT/.local"; mkdir -p "$RUN/logs"
export MONGO_URI="${MONGO_URI:-mongodb://127.0.0.1:27027/?replicaSet=rs0}"
export SHARED_SECRET="${SHARED_SECRET:-local-dev-secret}"
export REGION="${REGION:-local}"

# name|port|extra env
SERVICES=(
  "transaction-clearance|8083|MONGO_DB=wire-clearance"
  "customer-verification|8082|MONGO_DB=wire-verification CLEARANCE_URL=http://localhost:8083"
  "user-wire-transaction|8080|MONGO_DB=user-wire-transaction VERIFICATION_URL=http://localhost:8082 AUTH_ENABLED=false"
  "ledger-analytics-publisher|8084|MONGO_DB=wire-clearance LEDGER_SINK=${LEDGER_SINK:-log}"
)

start() {
  for s in "${SERVICES[@]}"; do
    IFS='|' read -r name port envs <<<"$s"
    jar="$ROOT/services/$name/target/$name-1.0.0-SNAPSHOT-exec.jar"
    [ -f "$jar" ] || { echo "missing $jar - run: mvn -DskipTests package"; exit 1; }
    echo "starting $name on :$port"
    env $envs PORT="$port" nohup java -jar "$jar" >"$RUN/logs/$name.log" 2>&1 &
    echo $! >"$RUN/$name.pid"
    for _ in $(seq 1 60); do
      curl -sf "http://localhost:$port/actuator/health/readiness" >/dev/null 2>&1 && break
      sleep 1
    done
    curl -sf "http://localhost:$port/actuator/health/readiness" >/dev/null || { echo "$name not ready, see $RUN/logs/$name.log"; exit 1; }
  done
  echo "UI: http://localhost:8080   (App 2 UI: http://localhost:8082)"
}

stop() {
  for s in "${SERVICES[@]}"; do
    name="${s%%|*}"; f="$RUN/$name.pid"
    [ -f "$f" ] && { kill "$(cat "$f")" 2>/dev/null || true; rm -f "$f"; echo "stopped $name"; }
  done
}

status() {
  for s in "${SERVICES[@]}"; do
    IFS='|' read -r name port _ <<<"$s"
    printf '%-28s :%s  ' "$name" "$port"; curl -s "http://localhost:$port/actuator/health" | head -c 200; echo
  done
}

case "${1:-start}" in start) start ;; stop) stop ;; status) status ;; *) echo "usage: $0 start|stop|status"; exit 2 ;; esac
