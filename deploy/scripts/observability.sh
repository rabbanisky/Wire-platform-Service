#!/usr/bin/env bash
# OTel collector in each cluster: scrapes /actuator/prometheus of every pod, sends to Google Managed Prometheus and,
# when the three grafana-cloud-* secrets have a value in Secret Manager, to Grafana Cloud (OTLP/HTTP + basic auth).
# With those secrets, also installs Grafana's Kubernetes monitoring in each cluster (needs helm): cluster metrics and
# the wire namespace's container logs.
source "$(dirname "$0")/lib.sh"
creds
EP="$(secret grafana-cloud-otlp-endpoint 2>/dev/null || true)"
ID="$(secret grafana-cloud-instance-id 2>/dev/null || true)"
TOKEN="$(secret grafana-cloud-token 2>/dev/null || true)"
EXPORTERS='[googlemanagedprometheus]'
GRAFANA=false
if [ -n "$EP" ] && [ -n "$ID" ] && [ -n "$TOKEN" ]; then EXPORTERS='[googlemanagedprometheus, otlphttp/grafana]'; GRAFANA=true; fi
render_otel() { # keep or drop the #GRAFANA: lines
  if [ "$GRAFANA" = true ]; then sed 's/^#GRAFANA://' "$DIR/k8s/otel.yaml.tmpl"; else grep -v '^#GRAFANA:' "$DIR/k8s/otel.yaml.tmpl"; fi
}
for s in "${SITES[@]}"; do
  k "$s" apply -f "$DIR/k8s/00-base.yaml" >/dev/null
  if [ "$GRAFANA" = true ]; then
    k "$s" -n wire create secret generic grafana-cloud --from-literal=endpoint="$EP" --from-literal=instance_id="$ID" \
      --from-literal=token="$TOKEN" --dry-run=client -o yaml | k "$s" apply -f - >/dev/null
  fi
  export CLUSTER="wire-$s" REGION="$(region_of "$s")" OTEL_EXPORTERS="$EXPORTERS"   # must reach envsubst, not just render_otel
  render_otel | envsubst '$CLUSTER $REGION $OTEL_EXPORTERS' | k "$s" apply -f -
  k "$s" -n wire rollout restart deployment/otel-collector >/dev/null
done
echo "exporters: $EXPORTERS"

if [ "$GRAFANA" = true ]; then
  for s in "${SITES[@]}"; do
    k "$s" create namespace monitoring --dry-run=client -o yaml | k "$s" apply -f - >/dev/null
    k "$s" -n monitoring create secret generic grafana-cloud-k8s --from-literal=username="$ID" --from-literal=password="$TOKEN" \
      --dry-run=client -o yaml | k "$s" apply -f - >/dev/null
    helm upgrade --install grafana-k8s-monitoring k8s-monitoring --repo https://grafana.github.io/helm-charts --version 4.6.3 \
      --kube-context "$(ctx_of "$s")" --namespace monitoring -f "$DIR/k8s/grafana-k8s-monitoring.values.yaml" \
      --set cluster.name="wire-$s" --set-string destinations.grafana-cloud-otlp.url="$EP" --wait --timeout 10m
    echo "kubernetes monitoring: wire-$s"
  done
fi
