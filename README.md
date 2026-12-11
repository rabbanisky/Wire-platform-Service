# wire-java-platform

Java 21 / Spring Boot 4 microservices, MongoDB only (no data folders).

| Service | Port | Database | Role |
|---|---|---|---|
| user-wire-transaction (App 1) | 8080 | `user-wire-transaction` | Web UI + API where users enter wires; outbox retry to App 2 |
| customer-verification (App 2) | 8082 | `wire-verification` | Risk rules, customer data, UI; calls clearance |
| transaction-clearance | 8083 | `wire-clearance` | Ledger, 4 clearance checks, idempotent, transactional |
| ledger-analytics-publisher | 8084 | `wire-clearance` | Change stream on `ledger` -> Pub/Sub -> BigQuery (log sink locally) |

Service-to-service calls are HMAC-SHA256 signed (`X-Timestamp`, `X-Signature`).
Health: `/actuator/health`, `/actuator/health/readiness`; metrics `/actuator/prometheus` (`wire_health_up{component}`).

See [docs/DEPLOY.md](docs/DEPLOY.md) for the GCP deployment (Terraform, GitHub Actions, blue/green, HA/DR proof).

## Run locally
Needs JDK 21, Maven, and MongoDB **as a replica set** (transactions and change streams).

```bash
mongod --replSet rs0 --bind_ip 127.0.0.1 --port 27027 --dbpath <dir>   # then rs.initiate() once
export MONGO_TEST_URI='mongodb://127.0.0.1:27027/?replicaSet=rs0'
mvn verify                       # unit + integration tests
scripts/run-local.sh start       # UI at http://localhost:8080
mvn -pl e2e-tests verify -De2e.baseUrl=http://localhost:8080
scripts/run-local.sh stop
```
