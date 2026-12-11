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
MEMBERS=(mongo-central-0 mongo-central-1 mongo-central-2 mongo-east-0 mongo-east-1)
member_site() { case "$1" in mongo-central-*) echo central;; *) echo east;; esac; }
declare -A MIP
load_member_ips() { local m; for m in "${MEMBERS[@]}"; do MIP[$m]="$(mongo_ip "$m" "$(region_of "$(member_site "$m")")")"; done; }
member_host() { echo "$1.wire.internal"; }
# hostAliases block for a pod spec (6-space indent). $1 = member whose own name must resolve to loopback, or empty.
host_aliases() {
  echo "      hostAliases:"
  local m ip
  for m in "${MEMBERS[@]}"; do
    ip="${MIP[$m]}"; [ "$m" = "${1:-}" ] && ip=127.0.0.1
    printf '        - ip: "%s"\n          hostnames: ["%s"]\n' "$ip" "$(member_host "$m")"
  done
}
mongo_ip() { gcloud compute addresses describe "$1" --region "$2" --project "$PROJECT" --format='value(address)'; }
mongo_hosts() { # all five members as host:port,host:port,...
  local out=() m
  for m in "${MEMBERS[@]}"; do out+=("$(member_host "$m"):27017"); done
  (IFS=,; echo "${out[*]}")
}
k() { local site="$1"; shift; kubectl --context "$(ctx_of "$site")" "$@"; }
