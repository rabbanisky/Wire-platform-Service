# Wire Platform

![Java](https://img.shields.io/badge/Java-21-orange) ![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4-6DB33F) ![MongoDB](https://img.shields.io/badge/MongoDB-7.0-47A248) ![GKE](https://img.shields.io/badge/GKE-Autopilot-4285F4) ![Terraform](https://img.shields.io/badge/IaC-Terraform-7B42BC)

**Accepts wire transfers, checks them twice, records the outcome and streams it to analytics.** Four services, two regions, one global endpoint.

> [!IMPORTANT]
> Proof of concept. `SETTLED` means **approved and recorded**, not money moved. No bank or payment network is connected. No user sign-in yet.

## Contents

[Services](#services) · [Wire flow](#wire-flow) · [Decision rules](#decision-rules) · [Reliability](#reliability) · [Architecture](#architecture) · [Security](#security) · [Observability](#observability) · [HA / DR](#high-availability-and-disaster-recovery) · [Release](#release) · [Run locally](#run-locally) · [Limitations](#known-limitations)

## Services

| Service | Port | Role | Data |
|---|---|---|---|
| `user-wire-transaction` (App 1) | 8080 | Web UI and API; saves, submits, retries | Wires, history, retry queue |
| `customer-verification` (App 2) | 8082 | Risk scoring; analyst console | Customers, risk decisions |
| `transaction-clearance` (App 2) | 8083 | Final checks; transactional ledger | Ledger, 24-hour totals |
| `ledger-analytics-publisher` | 8084 | Ledger → Pub/Sub → BigQuery | Checkpoint, leader lease |

- Each service owns its data.
- Service calls are HMAC-SHA256 signed over method, path and body; unsigned, altered or older than 5 minutes → refused.

## Wire flow

```mermaid
flowchart LR
    U([User]) --> A["App 1<br/>Save"]
    A --> V{"Verification<br/>Risk score"}
    V -->|"70+ or auto rule"| D([DECLINED])
    V -->|"30 to 69"| H([HELD_FOR_REVIEW])
    V -->|"below 30"| C{"Clearance<br/>4 checks"}
    C -->|all pass| S([SETTLED])
    C -->|any fail| R([REJECTED])
    S --> Q[("Ledger")]
    R --> Q
    Q --> P["Publisher"] --> B[("BigQuery")]
```

| Status | Meaning | Final |
|---|---|:---:|
| `RECEIVED` | Saved, not yet sent | No |
| `SUBMITTED` | Awaiting App 2 | No |
| `PENDING_RETRY` | Temporary failure; retrying | No |
| `SETTLED` | All checks passed; settlement ID issued | Yes |
| `REJECTED` | Clearance check failed | Yes |
| `HELD_FOR_REVIEW` | Needs an analyst (no release step yet) | Yes |
| `DECLINED` | High risk or automatic rule | Yes |
| `FAILED` | Undeliverable or faulty; operator action | Yes |

## Decision rules

Defaults; all configurable.

### Risk score (verification)

| Signal | Points |
|---|---:|
| Above customer's own limit | +40 |
| Above 50 % of that limit | +15 |
| Outside home country | +25 |
| Local time 22:00 to 06:00 | +20 |

**Automatic decline:** unknown customer · amount ≤ 0 · amount > 50,000 · country `KP`, `IR`, `MM` · more than 5 minutes in the future.

**Outcome:** `< 30` approve · `30–69` review · `≥ 70` decline. Score is capped at 100.

### Clearance checks

| Check | Passes when |
|---|---|
| `UPSTREAM_APPROVED` | Verification approved, score < 30 |
| `AMOUNT_SANE` | 0 < amount ≤ 50,000 |
| `DAILY_CAP` | Settled in 24 h, including this wire, ≤ 100,000 |
| `NO_STRUCTURING` | Not the 3rd wire of 8,000–9,999.99 in 24 h |

All four run and are recorded. The first failure is the rejection reason.

<details>
<summary><b>Sample scenarios</b>: 11 wires → 5 settled · 1 rejected · 2 held · 3 declined</summary>

Submit in order: `T-0006` to `T-0008` depend on each other.

| Wire | Customer · amount · context | Why | Score | Result |
|---|---|---|---:|---|
| T-0001 | C1001 · 2,500 · Calgary | Normal | 0 | Settled |
| T-0002 | C1002 · 18,000 · Montréal | 72 % of limit | 15 | Settled |
| T-0003 | C1003 · 7,200 · Dubai · 03:20 | Foreign, off hours | 45 | Held |
| T-0004 | C1004 · 4,000 · Pyongyang | High-risk country | 100 | Declined |
| T-0005 | C1005 · 75,000 · Edmonton | Over ceiling | 100 | Declined |
| T-0006 | C1006 · 9,500 · Calgary | 1st in band | 0 | Settled |
| T-0007 | C1006 · 9,800 · Calgary | 2nd in band | 0 | Settled |
| T-0008 | C1006 · 9,900 · Calgary | 3rd in band | 0 | Rejected |
| T-0009 | C9999 · 1,000 · Calgary | Unknown customer | 100 | Declined |
| T-0010 | C1007 · 9,000 · Winnipeg | Above 8,000 limit | 40 | Held |
| T-0011 | C1008 · 6,000 · London | Foreign | 25 | Settled |

</details>

## Reliability

**Principle:** a failure may delay a wire, never lose it or settle it twice.

| Failure | Behaviour |
|---|---|
| Same transaction ID, same details | Original wire returned |
| Same transaction ID, different details | Refused with `409` |
| App 2 unavailable | `PENDING_RETRY`: 5 attempts over ~2.5 min, then `FAILED` |
| Clearance unavailable | 3 tries, then App 1 retries |
| Customer data unavailable | Fail closed; no decision |
| Database error before the save | User asked to resend with the same ID |
| Database error after the save | Saved wire returned; delivered later |
| Late reply from a superseded attempt | Ignored |
| Worker dies mid-delivery | Picked up after 60 s |
| Concurrent wires, one customer | Serialised in one ledger transaction |
| `400`, `401`, `502` from App 2 | `FAILED`, not retried |
| Pub/Sub down | Settlement continues; feed resumes from checkpoint |

**Analytics feed**

- One leader across both regions; takeover in ~30 s.
- At-least-once delivery, ordered per customer; deduplicated by `clearance_ledger_dedup`.
- Lag grows while publishing fails; alert at 60 s ([alerting](docs/ALERTING-STRATEGY.md)).
- No usable stream position → the ledger is replayed from the last published entry.
- Contains only `SETTLED` and `REJECTED` wires.

## Architecture

```mermaid
flowchart TB
    U([Users]) --> DNS["Cloud DNS<br/>app.wireplatformservice.com"]
    DNS --> LB["Global HTTPS Load Balancer<br/>multi-cluster Gateway · TLS"]
    subgraph central["wire-central · us-central1"]
        S1["4 services<br/>blue / green"]
        M1[("MongoDB × 3")]
    end
    subgraph east["wire-east · us-east1"]
        S2["4 services<br/>blue / green"]
        M2[("MongoDB × 2")]
    end
    LB --> S1
    LB --> S2
    S1 --> M1
    S2 --> M1
    M1 <-->|replication| M2
    S1 -.-> PS["Pub/Sub"]
    S2 -.-> PS
    PS --> BQ[("BigQuery")]
    S1 -.-> OB["Managed Prometheus<br/>Grafana Cloud"]
    S2 -.-> OB
```

| Area | Implementation |
|---|---|
| Project | `wireplatformservice`, provisioned by Terraform via GitHub Actions |
| Clusters | GKE Autopilot, private, active/active, one fleet; `central` holds the Gateway config |
| Network | One VPC, VPC-native; subnets `10.10.0.0/20`, `10.11.0.0/20` |
| Ingress | One global IP; nearest healthy cluster; HTTP → HTTPS |
| Exposed paths | `/`, `/api/*`, `/app.js`, `/app.css`, `/actuator/health/readiness` |
| Egress | Cloud NAT per region |
| Data | One MongoDB replica set (3 + 2); one database per domain |
| Sizing | 1 pod per service per cluster; no autoscaling |

> [!NOTE]
> NAT addresses are auto-allocated and can change. Reserve static IPs before asking a third party to allow-list them.

## Security

- **No public control plane:** DNS endpoint only, gated by IAM.
- **No key files:** Workload Identity for pods; Workload Identity Federation for GitHub.
- **Secrets:** Secret Manager, copied to Kubernetes secrets at deploy time.
  - 4 generated: HMAC key, MongoDB root and app passwords, replica-set keyfile.
  - 3 operator-supplied: Grafana Cloud endpoint, instance ID, token.
- **Supply chain:** Trivy image scan, keyless cosign signing (not yet verified by the clusters).

## Observability

One OpenTelemetry collector per cluster, 15 s scrape → **Google Managed Prometheus** and **Grafana Cloud**.

Health metric `wire_health_up` (`1` up, `0` down), per service and component:

```promql
min by (service, cluster, component) (wire_health_up)
```

- Downstream failures alert but do not remove pods from service.
- Grafana Kubernetes monitoring in both clusters: cluster metrics and the `wire` namespace's container logs.
- Alerts: created by Terraform and sent by email ([alerting](docs/ALERTING-STRATEGY.md), [runbooks](docs/RUNBOOKS.md)).
- Logs: one JSON object per line with severity, request id and event name ([log fields](docs/OBSERVABILITY-ARCHITECTURE.md)).
- Six dashboards in [`deploy/grafana/`](deploy/grafana/), imported manually.
- Targets and error budgets: [SLOs](docs/SLO-ERROR-BUDGETS.md), [SRE strategy](docs/SRE-STRATEGY.md).

## High availability and disaster recovery

**Verified live:** all `us-central1` application services scaled to zero.

| Check | Result |
|---|---|
| Public requests | 12 / 12 HTTP 200 from `us-east1` |
| End-to-end scenarios | 5 / 5 passed |
| Central recovery | ~8 min, mostly JVM start-up |

| Not covered | Impact |
|---|---|
| Loss of central MongoDB | No writes until east is manually promoted (not rehearsed) |
| Pod crash or node drain | Short gap; single replica |
| Data loss | Scheduled backups and a restore test are written but not yet run live; up to 6 hours of writes can be lost ([docs/BACKUP-RESTORE.md](docs/BACKUP-RESTORE.md)) |

## Release

```mermaid
flowchart LR
    T([Manual start]) --> CI["Build · Test"] --> SC["Scan · Sign"] --> ST["Stage idle colour<br/>smoke test"]
    ST --> AP["Approval step"] --> TR["10 % → 50 % → 100 %"]
    TR -->|healthy| OK([Old colour to 0])
    TR -->|failed calls, 5xx, slowness or failed wires| RB([Roll back])
```

- Test a colour before it takes traffic: header `x-wire-track: blue|green`.
- The `production` environment requires a reviewer and runs only from `main`.
- Current quota may leave staged pods `Pending`; the release then stops before any traffic moves.
- Setup and operations: [`docs/DEPLOY.md`](docs/DEPLOY.md).

## Run locally

**Needs:** JDK 21, Maven, MongoDB as a replica set.

```bash
mongod --replSet rs0 --bind_ip 127.0.0.1 --port 27027 --dbpath <dir>   # then rs.initiate() once
export MONGO_TEST_URI='mongodb://127.0.0.1:27027/?replicaSet=rs0'
mvn verify                       # unit + integration tests
scripts/run-local.sh start       # UI at http://localhost:8080
mvn -pl e2e-tests verify -De2e.baseUrl=http://localhost:8080
scripts/run-local.sh stop
```

## Cluster access

```bash
gcloud config set project wireplatformservice
gcloud container clusters get-credentials wire-central --region us-central1 --dns-endpoint
gcloud container clusters get-credentials wire-east    --region us-east1    --dns-endpoint
```

## Known limitations

| Priority | Gap | Decision needed |
|:---:|---|---|
| 🔴 High | Held wires have no approve or reject path | Analyst workflow |
| 🔴 High | No funds movement | Settlement system integration |
| 🔴 High | No sign-in; submitter recorded as `local-user` | Add authentication |
| 🟠 Medium | Off-hours rule trusts user-entered time | Use system clock? |
| 🟠 Medium | No currency conversion | Restrict or convert |
| 🟠 Medium | Declines and holds absent from BigQuery | Reporting source |
| 🟠 Medium | Shared limits set in two services | Joint change control |
| 🟠 Medium | `FAILED` wires have no retry tool | Runbook and alerting |
| 🟡 Low | No notifications | Recipients and timing |
| 🟡 Low | 8 synthetic customers only | Onboarding process |

**Platform:** no log export, tracing, profiling, Cloud Armor, IAP, point-in-time database recovery or in-VPC MongoDB TLS (scheduled backups: see docs/BACKUP-RESTORE.md).

## GCP resource hierarchy

Organization -> folder -> project, with configurable IAM and optional organization-policy guardrails, is implemented in Terraform and tested offline. It has **not** been applied: the live project is still outside any organization. See [docs/GCP-HIERARCHY.md](docs/GCP-HIERARCHY.md) for the models, variables, IAM matrix, the migration steps and the limits.

## Code map

| Topic | Classes |
|---|---|
| Intake and status | `WireService`, `WireStore`, `WireModels` |
| Retry and App 2 call | `OutboxRetrier`, `VerificationClient` |
| Risk and verification | `VerificationPolicy`, `VerificationController`, `ClearanceClient`, `SeedData` |
| Clearance and ledger | `ClearanceDecider`, `LedgerStore` |
| Analytics feed | `LedgerStreamer`, `LeaderLease`, `LedgerEvents`, `Sinks` |
