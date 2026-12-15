#!/usr/bin/env bash
# Deploys the self-managed MongoDB replica set: 3 members in us-central1, 2 in us-east1.
# Each member is its own single-replica StatefulSet with a fixed internal load-balancer IP (reserved by Terraform) so
# members reach each other across regions. Member names are <member>.wire.internal, resolved with hostAliases:
# loopback inside the member's own pod (a pod cannot reach its own load-balancer VIP), the LB IP everywhere else.
# Idempotent. On a running replica set members change one at a time, central-0 (normally the primary) last.
source "$(dirname "$0")/lib.sh"
creds
load_member_ips
KEYFILE="$(secret wire-mongo-keyfile)"
ROOT_PW="$(secret wire-mongo-root)"
APP_PW="$(secret wire-mongo-app)"

mongo_eval() { # member, then mongosh arguments; prints the last line, empty if the member cannot be asked
  local m="$1"; shift
  k "$(member_site "$m")" -n wire exec "$m-0" -c mongo -- mongosh --quiet "$@" 2>/dev/null | tail -1 || true
}
healthy() { # does this member see all members as primary or secondary?
  [ "$(mongo_eval "$1" -u root -p "$ROOT_PW" --authenticationDatabase admin --eval \
    "const s=rs.status(); s.members.length===${#MEMBERS[@]} && s.members.every(m=>m.health===1&&(m.state===1||m.state===2))")" = true ]
}
wait_healthy() { local _; for _ in $(seq 1 120); do healthy "$1" && return 0; sleep 5; done; return 1; }

# Optional one-time reset (MONGO_RESET=true) to recreate never-initiated members with new sizes. It deletes volumes, so
# it needs proof from every member that there is nothing to lose: either its volume was never provisioned, or the member
# answers that it belongs to no replica set. No answer is not proof: the reset is refused and nothing is deleted.
may_hold_data() { # member; false only when its volume is certainly empty
  local m="$1" phase answer
  phase="$(k "$(member_site "$m")" -n wire get pvc "data-$m-0" --ignore-not-found -o jsonpath='{.status.phase}')" || {
    echo "$m: cannot read its volume claim"; return 0; }
  case "$phase" in ""|Pending) return 1;; esac # no claim, or never bound to a disk
  answer="$(mongo_eval "$m" --eval 'db.hello().setName ? "IN_SET" : "NO_SET"')"
  [ "$answer" = NO_SET ] && return 1
  echo "$m: has a volume and ${answer:+belongs to a replica set}${answer:-did not answer}"
  return 0
}
if [ "${MONGO_RESET:-false}" = true ]; then
  BLOCKED=false
  for m in "${MEMBERS[@]}"; do may_hold_data "$m" && BLOCKED=true; done
  [ "$BLOCKED" = false ] || { echo "refusing to reset: a volume may hold data, nothing was deleted"; exit 1; }
  for m in "${MEMBERS[@]}"; do
    s="$(member_site "$m")"
    k "$s" -n wire delete statefulset "$m" --ignore-not-found --wait=true
    k "$s" -n wire delete pvc "data-$m-0" --ignore-not-found
  done
fi

# An initiated set holds data and must keep a majority. hello() needs no login and names the set once initiated.
INITIATED=false
for m in "${MEMBERS[@]}"; do
  [ "$(mongo_eval "$m" --eval 'db.hello().setName || ""')" = rs0 ] && { INITIATED=true; break; }
done
if [ "$INITIATED" = true ]; then
  OK=false
  for m in "${MEMBERS[@]}"; do healthy "$m" && { OK=true; break; }; done
  [ "$OK" = true ] || { echo "the replica set is not fully healthy: fix that first, nothing was changed"; exit 1; }
fi

for s in "${SITES[@]}"; do
  k "$s" apply -f "$DIR/k8s/00-base.yaml" >/dev/null
  k "$s" -n wire create secret generic mongo-keyfile --from-literal=keyfile="$KEYFILE" --dry-run=client -o yaml | k "$s" apply -f - >/dev/null
  # One-time cleanup of the first layout (one StatefulSet per site). It was never initiated, so it holds no data.
  k "$s" -n wire delete statefulset "mongo-$s" --ignore-not-found --wait=true
  for old in 0 1 2; do k "$s" -n wire delete pvc "data-mongo-$s-$old" --ignore-not-found; done
done

for ((i = ${#MEMBERS[@]} - 1; i >= 0; i--)); do
  m="${MEMBERS[$i]}"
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
  k "$s" -n wire rollout status "statefulset/$m" --timeout=900s
  if [ "$INITIATED" = true ]; then
    wait_healthy "$m" || { echo "$m did not rejoin the set: stopping before the next member"; exit 1; }
  fi
done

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
# The backup job logs in as wirebackup, which may only read (role "backup"). Created or refreshed on the primary.
BACKUP_PW="$(secret wire-mongo-backup)"
PRIMARY=""
for p in 0 1 2; do
  [ "$(mongo_eval "mongo-central-$p" --eval 'db.hello().isWritablePrimary')" = true ] && { PRIMARY="mongo-central-$p"; break; }
done
if [ -n "$PRIMARY" ]; then
  k central -n wire exec "$PRIMARY-0" -c mongo -- mongosh --quiet -u root -p "$ROOT_PW" --authenticationDatabase admin --eval "
    const a=db.getSiblingDB('admin');
    if (a.getUser('wirebackup')) a.updateUser('wirebackup',{pwd:'$BACKUP_PW',roles:[{role:'backup',db:'admin'}]});
    else a.createUser({user:'wirebackup',pwd:'$BACKUP_PW',roles:[{role:'backup',db:'admin'}]});" >/dev/null
  echo "backup user ready"
else
  echo "no primary found: the backup user was not created or refreshed"
fi
echo "members: $(mongo_hosts)"
