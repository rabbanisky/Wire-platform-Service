#!/usr/bin/env bash
# Deploys one colour of the full stack to BOTH clusters without sending it any traffic.
#   deploy.sh <blue|green> <image-tag>
source "$(dirname "$0")/lib.sh"
COLOR="${1:?colour}"; TAG="${2:?image tag}"
creds
load_member_ips
ALIASES="$(host_aliases "")"
URI="mongodb://wireapp:$(secret wire-mongo-app)@$(mongo_hosts)/?replicaSet=rs0&authSource=admin"
SHARED="$(secret wire-shared-secret)"
OTEL_IN='        - podSelector: { matchLabels: { app: otel-collector } }'

render() { # svc port sa replicas max extra_env ingress_from
  SVC="$1" PORT="$2" SA="$3" REPLICAS="$4" MAX_REPLICAS="$5" EXTRA_ENV="$6" INGRESS_FROM="$7" HOST_ALIASES="$ALIASES" \
  COLOR="$COLOR" REGISTRY="$REGISTRY" TAG="$TAG" REGION="$REGION" PROJECT="$PROJECT" \
    envsubst '$SVC $PORT $SA $REPLICAS $MAX_REPLICAS $EXTRA_ENV $INGRESS_FROM $HOST_ALIASES $COLOR $REGISTRY $TAG $REGION $PROJECT' <"$DIR/k8s/service.yaml.tmpl"
}
env_line() { printf '            - { name: %s, value: "%s" }\n' "$1" "$2"; }

# Google sign-in on the public API (App 1). Turned on by AUTH_GOOGLE_CLIENT_ID; without it the API stays open, as before.
# AUTH_USERS / AUTH_ANALYSTS / AUTH_ADMINS are comma-separated email addresses. The deployer service account is added as an
# analyst: the release smoke test replays wires that were sent before sign-in existed, and only analysts can open those.
AUTH_ENV="$(env_line AUTH_ENABLED false)"
if [ -n "${AUTH_GOOGLE_CLIENT_ID:-}" ]; then
  ANALYSTS="${AUTH_ANALYSTS:-}${DEPLOYER_SA:+,$DEPLOYER_SA}"
  for v in "$AUTH_GOOGLE_CLIENT_ID" "${AUTH_USERS:-}" "$ANALYSTS" "${AUTH_ADMINS:-}"; do
    [[ "$v" =~ ^[A-Za-z0-9@._+,-]*$ ]] || { echo "::error::an AUTH_* value has a character that is not allowed"; exit 1; }
  done
  AUTH_ENV="$(env_line AUTH_ENABLED true; env_line AUTH_GOOGLE_CLIENT_ID "$AUTH_GOOGLE_CLIENT_ID"; env_line AUTH_USERS "${AUTH_USERS:-}"
              env_line AUTH_ANALYSTS "$ANALYSTS"; env_line AUTH_ADMINS "${AUTH_ADMINS:-}")"
else
  echo "::warning::AUTH_GOOGLE_CLIENT_ID is not set: the public API is deployed WITHOUT sign-in"
fi

for s in "${SITES[@]}"; do
  REGION="$(region_of "$s")"
  k "$s" apply -f "$DIR/k8s/00-base.yaml" >/dev/null
  k "$s" -n wire create secret generic wire-secrets --from-literal=SHARED_SECRET="$SHARED" --from-literal=MONGO_URI="$URI" \
    --dry-run=client -o yaml | k "$s" apply -f - >/dev/null

  GFE='        - ipBlock: { cidr: 130.211.0.0/22 }
        - ipBlock: { cidr: 35.191.0.0/16 }'
  {
    render user-wire-transaction 8080 wire-app 1 1 \
      "$(env_line MONGO_DB user-wire-transaction; env_line VERIFICATION_URL "http://customer-verification-$COLOR:8082"; echo "$AUTH_ENV")" \
      "$GFE
$OTEL_IN"
    echo '---'
    render customer-verification 8082 wire-app 1 1 \
      "$(env_line MONGO_DB wire-verification; env_line CLEARANCE_URL "http://transaction-clearance-$COLOR:8083")" \
      "        - podSelector: { matchLabels: { app: user-wire-transaction, track: $COLOR } }
$OTEL_IN"
    echo '---'
    render transaction-clearance 8083 wire-app 1 1 \
      "$(env_line MONGO_DB wire-clearance)" \
      "        - podSelector: { matchLabels: { app: customer-verification, track: $COLOR } }
$OTEL_IN"
    echo '---'
    render ledger-analytics-publisher 8084 ledger-analytics-publisher 1 1 \
      "$(env_line MONGO_DB wire-clearance; env_line LEDGER_SINK pubsub; env_line GCP_PROJECT_ID "$PROJECT"; env_line PUBSUB_TOPIC wire-ledger-events)" \
      "$OTEL_IN"
    echo '---'
    COLOR="$COLOR" envsubst '$COLOR' <"$DIR/k8s/export.yaml.tmpl"
  } | k "$s" apply -f -
done
for s in "${SITES[@]}"; do
  for svc in user-wire-transaction customer-verification transaction-clearance ledger-analytics-publisher; do
    k "$s" -n wire rollout status "deployment/$svc-$COLOR" --timeout=600s
  done
done
echo "colour $COLOR @ $TAG is up in both clusters (no traffic yet)"
