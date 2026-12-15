# Alerting strategy

## How it works

```mermaid
flowchart LR
    R[deploy/monitoring/rules/wire-alerts.yaml] --> CI[CI: check_rules.py + promtool]
    R --> TF[Terraform]
    TF --> P[Cloud Monitoring PromQL alert policies]
    M[Managed Prometheus, GKE and Pub/Sub metrics] --> P
    U[Uptime check] --> P
    P --> E[Email]
```

- One file holds every rule. Terraform creates one policy per rule; nothing is edited in the console.
- `critical`: users or money records are affected now. `warning`: needs action within the working day.
- Every rule carries a description, impact, first check and runbook link (CI enforces this).
- The one recipient is the `alert_email` Terraform variable. Terraform refuses to apply while it is empty.

## Setup

1. Set the recipient: `gh secret set ALERT_EMAIL` (or `alert_email` in `terraform.tfvars`).
2. Actions > **Infra**: run with `apply` off and read the plan, then with `apply` on. Untick `platform` unless you
   also mean to redeploy MongoDB and the collectors.
3. Prove delivery: see below.

## Prove that a notification arrives

In Cloud Monitoring, create a temporary policy with the PromQL condition `vector(1)` on the `wire-alerts` channel,
wait for the email, then delete the policy. A configured channel is not proof that mail arrives.

## Alerts

| Alert | Severity | Fires when |
|---|---|---|
| wire App 1 unreachable | | Uptime check fails for 2 minutes |
| WireTelemetryMissing | critical | A cluster sends no metrics for 5 minutes |
| WireServiceAbsent | critical | A service sends no health data from a region for 5 minutes |
| WireTargetDown | warning | A pod cannot be scraped for 5 minutes |
| WireComponentDown | critical | A dependency check is down for 2 minutes |
| WireSLOAvailabilityBurn | critical | Public 5xx are using the error budget fast |
| WireSLOReadLatencyBurn, WireSLOSubmitLatencyBurn | warning | Slow requests are using the budget fast |
| WireSLOCompletionBurn | critical | Failed or late wires are using the budget fast |
| WireSLO…Budget (four) | warning | A slow leak over 3 days that would miss the target |
| WireFailedWires | critical | A wire ended as FAILED in the last 15 minutes |
| WireOutboxBacklog | warning | Wires waiting for retry for 2 minutes |
| WireStuckWire | critical | A wire without a final status for over 5 minutes |
| WireNoPublisherLeader | critical | No publisher leader for 3 minutes |
| WireLedgerStreamLag | warning | Feed over 60 s behind for 3 minutes |
| WirePublishErrors | warning | More than 5 publish errors in 10 minutes |
| WireDeadLetters | warning | Events held in the dead-letter subscription |
| WireBigQueryBacklog | warning | Oldest unacknowledged event over 10 minutes old |
| WireContainerRestarts | warning | More than 2 restarts in 15 minutes |
| WireMemoryNearLimit | warning | Memory above 90 % of the limit for 10 minutes |

## Limits

- Thresholds are first proposals. The burn-rate alerts and their minimum counts are explained in
  [SLO-ERROR-BUDGETS.md](SLO-ERROR-BUDGETS.md).
- `WireServiceAbsent` lists each service and region; add an entry when either changes.
- A Pub/Sub outage shows as `WireComponentDown` with `component="publish"`, and only once an event is waiting to be
  sent. The `sink` component still always reports UP.
- Out-of-memory kills have no separate metric; they show as restarts.
- Database replication health is not measured.
- A new error series can lose its first event in Managed Prometheus. The wire outcome counters are created at zero
  to avoid this; HTTP status series are not.
