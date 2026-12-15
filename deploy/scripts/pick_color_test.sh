#!/usr/bin/env bash
# Tests pick-color.sh with stand-ins for gcloud and kubectl.   pick_color_test.sh
HERE="$(cd "$(dirname "$0")" && pwd)"
STUB="$(mktemp -d)"; trap 'rm -rf "$STUB"' EXIT
printf '#!/usr/bin/env bash\nexit 0\n' >"$STUB/gcloud"
cat >"$STUB/kubectl" <<'STUBEOF'
#!/usr/bin/env bash
case "$*" in
  *"-o name"*) [ -n "${NAME_FAILS:-}" ] && exit 1; [ -n "${NO_ROUTE:-}" ] || echo httproute/user-wire-transaction;;
  *jsonpath*) [ -n "${WEIGHTS_FAIL:-}" ] && exit 1; printf '%s' "${WEIGHTS-}";;
esac
STUBEOF
chmod +x "$STUB"/*

failures=0
run() { # name, expected output ("" = must fail and print no colour), stub settings...
  local name="$1" expected="$2" out rc; shift 2
  out="$(env PATH="$STUB:$PATH" "$@" bash "$HERE/pick-color.sh" 2>"$STUB/err")"; rc=$?
  if { [ -n "$expected" ] && [ $rc = 0 ] && [ "$out" = "$expected" ]; } || { [ -z "$expected" ] && [ $rc != 0 ] && [ -z "$out" ]; }; then
    echo "PASS $name"
  else echo "FAIL $name: exit $rc, output '$out'"; sed 's/^/    /' "$STUB/err"; failures=$((failures + 1)); fi
}
run "blue is live: deploy green"  $'color=green\nactive=blue' WEIGHTS="100 0"
run "green is live: deploy blue"  $'color=blue\nactive=green' WEIGHTS="0 100"
run "no route: first release"     $'color=blue\nactive=none'  NO_ROUTE=1
run "route cannot be read: stop"  "" NAME_FAILS=1
run "weights cannot be read: stop" "" WEIGHTS_FAIL=1
run "empty weights: stop"         "" WEIGHTS=
run "one weight only: stop"       "" WEIGHTS="100"
run "both colours at zero: stop"  "" WEIGHTS="0 0"
run "traffic is split: stop"      "" WEIGHTS="90 10"
exit $((failures > 0))
