#!/usr/bin/env bash
# Deploys the self-managed MongoDB replica set: 3 members in us-central1, 2 in us-east1.
# Each member is its own single-replica StatefulSet with a fixed internal load-balancer IP (reserved by Terraform) so
# members reach each other across regions. Member names are <member>.wire.internal, resolved with hostAliases:
# loopback inside the member's own pod (a pod cannot reach its own load-balancer VIP), the LB IP everywhere else.
# Idempotent.
source "$(dirname "$0")/lib.sh"
creds
load_member_ips
KEYFILE="$(secret wire-mongo-keyfile)"
ROOT_PW="$(secret wire-mongo-root)"
APP_PW="$(secret wire-mongo-app)"

# Optional one-time reset (MONGO_RESET=true) to recreate never-initiated members with new sizes. Refuses once the
# replica set exists, because the volumes would then hold real data.
if [ "${MONGO_RESET:-false}" = true ]; then
  INIT="$(k central -n wire exec mongo-central-0-0 -c mongo -- mongosh --quiet -u root -p "$ROOT_PW" --authenticationDatabase admin --eval 'try{rs.status().ok}catch(e){0}' 2>/dev/null | tail -1 || true)"
  [ "$INIT" = "1" ] && { echo "refusing to reset: the replica set is initiated and its volumes hold data"; exit 1; }
  for m in "${MEMBERS[@]}"; do
    s="$(member_site "$m")"
    k "$s" -n wire delete statefulset "$m" --ignore-not-found --wait=true
    k "$s" -n wire delete pvc "data-$m-0" --ignore-not-found
  done
fi

for s in "${SITES[@]}"; do
  k "$s" apply -f "$DIR/k8s/00-base.yaml" >/dev/null
  k "$s" -n wire create secret generic mongo-keyfile --from-literal=keyfile="$KEYFILE" --dry-run=client -o yaml | k "$s" apply -f - >/dev/null
  # One-time cleanup of the first layout (one StatefulSet per site). It was never initiated, so it holds no data.
  k "$s" -n wire delete statefulset "mongo-$s" --ignore-not-found --wait=true
  for old in 0 1 2; do k "$s" -n wire delete pvc "data-mongo-$s-$old" --ignore-not-found; done
done

for m in "${MEMBERS[@]}"; do
  s="$(member_site "$m")"
  MEMBER="$m" SITE="$s" HOST_ALIASES="$(host_aliases "$m")" envsubst '$MEMBER $SITE $HOST_ALIASES' <"$DIR/k8s/mongo.yaml.tmpl" | k "$s" apply -f -
  k "$s" apply -f - <<YAML
apiVersion: v1
kind: Service
metadata:
  name: $m
  namespace: wire
  annotations:
    networking.gke.io/load-balancer-type: "Internal"
    networking.gke.io/internal-load-balancer-allow-global-access: "true"
spec:
  type: LoadBalancer
  loadBalancerIP: "${MIP[$m]}"
  selector:
    member: $m
  ports: [{ name: mongo, port: 27017, targetPort: 27017 }]
YAML
done
for m in "${MEMBERS[@]}"; do k "$(member_site "$m")" -n wire rollout status "statefulset/$m" --timeout=900s; done

# Initiate the set once. Central members get priority 2 so the primary stays in us-central1.
# rs.status() needs authentication once the set exists, so check as root (before the first init root does not exist: 0).
STATUS="$(k central -n wire exec mongo-central-0-0 -c mongo -- mongosh --quiet -u root -p "$ROOT_PW" --authenticationDatabase admin --eval 'try{rs.status().ok}catch(e){0}' 2>/dev/null | tail -1 || echo 0)"
if [ "$STATUS" != "1" ]; then
  echo "initiating replica set rs0"
  CFG="{_id:'rs0', members:["
  i=0
  for m in "${MEMBERS[@]}"; do
    pr=1; [ "$(member_site "$m")" = central ] && pr=2
    CFG="$CFG{_id:$i, host:'$(member_host "$m"):27017', priority:$pr},"
    i=$((i + 1))
  done
  CFG="${CFG%,}]}"
  k central -n wire exec mongo-central-0-0 -c mongo -- mongosh --quiet --eval "rs.initiate($CFG)"
  PRIMARY=""
  for _ in $(seq 1 60); do
    for p in 0 1 2; do
      if k central -n wire exec "mongo-central-$p-0" -c mongo -- mongosh --quiet --eval 'db.hello().isWritablePrimary' 2>/dev/null | grep -q true; then PRIMARY="mongo-central-$p-0"; break 2; fi
    done
    sleep 3
  done
  [ -n "$PRIMARY" ] || { echo "no primary elected"; exit 1; }
  echo "primary: $PRIMARY"
  # localhost exception: the first user can be created on the primary without credentials
  k central -n wire exec "$PRIMARY" -c mongo -- mongosh --quiet --eval "
    const a=db.getSiblingDB('admin');
    a.createUser({user:'root',pwd:'$ROOT_PW',roles:['root']});
    a.auth('root','$ROOT_PW');
    a.createUser({user:'wireapp',pwd:'$APP_PW',roles:[
      {role:'readWrite',db:'user-wire-transaction'},{role:'readWrite',db:'wire-verification'},{role:'readWrite',db:'wire-clearance'}]});"
else
  echo "replica set already initiated"
fi
echo "members: $(mongo_hosts)"
