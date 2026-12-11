#!/usr/bin/env bash
# OTel collector in each cluster: scrapes /actuator/prometheus of every pod, sends to Google Managed Prometheus and,
# when the three grafana-cloud-* secrets have a value in Secret Manager, to Grafana Cloud (OTLP/HTTP + basic auth).
source "$(dirname "$0")/lib.sh"
creds
EP="$(secret grafana-cloud-otlp-endpoint 2>/dev/null || true)"
ID="$(secret grafana-cloud-instance-id 2>/dev/null || true)"
TOKEN="$(secret grafana-cloud-token 2>/dev/null || true)"
EXPORTERS='[googlemanagedprometheus]'
[ -n "$EP" ] && [ -n "$ID" ] && [ -n "$TOKEN" ] && EXPORTERS='[googlemanagedprometheus, otlphttp/grafana]'
for s in "${SITES[@]}"; do
  k "$s" apply -f "$DIR/k8s/00-base.yaml" >/dev/null
  if [ "$EXPORTERS" != '[googlemanagedprometheus]' ]; then
    k "$s" -n wire create secret generic grafana-cloud --from-literal=endpoint="$EP" --from-literal=instance_id="$ID" \
      --from-literal=token="$TOKEN" --dry-run=client -o yaml | k "$s" apply -f - >/dev/null
  fi
  CLUSTER="wire-$s" REGION="$(region_of "$s")" OTEL_EXPORTERS="$EXPORTERS" \
    envsubst '$CLUSTER $REGION $OTEL_EXPORTERS' <"$DIR/k8s/otel.yaml.tmpl" | k "$s" apply -f -
  k "$s" -n wire rollout restart deployment/otel-collector >/dev/null
done
echo "exporters: $EXPORTERS"
