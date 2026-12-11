#!/usr/bin/env bash
# Deploys the self-managed MongoDB replica set: 3 members in us-central1, 2 in us-east1, one internal LB per member
# with a fixed IP (reserved by Terraform) so members reach each other across regions. Idempotent.
source "$(dirname "$0")/lib.sh"
creds
KEYFILE="$(secret wire-mongo-keyfile)"
ROOT_PW="$(secret wire-mongo-root)"
APP_PW="$(secret wire-mongo-app)"
declare -A MEMBERS=([central]=3 [east]=2)

for s in "${SITES[@]}"; do
  k "$s" apply -f "$DIR/k8s/00-base.yaml" >/dev/null
  k "$s" -n wire create secret generic mongo-keyfile --from-literal=keyfile="$KEYFILE" --dry-run=client -o yaml | k "$s" apply -f - >/dev/null
  SITE="$s" MEMBERS="${MEMBERS[$s]}" envsubst '$SITE $MEMBERS' <"$DIR/k8s/mongo.yaml.tmpl" | k "$s" apply -f -
  for ((i = 0; i < MEMBERS[$s]; i++)); do
    ip="$(mongo_ip "mongo-$s-$i" "$(region_of "$s")")"
    k "$s" apply -f - <<YAML
apiVersion: v1
kind: Service
metadata:
  name: mongo-$s-$i
  namespace: wire
  annotations:
    networking.gke.io/load-balancer-type: "Internal"
    networking.gke.io/internal-load-balancer-allow-global-access: "true"
spec:
  type: LoadBalancer
  loadBalancerIP: "$ip"
  selector:
    statefulset.kubernetes.io/pod-name: mongo-$s-$i
  ports: [{ name: mongo, port: 27017, targetPort: 27017 }]
YAML
  done
done
for s in "${SITES[@]}"; do k "$s" -n wire rollout status "statefulset/mongo-$s" --timeout=600s; done

# Initiate the set once. Central members get priority 2 so the primary stays in us-central1.
C0="$(mongo_ip mongo-central-0 us-central1)"; C1="$(mongo_ip mongo-central-1 us-central1)"; C2="$(mongo_ip mongo-central-2 us-central1)"
E0="$(mongo_ip mongo-east-0 us-east1)"; E1="$(mongo_ip mongo-east-1 us-east1)"
STATUS="$(k central -n wire exec mongo-central-0 -- mongosh --quiet --eval 'try{rs.status().ok}catch(e){0}' 2>/dev/null || echo 0)"
if [ "$STATUS" != "1" ]; then
  echo "initiating replica set rs0"
  k central -n wire exec mongo-central-0 -- mongosh --quiet --eval "
    rs.initiate({_id:'rs0', members:[
      {_id:0, host:'$C0:27017', priority:2}, {_id:1, host:'$C1:27017', priority:2}, {_id:2, host:'$C2:27017', priority:2},
      {_id:3, host:'$E0:27017', priority:1}, {_id:4, host:'$E1:27017', priority:1}]})"
  for _ in $(seq 1 60); do
    k central -n wire exec mongo-central-0 -- mongosh --quiet --eval 'db.hello().isWritablePrimary' 2>/dev/null | grep -q true && break
    sleep 3
  done
  PRIMARY="$(for p in 0 1 2; do k central -n wire exec "mongo-central-$p" -- mongosh --quiet --eval 'db.hello().isWritablePrimary' 2>/dev/null | grep -q true && echo "mongo-central-$p" && break; done)"
  # localhost exception: the first user can be created on the primary without credentials
  k central -n wire exec "$PRIMARY" -- mongosh --quiet --eval "
    const a=db.getSiblingDB('admin');
    a.createUser({user:'root',pwd:'$ROOT_PW',roles:['root']});
    a.auth('root','$ROOT_PW');
    a.createUser({user:'wireapp',pwd:'$APP_PW',roles:[
      {role:'readWrite',db:'user-wire-transaction'},{role:'readWrite',db:'wire-verification'},{role:'readWrite',db:'wire-clearance'}]});"
else
  echo "replica set already initiated"
fi
echo "members: $(mongo_hosts)"
