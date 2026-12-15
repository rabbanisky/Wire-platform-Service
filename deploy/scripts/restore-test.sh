#!/usr/bin/env bash
# Restores the newest complete backup into a throwaway MongoDB in wire-east and checks its document counts against the
# counts taken around the dump. Reports how long the restore took. It never reads from or writes to the real replica set.
#   MAX_AGE_HOURS   fail if the newest backup is older than this (default 13: two schedule slots plus slack)
#   BACKUP          restore this backup instead of the newest, e.g. mongo/rs0/20261215T061700Z
#   ALLOW_EMPTY     true to accept a backup with no documents (only for a brand-new database)
source "$(dirname "$0")/lib.sh"
creds
BUCKET="${BACKUP_BUCKET:-$PROJECT-wire-backups}"
MAX_AGE_HOURS="${MAX_AGE_HOURS:-13}"
SITE=east

BACKUP="${BACKUP:-}"; [ -z "$BACKUP" ] || BACKUP_PINNED=1
if [ -z "$BACKUP" ]; then
  LATEST="$(gcloud storage ls "gs://$BUCKET/mongo/rs0/*/_SUCCESS" --project "$PROJECT" 2>/dev/null | sort | tail -1 || true)"
  [ -n "$LATEST" ] || { echo "FAIL: no complete backup in gs://$BUCKET/mongo/rs0/"; exit 1; }
  BACKUP="${LATEST#gs://$BUCKET/}"; BACKUP="${BACKUP%/_SUCCESS}"
fi
STAMP="${BACKUP##*/}"
[[ "$STAMP" =~ ^[0-9]{8}T[0-9]{6}Z$ ]] || { echo "FAIL: unexpected backup name $BACKUP"; exit 1; }
TAKEN="$(date -u -d "${STAMP:0:4}-${STAMP:4:2}-${STAMP:6:2} ${STAMP:9:2}:${STAMP:11:2}:${STAMP:13:2}" +%s)"
AGE_H=$(( ($(date -u +%s) - TAKEN) / 3600 ))
echo "backup: $BACKUP (taken $STAMP, ${AGE_H}h ago)"
if [ -z "${BACKUP_PINNED:-}" ] && [ "$AGE_H" -gt "$MAX_AGE_HOURS" ]; then
  echo "FAIL: the newest backup is older than ${MAX_AGE_HOURS}h: the schedule is not producing backups"; exit 1
fi

POD="restore-test-$(date -u +%H%M%S)"
trap 'k $SITE -n wire delete pod "$POD" --ignore-not-found --wait=false >/dev/null 2>&1 || true' EXIT
k $SITE apply -f "$DIR/k8s/00-base.yaml" >/dev/null
k $SITE -n wire create configmap backup-scripts --from-file="$DIR/backup" --dry-run=client -o yaml | k $SITE apply -f - >/dev/null
START=$(date +%s)
POD="$POD" BUCKET="$BUCKET" BACKUP="$BACKUP" ALLOW_EMPTY="${ALLOW_EMPTY:-false}" \
  envsubst '$POD $BUCKET $BACKUP $ALLOW_EMPTY' <"$DIR/k8s/restore-test.yaml.tmpl" | k $SITE apply -f -

PHASE=""
for _ in $(seq 1 240); do
  PHASE="$(k $SITE -n wire get pod "$POD" -o jsonpath='{.status.phase}' 2>/dev/null || true)"
  case "$PHASE" in Succeeded|Failed) break;; esac
  sleep 10
done
echo "--- download ---"; k $SITE -n wire logs "$POD" -c download 2>&1 | tail -5 || true
echo "--- restore ---"; LOG="$(k $SITE -n wire logs "$POD" -c restore 2>&1 || true)"; echo "$LOG" | tail -15
ELAPSED=$(( $(date +%s) - START ))
if [ "$PHASE" = Succeeded ] && echo "$LOG" | grep -q '^RESULT {"ok":true'; then
  echo "PASS: restored $BACKUP and the document counts match (${ELAPSED}s including pod start and download)"
else
  echo "FAIL: restore test ended in phase '${PHASE:-unknown}' after ${ELAPSED}s"; exit 1
fi
