#!/usr/bin/env bash
# Installs the scheduled MongoDB backup in wire-central: service account, scripts ConfigMap, credentials Secret and the
# CronJob. Idempotent. BACKUP_SCHEDULE (cron, UTC) defaults to every 6 hours, so the data-loss window is up to 6 hours.
# Needs the backup bucket (infra/terraform/backup.tf) and the wirebackup database user (created by mongo-up.sh).
source "$(dirname "$0")/lib.sh"
creds
load_member_ips
BUCKET="${BACKUP_BUCKET:-$PROJECT-wire-backups}"
SCHEDULE="${BACKUP_SCHEDULE:-17 */6 * * *}"
[[ "$SCHEDULE" =~ ^[-0-9*/,\ ]+$ ]] || { echo "BACKUP_SCHEDULE is not a plain cron expression"; exit 1; }
gcloud storage buckets describe "gs://$BUCKET" --project "$PROJECT" >/dev/null || { echo "bucket gs://$BUCKET does not exist: apply Infra first"; exit 1; }

k central apply -f "$DIR/k8s/00-base.yaml" >/dev/null
k central -n wire create configmap backup-scripts --from-file="$DIR/backup" --dry-run=client -o yaml | k central apply -f - >/dev/null
k central -n wire create secret generic mongo-backup-credentials --from-literal=password="$(secret wire-mongo-backup)" --dry-run=client -o yaml | k central apply -f - >/dev/null
SCHEDULE="$SCHEDULE" BUCKET="$BUCKET" MONGO_HOSTS="$(mongo_hosts)" HOST_ALIASES="$(host_aliases "" | sed 's/^/    /')" \
  envsubst '$SCHEDULE $BUCKET $MONGO_HOSTS $HOST_ALIASES' <"$DIR/k8s/mongo-backup.yaml.tmpl" | k central apply -f -
echo "backup schedule '$SCHEDULE' -> gs://$BUCKET/mongo/rs0/"
