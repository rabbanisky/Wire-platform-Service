#!/usr/bin/env bash
# Tests backup-up.sh and restore-test.sh with stand-ins for gcloud and kubectl: the rendered manifests are valid YAML,
# carry no password, and the restore test refuses a stale or missing backup.   backup_test.sh
HERE="$(cd "$(dirname "$0")" && pwd)"
STUB="$(mktemp -d)"; trap 'rm -rf "$STUB"' EXIT
cat >"$STUB/gcloud" <<'STUBEOF'
#!/usr/bin/env bash
case "$*" in
  *"buckets describe"*) [ -n "${NO_BUCKET:-}" ] && exit 1; exit 0;;
  *"storage ls"*) [ -n "${LS_OUT:-}" ] && printf '%b\n' "$LS_OUT"; exit 0;;
  *addresses*) echo 10.0.0.9;;
  *secrets*) echo s3cr3t-value;;
esac
STUBEOF
cat >"$STUB/kubectl" <<'STUBEOF'
#!/usr/bin/env bash
args="$*"
if [[ "$args" == *"apply -f -"* ]]; then cat >>"$STUB_DOCS"; echo "---" >>"$STUB_DOCS"; echo "apply" >>"$STUB_LOG"; exit 0; fi
case "$args" in
  *"get pod"*) echo Succeeded;;
  *"logs"*"-c restore"*) echo 'RESULT {"ok":true,"collections":3,"documents":42,"problems":[]}';;
  *"create "*) [[ "$args" == *"--dry-run"* ]] && printf 'kind: ConfigMap\n';;
esac
STUBEOF
printf '#!/usr/bin/env bash\nexit 0\n' >"$STUB/sleep"
chmod +x "$STUB"/*
export STUB_LOG="$STUB/calls.log" STUB_DOCS="$STUB/docs.yaml"
failures=0; PY=python3; "$PY" -c pass 2>/dev/null || PY=python
check() { if eval "$2"; then echo "PASS $1"; else echo "FAIL $1"; failures=$((failures + 1)); fi; }

: >"$STUB_LOG"; : >"$STUB_DOCS"
PATH="$STUB:$PATH" bash "$HERE/backup-up.sh" >"$STUB/out" 2>&1; rc=$?
check "backup install succeeds" '[ $rc = 0 ]'
check "the secret value never appears in an applied manifest" '! grep -q s3cr3t-value "$STUB_DOCS"'
check "default schedule is every six hours" 'grep -q "schedule: \"17 \*/6 \* \* \*\"" "$STUB_DOCS"'
check "uploads to the project bucket" 'grep -q "gs://wireplatformservice-wire-backups/mongo/rs0" "$STUB_DOCS"'
check "reads from a secondary" 'grep -q "readPreference=secondary" "$STUB_DOCS"'
check "rendered CronJob is valid YAML with host aliases in the pod spec" '"$PY" - "$STUB_DOCS" <<PY
import sys, yaml
docs = [d for d in yaml.safe_load_all(open(sys.argv[1])) if d]
cj = [d for d in docs if d.get("kind") == "CronJob"][0]
spec = cj["spec"]["jobTemplate"]["spec"]["template"]["spec"]
assert len(spec["hostAliases"]) == 5, spec["hostAliases"]
assert spec["initContainers"][0]["name"] == "dump" and spec["containers"][0]["name"] == "upload"
PY'
check "restore pod is valid YAML and mounts the scripts" 'BACKUP=mongo/rs0/20260101T000000Z BUCKET=b POD=p ALLOW_EMPTY=false envsubst "\$POD \$BUCKET \$BACKUP \$ALLOW_EMPTY" <"$HERE/../k8s/restore-test.yaml.tmpl" | "$PY" -c "import sys,yaml; d=yaml.safe_load(sys.stdin); assert d[\"spec\"][\"volumes\"][1][\"configMap\"][\"name\"]==\"backup-scripts\""'

NO_BUCKET=1 PATH="$STUB:$PATH" bash "$HERE/backup-up.sh" >"$STUB/out" 2>&1; rc=$?
check "missing bucket: stops with an error" '[ $rc != 0 ]'
BACKUP_SCHEDULE='* * * * *; rm' PATH="$STUB:$PATH" bash "$HERE/backup-up.sh" >"$STUB/out" 2>&1; rc=$?
check "schedule with shell characters is refused" '[ $rc != 0 ]'

PATH="$STUB:$PATH" LS_OUT="" bash "$HERE/restore-test.sh" >"$STUB/out" 2>&1; rc=$?
check "restore test: no backup fails" '[ $rc != 0 ] && grep -q "no complete backup" "$STUB/out"'
PATH="$STUB:$PATH" LS_OUT="gs://wireplatformservice-wire-backups/mongo/rs0/20200101T000000Z/_SUCCESS" bash "$HERE/restore-test.sh" >"$STUB/out" 2>&1; rc=$?
check "restore test: stale backup fails" '[ $rc != 0 ] && grep -q "schedule is not producing" "$STUB/out"'
NOW="$(date -u +%Y%m%dT%H%M%SZ)"
PATH="$STUB:$PATH" LS_OUT="gs://wireplatformservice-wire-backups/mongo/rs0/$NOW/_SUCCESS" bash "$HERE/restore-test.sh" >"$STUB/out" 2>&1; rc=$?
check "restore test: fresh backup passes" '[ $rc = 0 ] && grep -q "^PASS" "$STUB/out"'
PATH="$STUB:$PATH" LS_OUT="gs://wireplatformservice-wire-backups/mongo/rs0/../x/_SUCCESS" bash "$HERE/restore-test.sh" >"$STUB/out" 2>&1; rc=$?
check "restore test: odd backup name is refused" '[ $rc != 0 ]'

[ "$failures" = 0 ] && echo "all passed" || { echo "$failures failed"; exit 1; }
