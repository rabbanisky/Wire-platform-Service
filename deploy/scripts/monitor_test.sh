#!/usr/bin/env bash
# Tests monitor.sh with stand-ins for curl, gcloud and sleep.   monitor_test.sh
HERE="$(cd "$(dirname "$0")" && pwd)"
STUB="$(mktemp -d)"; trap 'rm -rf "$STUB"' EXIT
cat >"$STUB/curl" <<'STUBEOF'
#!/usr/bin/env bash
args="$*"
if [[ "$args" == *api/v1/query* ]]; then
  # one stand-in value per query: the 5xx ratio (RATIO), latency (P90) and failed wires (FAILED)
  case "$args" in
    *histogram_quantile*) RATIO="${P90-0.1}" ;;
    *wire_user_submissions_total*) RATIO="${FAILED-0}" ;;
  esac
  if [ -z "${RATIO:-}" ]; then echo '{"status":"success","data":{"resultType":"vector","result":[]}}'
  else echo "{\"status\":\"success\",\"data\":{\"resultType\":\"vector\",\"result\":[{\"metric\":{},\"value\":[1,\"$RATIO\"]}]}}"; fi
  exit 0
fi
echo "$args" >>"$STUB_LOG"
# a submitted wire answers with WIRE as its status
if [[ "$args" == *'Content-Type: application/json'* ]]; then echo "{\"status\":\"${WIRE-SETTLED}\"}"; exit 0; fi
if [ -n "${BROKEN_PATH:-}" ] && [[ "$args" == *"$BROKEN_PATH"* ]]; then printf 500; else printf 200; fi
STUBEOF
printf '#!/usr/bin/env bash\necho token\n' >"$STUB/gcloud"
printf '#!/usr/bin/env bash\nexit 0\n' >"$STUB/sleep"
chmod +x "$STUB"/*
export STUB_LOG="$STUB/calls.log"

failures=0
run() { # name expected-exit ratio broken-path
  : >"$STUB_LOG"
  PATH="$STUB:$PATH" RATIO="$3" BROKEN_PATH="$4" bash "$HERE/monitor.sh" https://app.example 1 green >"$STUB/out" 2>&1
  local rc=$?
  if [ "$rc" = "$2" ]; then echo "PASS $1"; else echo "FAIL $1: exit $rc, expected $2"; sed 's/^/    /' "$STUB/out"; failures=$((failures + 1)); fi
}
run "healthy colour passes" 0 0 ""
run "5xx ratio above 5% rolls back" 1 0.2 ""
run "no error metrics rolls back" 1 "" ""
run "unusable ratio rolls back" 1 NaN ""
run "failing application call rolls back" 1 0 /api/v1/customers
run "healthy again" 0 0.01 ""
P90=2.5 run "slow public API rolls back" 1 0 ""
P90="" run "no latency data rolls back" 1 0 ""
FAILED=1 run "a failed wire rolls back" 1 0 ""
FAILED="" run "no failed-wire data rolls back" 1 0 ""
WIRE=PENDING_RETRY run "a new wire left pending rolls back" 1 0 ""
WIRE="" run "no answer to a new wire rolls back" 1 0 ""
run "healthy colour submits a new wire" 0 0 ""
if grep -q '"transaction_id":"SMOKE-' "$STUB_LOG"; then echo "PASS a wire with a new SMOKE- id was submitted"; else echo "FAIL no new wire was submitted"; failures=$((failures + 1)); fi
# the token goes on every call to the application when it is set, and nowhere when it is not
: >"$STUB_LOG"; PATH="$STUB:$PATH" WIRE_ID_TOKEN=tok-123 RATIO=0 bash "$HERE/monitor.sh" https://app.example 1 green >"$STUB/out" 2>&1
if [ "$(grep -c 'Authorization: Bearer tok-123' "$STUB_LOG")" = "$(wc -l <"$STUB_LOG")" ] && [ -s "$STUB_LOG" ] && ! grep -q 'tok-123' "$STUB/out"; then
  echo "PASS the sign-in token is sent on every call and never printed"; else echo "FAIL sign-in token handling"; failures=$((failures + 1)); fi
: >"$STUB_LOG"; PATH="$STUB:$PATH" RATIO=0 bash "$HERE/monitor.sh" https://app.example 1 green >"$STUB/out" 2>&1
if grep -q 'Authorization' "$STUB_LOG"; then echo "FAIL a header was sent without a token"; failures=$((failures + 1)); else echo "PASS no header without a token"; fi
if grep -qv 'x-wire-track: green' "$STUB_LOG"; then echo "FAIL probes are not all pinned to the new colour"; failures=$((failures + 1)); else echo "PASS probes are pinned to the new colour"; fi
exit $((failures > 0))
