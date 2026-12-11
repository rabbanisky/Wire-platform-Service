#!/usr/bin/env bash
# Scales every service of one colour in both clusters (idle colour = 0 to save quota, 1 = running).
#   scale.sh <blue|green> <0|1>
source "$(dirname "$0")/lib.sh"
COLOR="${1:?colour}"; N="${2:?replicas}"
creds
for s in "${SITES[@]}"; do
  for svc in user-wire-transaction customer-verification transaction-clearance ledger-analytics-publisher; do
    k "$s" -n wire scale "deployment/$svc-$COLOR" --replicas="$N" >/dev/null
  done
done
if [ "$N" != 0 ]; then
  for s in "${SITES[@]}"; do
    for svc in user-wire-transaction customer-verification transaction-clearance ledger-analytics-publisher; do
      k "$s" -n wire rollout status "deployment/$svc-$COLOR" --timeout=600s
    done
  done
fi
echo "$COLOR scaled to $N in both clusters"
