*As deployed · 12 Dec 2026 · GCP project wireplatformservice · Follows the design of 11 Dec 2026*

# Java wire platform: architecture as deployed

The design has been built and is running. Four Spring Boot services run on two GKE Autopilot clusters, in **us-central1** and **us-east1**. They share one self-managed MongoDB replica set, stream the clearance ledger to **BigQuery** and report metrics to Google Managed Prometheus and **Grafana Cloud**. Releases go through GitHub Actions with blue/green traffic shifting. This page follows the design section by section and marks every place where what runs differs from what was planned.

- **App 1 · user-wire-transaction**: Built. A user enters a wire in the UI, it is stored in MongoDB database `user-wire-transaction`, sent to App 2, and tracked to a final status. The UI is plain HTML and JavaScript.
- **App 2 · two ported services**: `customer-verification` and `transaction-clearance` carry the Python rules over exactly. All 11 scenarios give the expected outcome locally and through the live site.
- **Two clusters, HA and DR**: Both regions serve traffic. With every central app scaled to 0, the live site kept serving from east. Loss of the MongoDB members was not tested.
- **3 · Ledger to BigQuery**: Built and checked live: the 6 ledger rows from the journey test reached `wire_analytics.clearance_ledger`.
- **4 · Health in Grafana Cloud**: The collector sends metrics to Managed Prometheus and Grafana Cloud. The Kubernetes app shows the east cluster only.
- **Pipeline**: Release is manual. Blue is live at 100 %. The approve step has no reviewer, and the quota allows only one colour at a time.

## Contents

