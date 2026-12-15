#!/usr/bin/env bash
# Chooses the colour a release deploys to, from the live route. Prints color=... and active=... (active=none: first
# release, which opens traffic without approval). Only a route that is confirmed absent counts as a first release: a
# failed read, unexpected weights or traffic on both colours stop the release instead.
source "$(dirname "$0")/lib.sh"
creds >&2
ROUTE="$(k central -n wire get httproute user-wire-transaction --ignore-not-found -o name)" ||
  { echo "pick-color: cannot read the live route, nothing was deployed" >&2; exit 1; }
if [ -z "$ROUTE" ]; then
  ACTIVE=none; COLOR=blue
else
  W="$(k central -n wire get httproute user-wire-transaction -o jsonpath='{.spec.rules[2].backendRefs[*].weight}')" ||
    { echo "pick-color: cannot read the route weights, nothing was deployed" >&2; exit 1; }
  [[ "$W" =~ ^([0-9]+)\ ([0-9]+)$ ]] || { echo "pick-color: unexpected route weights '$W'" >&2; exit 1; }
  BLUE="${BASH_REMATCH[1]}"; GREEN="${BASH_REMATCH[2]}"
  if [ "$BLUE" -gt 0 ] && [ "$GREEN" -eq 0 ]; then ACTIVE=blue; COLOR=green
  elif [ "$GREEN" -gt 0 ] && [ "$BLUE" -eq 0 ]; then ACTIVE=green; COLOR=blue
  else
    echo "pick-color: no single live colour (blue=$BLUE green=$GREEN): run the Rollback workflow (switch) first" >&2
    exit 1
  fi
fi
printf 'color=%s\nactive=%s\n' "$COLOR" "$ACTIVE"
