#!/usr/bin/env bash
# Shared helpers. Needs: gcloud, kubectl, envsubst. Env: PROJECT (default wireplatformservice)
set -euo pipefail
PROJECT="${PROJECT:-wireplatformservice}"
REGISTRY="${REGISTRY:-us-docker.pkg.dev/$PROJECT/wire}"
DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SITES=(central east)
region_of() { [ "$1" = central ] && echo us-central1 || echo us-east1; }
ctx_of()    { echo "gke_${PROJECT}_$(region_of "$1")_wire-$1"; }

creds() { # kubeconfig for both clusters. The control planes have no public IP: use the IAM-gated DNS endpoint.
  for s in "${SITES[@]}"; do
    gcloud container clusters get-credentials "wire-$s" --region "$(region_of "$s")" --project "$PROJECT" --dns-endpoint >/dev/null
  done
}
secret() { gcloud secrets versions access latest --secret="$1" --project "$PROJECT"; }
mongo_ip() { gcloud compute addresses describe "$1" --region "$2" --project "$PROJECT" --format='value(address)'; }
mongo_hosts() { # all five members as ip:port,ip:port,...
  local out=()
  for i in 0 1 2; do out+=("$(mongo_ip "mongo-central-$i" us-central1):27017"); done
  for i in 0 1;   do out+=("$(mongo_ip "mongo-east-$i" us-east1):27017"); done
  (IFS=,; echo "${out[*]}")
}
k() { local site="$1"; shift; kubectl --context "$(ctx_of "$site")" "$@"; }