- [01 What changed since the design](#01-what-changed-since-the-design)
- [02 Services as built](#02-services-as-built)
- [03 End-to-end request flow](#03-end-to-end-request-flow)
- [04 Decision logic carried over](#04-decision-logic-carried-over)
- [05 Wire status lifecycle in App 1](#05-wire-status-lifecycle-in-app-1)
- [06 Clearance ledger to BigQuery (requirement 3)](#06-clearance-ledger-to-bigquery-requirement-3)
- [07 Health checks and metrics (requirement 4)](#07-health-checks-and-metrics-requirement-4)
- [08 GCP architecture as deployed](#08-gcp-architecture-as-deployed)
- [09 Failure scenarios](#09-failure-scenarios)
- [10 CI/CD: PR → CI → Build → Scan → Stage → Approve → Blue/Green → Monitor → Rollback](#10-cicd-pr--ci--build--scan--stage--approve--bluegreen--monitor--rollback)
- [11 Blue/green on the Gateway](#11-bluegreen-on-the-gateway)
- [12 Repository layout and how it was built](#12-repository-layout-and-how-it-was-built)
- [13 Decisions and open items](#13-decisions-and-open-items)

## 01 What changed since the design

Most differences come from three limits: the project quota (250 GB of SSD per region and 12 CPUs in total, with increase requests denied), the rules of GKE Autopilot, and details the design could not know in advance. A few come from your decisions: self-managed MongoDB, no AWS CloudWatch, and the two regions only.

| Topic | Design | As deployed | Status |
|---|---|---|---|
| Region layout | us-central1 and us-east1 only, MongoDB 3 + 2 | The same | **Same** |
| MongoDB | Atlas recommended, Private Service Connect | Self-managed mongo:7.0 on GKE, one StatefulSet per member, internal load balancers with global access, keyfile authentication | **Changed** |
| Scale | 3 or more pods per service, HPA 3 to 10, PDB keeps 2 | 1 pod per service per cluster, no HPA, PDB allows 1 unavailable, green stack at 0 | **Changed** |
| Java and UI | Java 25, Thymeleaf pages | Java 21 (Temurin), Spring Boot 4.1.3, plain HTML and JavaScript | **Changed** |
| Retry of wires | outbox_events collection, ShedLock | The wire document is the outbox; a retry loop under a MongoDB-backed lock | **Changed** |
| Sign-in | IAP, Cloud Armor, JWT | None: the UI is public. The services read an IAP header that nothing sets | **Gap** |
| Control plane | Not specified | No public endpoint; reachable only through the DNS endpoint with IAM; authorised networks limited to the VPC | **Added** |
| Pipeline | PR, CI, Build, Scan, Stage, Approve, Blue/Green, Monitor, Rollback, automatic on push to main | The same nine stages, reduced in places (section 10). Release is manual since PR 12 | **Changed** |
| Observability | Two collectors per cluster, Grafana synthetic checks, alerts as code | One collector per cluster, a Cloud Monitoring uptime check, dashboard and alert rules as files to import by hand | **Changed** |
| Nightly BigQuery reconcile | CronJob at 02:00 UTC | Not built | **Gap** |

### Gaps in the Python platform, and how the Java build closes them

| Found in the Python code | Result in the Java build |
|---|---|
| Clearance ran in one region only, so losing it stopped all settlement | Clearance runs in both clusters. **Closed** |
| Ledger kept in one Redis pod with no persistence | Ledger in MongoDB `wire-clearance` with a unique index on `transactionId`. **Closed** |
| Daily-cap and structuring checks read first and wrote afterwards, so two wires could both pass | Checks and the ledger write commit in one MongoDB transaction that also updates a per-customer document. **Closed** |
| Each cluster had its own replica set, seeded from `data/*.json` | One replica set across both regions; no `data/` folder. **Closed** |
| Public UI with no sign-in; shared secret copied by hand | Secrets now come from Secret Manager. The UI is still public. **Partly closed** |
| Manual deploy with no test, scan, approval or rollback | Automated build, scan, smoke test, staged cutover and rollback. The approval step has no reviewer yet. **Partly closed** |

## 02 Services as built

Stack for all four services: Java 21, Spring Boot 4.1.3, the MongoDB sync driver with transactions and change streams, virtual threads, Micrometer with a Prometheus endpoint, and container images built with Jib. No service keeps session state: every pod in either region can serve any request.

| Service | Role | MongoDB database · collections | Endpoints |
|---|---|---|---|
| **user-wire-transaction**<br>**App 1** port 8080 | UI to create and track wires. Saves each wire first, then submits it to App 2, and retries wires App 2 could not take. | `user-wire-transaction`<br>· `wire_transactions`<br>· `scheduler_locks` | `POST /api/v1/wires`<br>`GET /api/v1/wires`<br>`GET /api/v1/wires/{id}`<br>`GET /api/v1/customers`<br>`GET /api/v1/scenarios` |
| **customer-verification**<br>**App 2** port 8082 | Port of the Python verification rules and the analyst console. Forwards approved wires to clearance. | `wire-verification`<br>· `customers`<br>· `verifications`<br>· `simulated_transactions`<br>· `seed_changelog` | `POST /api/v1/verify`<br>`POST /api/v1/transactions`<br>`GET /api/v1/customers`<br>`GET /api/v1/simulated-transactions`<br>`GET /api/v1/ledger`<br>`POST /internal/v1/customers/import` |
| **transaction-clearance**<br>**App 2** port 8083 | Port of the Python clearance engine. Settles a wire only if the signature is valid and all four checks pass; idempotent on `transactionId`. | `wire-clearance`<br>· `ledger`<br>· `customer_velocity` | `POST /api/v1/clear`<br>`GET /api/v1/transactions/{id}`<br>`GET /api/v1/ledger` |
| **ledger-analytics-publisher**<br>**req. 3** port 8084 | Streams each new ledger entry to Pub/Sub. Both clusters run one; the pod holding the lease publishes. | `wire-clearance` (reads)<br>· `analytics_checkpoint`<br>· `leader_lease` | No business API; health and metrics only |

### Python to Java mapping

| Python module | Java replacement |
|---|---|
| `customer_verification/rules.py` | The verification policy: pure functions with no I/O, same points, thresholds and reason codes |
| `transaction_clearance/engine.py` | The clearance decider, run inside a MongoDB transaction and retried on transient errors |
| `store.py` (memory or Redis) | MongoDB repositories for the ledger and the per-customer velocity document |
| `repository.py` (file or Mongo) | MongoDB only. The file mode and the `data/` folder are gone; seed data loads once per database |
| `common/security.py` (HMAC) | The shared `wire-common` library: request signer and verifier, same `X-Timestamp` and `X-Signature` headers |
| `common/observability.py` | Actuator health probes and Micrometer Prometheus metrics; a `wire_health_up{component}` gauge per health component; request and trace ids in every log line |
| `tests/` (Python) | JUnit tests against a real mongod replica set, plus an end-to-end test that runs the 11 scenarios over HTTP (the `e2e-tests` module) |

## 03 End-to-end request flow

![One wire from the UI to settlement. Teal arrows carry the wire between services. For REVIEW or DECLINE, steps 7 to 12 are skipped and step 13 returns at once. If verification or clearance cannot be reached, App 1 stores PENDING_RETRY and the retry loop resends with the same transactionId, so a wire cannot settle twice.](docs/images/01-request-sequence.png)

*Figure 1. One wire from the UI to settlement. Teal arrows carry the wire between services. For REVIEW or DECLINE, steps 7 to 12 are skipped and step 13 returns at once. If verification or clearance cannot be reached, App 1 stores PENDING_RETRY and the retry loop resends with the same transactionId, so a wire cannot settle twice.*

### Contract between App 1 and App 2

App 1 saves the wire **before** calling App 2 and reuses the same `transactionId` on every retry. Both `verifications` and `ledger` have unique indexes on it, so idempotency holds across all three services. Calls between services are signed with HMAC-SHA256 over the timestamp and the body, with a clock window of 300 seconds, as in the Python apps.

## 04 Decision logic carried over

Both rule sets match the Python code exactly. The thresholds are configuration values, not constants in the code.

### customer-verification: decide

| Step | Rule | Result |
|---|---|---|
| Validate | customer id, amount, country and ISO time are present and valid | 400 validation_error |
| Load customer | profile from `wire-verification.customers` | DECLINE (unknown customer); 503 if the database is down |
| Hard rules | amount ≤ 0 or above 50,000; country KP, IR or MM; timestamp in the future | DECLINE |
| Risk points | +40 over the customer's own wire limit · +15 over 50 % of that limit · +25 outside the home country · +20 between 22:00 and 06:00 | score, capped at 100 |
| Bands | 70 or more · 30 to 69 · below 30 | DECLINE · REVIEW (held) · APPROVE, forwarded to clearance |

### transaction-clearance: settle

| Check | Passes when |
|---|---|
| HMAC | signature valid and the clock within 300 seconds, else 401 |
| Idempotency | a stored result for the same `transactionId` is returned as is |
| `UPSTREAM_APPROVED` | decision APPROVE and risk below 30 |
| `AMOUNT_SANE` | 0 &lt; amount ≤ 50,000 |
| `DAILY_CAP` | settled in the last 24 hours plus this wire is at most 100,000 |
| `NO_STRUCTURING` | fewer than 3 wires between 8,000 and 9,999.99 in 24 hours |

All four checks run and the first failure becomes the rejection code. If all pass, the wire is **SETTLED** with a settlement id like `STL-20261211-446F72C1`. The ledger insert and the customer velocity update commit together, so two simultaneous wires for one customer conflict and retry.

### The 11 acceptance scenarios

| Scenario | Outcome | Why it matters |
|---|---|---|
| T-0001, T-0002, T-0006, T-0007, T-0011 | **SETTLED** | ordinary wires; T-0011 carries risk 25, below the review band |
| T-0003, T-0010 | **HELD_FOR_REVIEW** | risk 30 to 69: waits for an analyst, never reaches clearance |
| T-0004, T-0005, T-0009 | **DECLINED** | hard rule hit or risk 70 or more |
| T-0008 | **REJECTED** | verification approves; clearance rejects it as the third near-10,000 wire in a day (`NO_STRUCTURING`) |

Checked on the live site: the journey test passed 5 of 5, and BigQuery holds exactly the six wires that reach clearance (T-0001, T-0002, T-0006, T-0007, T-0008, T-0011).

## 05 Wire status lifecycle in App 1

![Status values stored in user-wire-transaction.wire_transactions. The retry loop redelivers wires that App 2 could not take (PENDING_RETRY) and wires left mid-flight by a dead pod, under a MongoDB-backed lock so one pod at a time retries. FAILED raises an alert.](docs/images/02-wire-lifecycle.png)

*Figure 2. Status values stored in user-wire-transaction.wire_transactions. The retry loop redelivers wires that App 2 could not take (PENDING_RETRY) and wires left mid-flight by a dead pod, under a MongoDB-backed lock so one pod at a time retries. FAILED raises an alert.*

## 06 Clearance ledger to BigQuery (requirement 3)

![Settlement never waits for analytics: the ledger write commits in MongoDB first and the stream follows within seconds. If Pub/Sub or BigQuery is down, the publisher stops advancing its resume token and catches up later. Checked live: the 6 ledger rows from the journey test reached the table.](docs/images/03-bigquery-stream.png)

*Figure 3. Settlement never waits for analytics: the ledger write commits in MongoDB first and the stream follows within seconds. If Pub/Sub or BigQuery is down, the publisher stops advancing its resume token and catches up later. Checked live: the 6 ledger rows from the journey test reached the table.*

### Why a change stream and not a write from clearance

If clearance wrote to Pub/Sub directly, a crash between the MongoDB commit and the publish would lose an entry. The change stream follows the oplog, so every committed insert is published at least once. Duplicates are removed in BigQuery by the dedup view. A lease document with a short expiry makes sure only one pod streams at a time; if its region fails, the standby takes the lease and resumes from the saved token.

| Item | What exists |
|---|---|
| Pub/Sub | Topic `wire-ledger-events`; dead-letter topic `wire-ledger-events-dlq`; subscription `wire-ledger-to-bigquery` with 10 delivery attempts |
| Subscription type | BigQuery subscription that uses the table schema, so rows land with no code in between |
| Dataset | `wire_analytics` in the **US** multi-region |
| Table | `clearance_ledger`, partitioned by day and clustered by `customer_id` and `status`; schema in `infra/bigquery/clearance_ledger.schema.json`, including `published_at` |
| View | `clearance_ledger_dedup`: the latest row per transaction. Analysts should query the view, because Pub/Sub delivers at least once |
| Identity | The Pub/Sub service agent writes to the dataset; the publisher's Kubernetes service account publishes to the topic through Workload Identity |
| Not built | The nightly reconcile job that compares MongoDB and BigQuery counts |

## 07 Health checks and metrics (requirement 4)

![The collector exports to Managed Prometheus always, and to Grafana Cloud when the three grafana-cloud secrets have values. The Kubernetes app in Grafana shows wire-east only, because the agent does not fit in central.](docs/images/04-observability.png)

*Figure 4. The collector exports to Managed Prometheus always, and to Grafana Cloud when the three grafana-cloud secrets have values. The Kubernetes app in Grafana shows wire-east only, because the agent does not fit in central.*

### Health checks per service

| Service | Liveness | Readiness | Reported as metrics |
|---|---|---|---|
| user-wire-transaction | `/actuator/health/liveness` | `/actuator/health/readiness`, includes its MongoDB check | `wire_health_up` components: mongo, verification; `wire_outbox_pending` |
| customer-verification | same | same, includes MongoDB | components: mongo, clearance, customerData |
| transaction-clearance | same | same, includes MongoDB | component: mongo |
| ledger-analytics-publisher | same | same, includes MongoDB | components: mongo, sink, streamLag; `wire_ledger_stream_lag_seconds` |

A downstream service never counts toward readiness. If clearance were part of verification's readiness, a clearance outage would remove every verification pod from the load balancer and take the UI down too. The retry loop in App 1 handles that case, so downstream problems only raise alerts.

### What is configured

| Piece | As deployed |
|---|---|
| Probes | Startup, liveness and readiness probes call the Actuator endpoints on the service port. The Gateway health check also uses the readiness path. There is no separate management port |
| Metrics path | `/actuator/prometheus`, scraped by pod annotation. The Gateway exposes only the app paths and the readiness endpoint, so metrics are not reachable from the internet |
| Collector | One `otel-collector` per cluster, scraping every 15 s, adding `cluster`, `region` and the `cloud.region` attributes Managed Prometheus needs |
| Exporters | `googlemanagedprometheus` always; `otlphttp/grafana` only when the three `grafana-cloud-*` secrets have values (the collector refuses to start with an exporter that has no endpoint) |
| Grafana Cloud | OTLP endpoint with basic authentication, credentials from Secret Manager. Checked: 20 `wire_health_up` series across both clusters in Managed Prometheus |
| Kubernetes app | Helm chart `k8s-monitoring` (Alloy, kube-state-metrics) installed in east only; node-exporter, logs and events are off on Autopilot |
| Dashboard and alerts | `deploy/grafana/wire-platform-dashboard.json` (11 panels) and `alert-rules.yaml` (component down, outbox backlog, ledger stream lag); imported by hand |
| External check | Cloud Monitoring uptime check on the readiness path every 60 s, with an alert policy. No Grafana synthetic checks |

### The collector configuration in use

```yaml
receivers:
  prometheus:                         # pods annotated prometheus.io/scrape, every 15 s
processors:
  memory_limiter: { check_interval: 5s, limit_mib: 300 }
  resource:                           # cluster, region and what Managed Prometheus needs
    attributes:
      - { key: cluster,            value: wire-east,  action: upsert }
      - { key: cloud.region,       value: us-east1,   action: upsert }
      - { key: k8s.cluster.name,   value: wire-east,  action: upsert }
      - { key: k8s.namespace.name, value: wire,       action: upsert }
exporters:
  googlemanagedprometheus: {}
  otlphttp/grafana:                   # present only when the Grafana secrets have values
    endpoint: ${env:GRAFANA_CLOUD_OTLP_ENDPOINT}
    auth: { authenticator: basicauth/grafana }
service:
  pipelines:
    metrics:
      exporters: [googlemanagedprometheus, otlphttp/grafana]
```

Queries that work in Grafana Explore on the stack's Prometheus data source: `min by (service, region, component) (wire_health_up)` for health, and `max(wire_ledger_stream_lag_seconds)` for the BigQuery stream.

## 08 GCP architecture as deployed

![As deployed on 12 Dec 2026. Teal = running, grey = idle or shared, red = not installed. Each cluster runs one replica of each blue service; MongoDB keeps its majority (3 of 5) in us-central1. The load balancer, Pub/Sub, BigQuery, Managed Prometheus and Grafana Cloud are not tied to either region.](docs/images/05-gcp-architecture.png)

*Figure 5. As deployed on 12 Dec 2026. Teal = running, grey = idle or shared, red = not installed. Each cluster runs one replica of each blue service; MongoDB keeps its majority (3 of 5) in us-central1. The load balancer, Pub/Sub, BigQuery, Managed Prometheus and Grafana Cloud are not tied to either region.*

### Infrastructure managed by Terraform

| Area | Resources |
|---|---|
| Project | APIs enabled (GKE, compute, DNS, Certificate Manager, Pub/Sub, BigQuery, Secret Manager, fleet, multi-cluster services and others); the default network is not created |
| Network | VPC `wire-vpc`, a subnet per region (10.10.0.0/20 and 10.11.0.0/20 with pod and service ranges), Cloud NAT, a firewall rule for MongoDB, a global IP for the Gateway, five reserved internal addresses for the MongoDB members |
| GKE | Two Autopilot clusters (`wire-central`, `wire-east`), private nodes, no public endpoint, DNS endpoint on, Workload Identity, Managed Prometheus, Gateway API, fleet membership; multi-cluster services and ingress features with central as the config cluster |
| Edge | A record for `app.wireplatformservice.com`, a DNS-authorised Certificate Manager certificate and map |
| Data | Artifact Registry (`us`), Pub/Sub topic, dead-letter topic and BigQuery subscription, dataset, table and dedup view |
| Secrets | Four generated secrets (shared HMAC secret, Mongo root and app passwords, keyfile) in Secret Manager, plus three empty containers for Grafana Cloud |
| Identity | Workload Identity Federation pool and provider for GitHub, restricted to the repository; two service accounts (`wire-deployer` for releases, `wire-terraform` for Terraform) |
| Monitoring | Uptime check on the readiness path and an alert policy |

### Per-service Kubernetes objects (each cluster)

- One `Deployment` per colour (`-blue`, `-green`), one replica when running, requests of 100m CPU and 512Mi memory, non-root, with startup, liveness and readiness probes.
- A `Service`, a `PodDisruptionBudget` that allows one unavailable pod, and no autoscaler.
- `ServiceExport` and `HealthCheckPolicy` for multi-cluster routing.
- A default-deny `NetworkPolicy` with explicit allows between the services, and a per-site policy for MongoDB.
- Secrets reach the pods from a Kubernetes secret that the deploy script fills from Secret Manager. Pods use Workload Identity; no key files exist.

### MongoDB on GKE

Five StatefulSets with one replica each, named `mongo-central-0` to `-2` and `mongo-east-0` and `-1`. Each member has a reserved internal load balancer address with global access, so the members reach each other across regions. A pod cannot reach its own load balancer address, so each pod maps its own hostname to loopback and its peers to their load balancer addresses (host aliases). The replica set `rs0` gives the central members priority 2 and the east members priority 1. Authentication uses a keyfile, with two users: `root` and `wireapp`. Each member has a 10 Gi pd-balanced disk.

## 09 Failure scenarios

The last column says what was actually exercised on this deployment. Entries marked "Not tested" are the designed behaviour only.

| Failure | What happens | Tested |
|---|---|---|
| Central apps down (all four services at 0 replicas) | The load balancer drops central; east serves everyone. The journey test passed 5 of 5 through the Gateway during the outage; central came back by itself in about 8 minutes (a JVM start takes about 45 seconds at 100m CPU) | **Yes** |
| Pod crash or node drain | Readiness fails and the pod leaves the load balancer. With one replica per service there is a short gap until the replacement is ready | **Not tested** |
| Region outage, us-east1 | The 3 central members are still a majority, so MongoDB keeps accepting writes; the load balancer serves from central | **Not tested** |
| Region outage, us-central1 | East serves the UI, but its 2 MongoDB members are not a majority, so new wires cannot be saved until an operator promotes east (forced reconfiguration). RTO is manual; RPO is the few seconds of writes not yet copied | **Not tested** |
| App 2 unreachable | App 1 stores PENDING_RETRY and the retry loop resends with the same id; no duplicate settlement | **Tested locally** |
| Pub/Sub or BigQuery down | Settlement continues; the publisher stops advancing its resume token and replays when the service returns | **Tested locally** |
| Region holding the lease fails | The lease expires and the standby takes it, resuming from the saved token | **Not tested on GCP** |
| Grafana Cloud unreachable | The exporter uses the collector's default queue and retries; Managed Prometheus still receives data | **Not tested** |
| Bad release | The cutover job restores the previous colour to 100 %. The second release failed earlier, at stage, so no traffic had moved | **Not exercised** |
| Bad data or operator error | No MongoDB backups are configured on the self-managed replica set | **Gap** |

## 10 CI/CD: PR → CI → Build → Scan → Stage → Approve → Blue/Green → Monitor → Rollback

![The nine stages of the design, as they run today. Only PR and CI are automatic. Stage deploys the idle colour to both production clusters with no traffic, and the smoke test reaches it through the Gateway by the x-wire-track header.](docs/images/06-pipeline.png)

*Figure 6. The nine stages of the design, as they run today. Only PR and CI are automatic. Stage deploys the idle colour to both production clusters with no traffic, and the smoke test reaches it through the Gateway by the x-wire-track header.*

| Stage | Workflow · job | What runs | Gate |
|---|---|---|---|
| **PR and CI** | `ci.yml` on every pull request (also reused by Release) | `build-test`: a real MongoDB replica set, all unit and integration tests (34), then a local end-to-end run of the four services. `security`: Trivy filesystem scan for dependencies, secrets and IaC. `terraform-check`: format, validate and script parsing | All three jobs green |
| **Build** | `release.yml` · `build` (matrix of 4) | Installs the reactor modules, then Jib builds and pushes `us-docker.pkg.dev/wireplatformservice/wire/&lt;service&gt;:&lt;git sha&gt;`; the digest is read from Jib's output file | Image pushed |
| **Scan** | `release.yml` · `build` | Trivy image scan (fixable CRITICAL fails), then a cosign keyless signature through GitHub OIDC | No fixable CRITICAL |
| **Stage** | `release.yml` · `stage` | Picks the idle colour, deploys it to both clusters with no traffic, opens the Gateway on the first release, and smoke-tests the colour through the Gateway with the `x-wire-track` header (it waits up to 45 minutes for the certificate on the first release) | Smoke test passes |
| **Approve** | `release.yml` · `approve` | GitHub environment `production`. It has no required reviewers, so it passes without a person | **No reviewer set** |
| **Blue/Green and Monitor** | `release.yml` · `cutover` | `traffic.sh` moves HTTPRoute weights to 10, 50 and 100 %. After each step `monitor.sh` polls the public readiness endpoint every 10 s (2 minutes at 10 % and 50 %, 5 minutes at 100 %); three failed checks mean rollback. It does not read 5xx ratio, latency or lag | Readiness stays 200 |
| **Promote** | `release.yml` · `cutover` | The previous colour is scaled to 0 right after success (to free quota) and stays deployed | none |
| **Rollback** | `release.yml` (on failure) and `rollback.yml` (manual) | Automatic: previous colour back to 100 %. Manual: scale the chosen colour up, send it 100 %, scale the other to 0 | Blue serving |
| **Infra** | `infra.yml` (manual, main only, environment `infra`) | `terraform`: init, plan, apply only if asked. `platform`: `mongo-up.sh` (StatefulSets, replica set, users) and `observability.sh` (collectors) | Run on demand |

![Infra is run on demand. The platform job is idempotent: a re-run skips replica-set initiation when the set exists. The mongo_reset option recreates never-initiated members and refuses once the replica set exists.](docs/images/07-infra-workflow.png)

*Figure 7. Infra is run on demand. The platform job is idempotent: a re-run skips replica-set initiation when the set exists. The mongo_reset option recreates never-initiated members and refuses once the replica set exists.*

### Access and variables

- **Keyless deploys.** GitHub Actions signs in to GCP through Workload Identity Federation. Because GitHub's subject claims are immutable, the bindings use repository and branch attributes, not subject names.
- **Variables, not secrets.** Only non-secret values are stored in GitHub (project id, WIF provider, service accounts, state bucket, billing account, hostname, `RELEASE_ENABLED`). Passwords stay in Secret Manager.
- **Environments.** `production` and `infra` exist; neither has reviewers yet.

## 11 Blue/green on the Gateway

![traffic.sh writes the weights and the two header-pinned rules. The same pattern applies to every service. Both colours share one database, so schema changes ship as expand then contract. The quota allows one colour at a time, so a release needs the idle colour to fit alongside the live one.](docs/images/08-blue-green.png)

*Figure 8. traffic.sh writes the weights and the two header-pinned rules. The same pattern applies to every service. Both colours share one database, so schema changes ship as expand then contract. The quota allows one colour at a time, so a release needs the idle colour to fit alongside the live one.*

The public HTTPRoute lives on the config cluster (central) and has three kinds of rule: one rule per colour pinned by the `x-wire-track` header, so a colour can be tested before it gets traffic, and a weighted rule for everyone else. Only the app paths (`/`, `/api/`, the two static files and the readiness endpoint) are routed from the internet.

**Quota limit.** A release starts the idle colour next to the live one in both clusters. Central has two small nodes that are nearly full, so the second colour stays Pending there. The second release failed for this reason at the stage job, before any traffic moved, and green was scaled back to 0. Raising the quota, or releasing in place, would remove the limit.

## 12 Repository layout and how it was built

```
Wire-platform-Service/
├─ pom.xml                          parent: Java 21, Spring Boot 4.1.3 BOM, Jib
├─ libs/wire-common/                HMAC signer and filter, error model, request ids, Mongo config, health gauge
├─ services/
│  ├─ user-wire-transaction/        App 1: UI, REST, status lifecycle, retry loop
│  ├─ customer-verification/        App 2: verification policy, clearance client, analyst console
│  ├─ transaction-clearance/        App 2: clearance decider, transactional ledger
│  └─ ledger-analytics-publisher/   change stream to Pub/Sub, lease
├─ e2e-tests/                       the 11 scenarios over HTTP (local or the live URL)
├─ infra/
│  ├─ terraform/                    project, network, GKE, data, identity, DNS, monitoring
│  └─ bigquery/clearance_ledger.schema.json
├─ deploy/
│  ├─ k8s/                          service, mongo, export and otel templates
│  ├─ scripts/                      deploy, traffic, scale, monitor, mongo-up, observability, lib
│  └─ grafana/                      dashboard JSON and alert rules
├─ scripts/                         bootstrap-gcp.sh (one-time), run-local.sh
├─ docs/DEPLOY.md
└─ .github/workflows/               ci.yml · release.yml · rollback.yml · infra.yml
```

### The order it was built in

1. **Local first.** The four services, the common library and the end-to-end test, run on a local replica set. All 34 tests and the 5-test end-to-end run passed locally and on a CI runner.
2. **GitHub.** A private repository, CI on pull requests, and the first merge.
3. **GCP foundation.** A bootstrap script run by you (state bucket, service accounts, identity federation), then Terraform: network, both clusters, data services, DNS and certificate.
4. **Platform.** The MongoDB replica set and the collectors, through the Infra workflow.
5. **First release.** Build, scan, stage and cutover with blue at 100 %.
6. **Proof.** The live journey test, the BigQuery check, the failover test, then Grafana Cloud and the Kubernetes agent.

### Fixes made after the first deployment

| PR | Change | Why |
|---|---|---|
| 1 | The GCP deployment: Terraform, manifests, blue/green pipeline | First deployment |
| 2 | Terraform service account bound by repository attribute; Mongo readiness uses a TCP check | Immutable GitHub claims; the mongosh probe timed out |
| 3 | One MongoDB StatefulSet per member with host aliases | A pod cannot reach its own internal load balancer address |
| 4 | Shrink to fit quota: small pods, one replica, pd-balanced disks, idle colour at 0 | A Mongo pod stayed Pending on GCE quota |
| 5, 6 | Release build installs the parent POM and sibling modules | Jib could not resolve them |
| 7 | Image digest read from Jib's output | The deployer lacks a Container Analysis permission |
| 8, 10, 11 | Collector: Grafana exporter only with credentials; template variables exported; location attributes and Recreate rollout | Crash loop, empty exporter list, rejected writes |
| 9 | `mongo-up.sh` checks the replica set as root | Re-runs tried to initiate again |
| 12 | Release is manual only | Every merge staged a colour that stayed Pending |

## 13 Decisions and open items

### Decided

- **Regions:** us-central1 and us-east1 only; MongoDB 3 + 2. A full us-central1 loss needs a manual promotion of east.
- **MongoDB:** self-managed open-source MongoDB on GKE, not Atlas.
- **Monitoring:** Grafana Cloud as a proof of concept; AWS CloudWatch is not used.
- **Domain and control plane:** `app.wireplatformservice.com`, with the control plane locked down to the DNS endpoint.
- **Releases:** manual, not on every merge.

### Open items and risks

| Item | Detail | Suggested action |
|---|---|---|
| Approve has no reviewer | **Gap** Anyone who can run Release can reach production without a second person | Add required reviewers to the `production` environment |
| Terraform state is readable by project Viewers | **Gap** The state holds the generated Mongo and HMAC secrets. Viewers get read access to the bucket by default | Remove the project-viewer access from the state bucket, or use narrower roles; rotate the secrets if anyone untrusted has Viewer |
| A Grafana token was shared in a chat | **Gap** It is also the token stored as `grafana-cloud-token` | Create a new token, update the secret, re-run the platform step, then revoke the old one |
| No sign-in on the UI | **Gap** The UI is public | Add IAP and Cloud Armor, or restrict by network |
| DNSSEC | The DS record (key tag 42415) is not yet at the registrar | Add it at the registrar |
| Quota | **Changed** Denied increases (probably the free-trial billing account) keep it at one colour and one replica | Upgrade billing and re-request; then HPA, more replicas and a real blue/green are possible |
| Monitor is shallow | **Changed** Readiness polling only | Add 5xx ratio, latency and stream lag from Managed Prometheus |
| MongoDB backups and loss test | **Gap** No backups; losing the central members was not tested | Add scheduled dumps or snapshots; rehearse the east promotion |
| Grafana Kubernetes app | **Changed** East only | Add central when it has room |
| Cost | **Changed** The clusters and load balancers bill every hour | Run `terraform destroy` when finished testing |

### Everyday commands

```bash
# run a release (builds, stages, then moves traffic)
gh workflow run release.yml --ref main
# roll back to a colour
gh workflow run rollback.yml --ref main -f colour=blue
# set up or repair MongoDB and the collectors (no Terraform apply)
gh workflow run infra.yml --ref main -f apply=false -f platform=true -f mongo_reset=false
# reach a cluster (private; DNS endpoint, IAM only)
gcloud container clusters get-credentials wire-east --region us-east1 --dns-endpoint
```
