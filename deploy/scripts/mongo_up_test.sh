#!/usr/bin/env bash
# Tests mongo-up.sh with stand-ins for gcloud, kubectl and sleep: members restart one at a time.   mongo_up_test.sh
HERE="$(cd "$(dirname "$0")" && pwd)"
STUB="$(mktemp -d)"; trap 'rm -rf "$STUB"' EXIT
cat >"$STUB/gcloud" <<'STUBEOF'
#!/usr/bin/env bash
case "$*" in *addresses*) echo 10.0.0.9;; *secrets*) echo secret;; esac
STUBEOF
cat >"$STUB/kubectl" <<'STUBEOF'
#!/usr/bin/env bash
args="$*"
if [[ "$args" == *"apply -f -"* ]]; then
  doc="$(cat)"; printf '%s\n' "$doc" >>"$STUB_DOCS"
  name="$(printf '%s\n' "$doc" | sed -n 's/^metadata: { name: \(mongo-[a-z]*-[0-9]\), namespace.*/\1/p' | head -1)"
  [[ "$doc" == *"kind: StatefulSet"* ]] && echo "apply $name" >>"$STUB_LOG"
  exit 0
fi
case "$args" in
  *"rollout status statefulset/"*) m="${args#*statefulset/}"; echo "rollout ${m%% *}" >>"$STUB_LOG";;
  *setName*) echo rs0;;
  *members.every*) m="${args#*exec }"; echo "health ${m%%-0 -c*}" >>"$STUB_LOG"; echo "${HEALTHY:-true}";;
  *rs.status*) echo 1;;
esac
STUBEOF
printf '#!/usr/bin/env bash\nexit 0\n' >"$STUB/sleep"
chmod +x "$STUB"/*
export STUB_LOG="$STUB/calls.log" STUB_DOCS="$STUB/docs.yaml"

failures=0
check() { if eval "$2"; then echo "PASS $1"; else echo "FAIL $1"; failures=$((failures + 1)); fi; }

: >"$STUB_LOG"; : >"$STUB_DOCS"
PATH="$STUB:$PATH" HEALTHY=true bash "$HERE/mongo-up.sh" >"$STUB/out" 2>&1; rc=$?
check "healthy set: succeeds" '[ $rc = 0 ]'
# every apply is followed by its own rollout and health check before the next member is touched
order="$(grep -E '^(apply|rollout|health) ' "$STUB_LOG" | awk '$1=="apply"{a=1} a' | tr '\n' ';')"
expected=""
for m in mongo-east-1 mongo-east-0 mongo-central-2 mongo-central-1 mongo-central-0; do expected+="apply $m;rollout $m;health $m;"; done
check "one member at a time, central-0 last" '[ "$order" = "$expected" ]'
check "disruption budget is created" 'grep -q "kind: PodDisruptionBudget" "$STUB_DOCS"'
check "members are spread across nodes" 'grep -q "topologyKey: kubernetes.io/hostname" "$STUB_DOCS"'

: >"$STUB_LOG"
PATH="$STUB:$PATH" HEALTHY=false bash "$HERE/mongo-up.sh" >"$STUB/out" 2>&1; rc=$?
check "unhealthy set: stops with an error" '[ $rc != 0 ]'
check "unhealthy set: no member is changed" '! grep -q "^apply " "$STUB_LOG"'
exit $((failures > 0))
