#!/usr/bin/env bash
# Sets the weights of the public HTTPRoute (applied on the config cluster = central).
#   traffic.sh <blue-weight> <green-weight>
# The two pinned rules (x-wire-track header) let the pipeline smoke-test a colour before it gets traffic.
# Only the app paths are exposed through the Gateway; /actuator/prometheus etc. are not reachable from outside.
source "$(dirname "$0")/lib.sh"
BLUE="${1:?blue weight}"; GREEN="${2:?green weight}"
APP_HOST="${APP_HOST:-app.wireplatformservice.com}"
creds
PATHS=('Exact:/' 'PathPrefix:/api/' 'Exact:/app.js' 'Exact:/app.css' 'Exact:/actuator/health/readiness')
pinned() { # colour
  echo "    - matches:"
  for p in "${PATHS[@]}"; do
    t="${p%%:*}"; v="${p#*:}"
    echo "        - { path: { type: $t, value: \"$v\" }, headers: [{ name: x-wire-track, value: $1 }] }"
  done
  echo "      backendRefs: [{ group: net.gke.io, kind: ServiceImport, name: user-wire-transaction-$1, port: 8080 }]"
}
{
cat <<YAML
apiVersion: gateway.networking.k8s.io/v1
kind: Gateway
metadata:
  name: wire
  namespace: wire
  annotations:
    # Google-managed certificate (Certificate Manager map created by Terraform); no tls block when a certmap is used
    networking.gke.io/certmap: wire-certmap
spec:
  gatewayClassName: gke-l7-global-external-managed-mc
  listeners:
    - name: https
      protocol: HTTPS
      port: 443
      allowedRoutes: { kinds: [{ kind: HTTPRoute }] }
    - name: http
      protocol: HTTP
      port: 80
      allowedRoutes: { kinds: [{ kind: HTTPRoute }] }
  addresses:
    - type: NamedAddress
      value: wire-gateway-ip
---
apiVersion: gateway.networking.k8s.io/v1
kind: HTTPRoute
metadata: { name: http-to-https, namespace: wire }
spec:
  parentRefs: [{ name: wire, sectionName: http }]
  rules:
    - filters:
        - type: RequestRedirect
          requestRedirect: { scheme: https, statusCode: 301 }
---
apiVersion: gateway.networking.k8s.io/v1
kind: HTTPRoute
metadata: { name: user-wire-transaction, namespace: wire }
spec:
  parentRefs: [{ name: wire, sectionName: https }]
  hostnames: ["$APP_HOST"]
  rules:
YAML
pinned blue
pinned green
echo "    - matches:"
for p in "${PATHS[@]}"; do t="${p%%:*}"; v="${p#*:}"; echo "        - { path: { type: $t, value: \"$v\" } }"; done
cat <<YAML
      backendRefs:
        - { group: net.gke.io, kind: ServiceImport, name: user-wire-transaction-blue, port: 8080, weight: $BLUE }
        - { group: net.gke.io, kind: ServiceImport, name: user-wire-transaction-green, port: 8080, weight: $GREEN }
YAML
} | k central apply -f -
echo "traffic: blue=$BLUE green=$GREEN"
