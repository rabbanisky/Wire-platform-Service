# Runbooks

One section per alert. Alerts arrive by email and link here.

## Before you start

```bash
gcloud container clusters get-credentials wire-central --region us-central1 --dns-endpoint --project wireplatformservice
gcloud container clusters get-credentials wire-east    --region us-east1    --dns-endpoint --project wireplatformservice
C=gke_wireplatformservice_us-central1_wire-central
E=gke_wireplatformservice_us-east1_wire-east
kubectl --context $C -n wire get deploy,pods      # repeat with $E
```

Deployments are named `<service>-<blue|green>`; only one colour normally has pods.

Application logs (Cloud Logging, Logs Explorer):

```
resource.type="k8s_container" resource.labels.namespace_name="wire" resource.labels.container_name="app"
jsonPayload.message="wire_failed"
```

Field names are listed in [OBSERVABILITY-ARCHITECTURE.md](OBSERVABILITY-ARCHITECTURE.md). The queries in this file need a
release that writes JSON logs; for older pods replace `jsonPayload.message=` with `textPayload:`.

**Severity:** `critical` means users or money records are affected now: act immediately. `warning` means act within
the working day, sooner if it is getting worse.

## WireTelemetryMissing

**Means:** no metrics from a whole cluster. **Other alerts for it cannot fire**, so assume nothing about its health.

**Check**
- `kubectl --context $C -n wire get pods -l app=otel-collector` and `logs deploy/otel-collector --tail=100`
- Does the public site still answer? `curl -i https://app.wireplatformservice.com/actuator/health/readiness`

**Recover**
- `kubectl --context <ctx> -n wire rollout restart deployment/otel-collector`
- If the whole cluster is unreachable, treat it as a region outage (see WireServiceAbsent).

## WireServiceAbsent

**Means:** one service sends no health data from one region.

**Check**
- `get deploy,pods` in that region: are replicas 0, Pending or crashing?
- `kubectl describe pod <pod>` for events; `logs <pod> --previous` after a crash.

**Recover**
- Replicas 0 after a release or rollback: run **Actions > Rollback > switch** to the intended colour.
- Pending: the cluster has no capacity; scale the unused colour to 0.
- A planned region test also raises this.

## WireTargetDown

**Means:** the collector finds the pod but cannot read its metrics.

**Check**
- Is the pod Ready? Is it starting or stopping (normal for a few minutes during a release)?

**Recover**
- Delete the pod if it stays unready: `kubectl delete pod <pod>`.

## WireComponentDown

**Means:** a dependency check failed for 2 minutes. The `component` label says which.

**Check**
- `mongo`: `kubectl get pods -l app=mongo` in both regions.
- `verification` / `clearance`: check that service in the same region. `verification` asks App 2's readiness;
  `clearance` does a signed lookup, so a signing secret that differs between the two services also shows here.
- `customerData`: database reachable but no customers.
- `publish`: the publisher's latest attempt to send an event failed; logs `jsonPayload.message="ledger_stream_error"`.
- `sink` / `streamLag`: see WireLedgerStreamLag.

**Recover**
- Fix the dependency. Do not restart the service that reports the problem: it is only the messenger.

## WireSLOAvailabilityBurn

## WireSLOAvailabilityBudget

**Means:** too many public API requests return 5xx. `Burn` is urgent: at this rate the 30-day budget is gone within
days. `Budget` is a slow leak over days: plan a fix.

**Check**
- The SLO dashboard: how fast, and since when.
- Did a release just happen? Compare with the Actions run time.
- Any WireComponentDown at the same time?
- Logs: `jsonPayload.message="wire_store_unavailable" OR severity>=ERROR`

**Recover**
- After a release: **Actions > Rollback > switch** to the previous colour.
- Database errors: see WireComponentDown.

## WireSLOReadLatencyBurn

## WireSLOReadLatencyBudget

## WireSLOSubmitLatencyBurn

## WireSLOSubmitLatencyBudget

**Means:** too many reads take over 300 ms, or too many submissions take over 300 ms or 1 s.

**Check**
- Downstream health and recent release. A submission waits for App 2 and App 3.
- The database dashboard: command duration and operations waiting for a connection.
- CPU and memory of the pods on the service health dashboard.

**Recover**
- Roll back a recent release. Otherwise find the slow dependency before restarting anything.

## WireSLOCompletionBurn

## WireSLOCompletionBudget

**Means:** too many wires end as `FAILED` or take over 5 minutes to reach a final status. Wires that never finish are
not counted here; WireStuckWire covers them.

**Check**
- The transaction dashboard: outcomes, retries and time to a final status.
- Logs: `jsonPayload.message="wire_failed" OR jsonPayload.message="wire_pending_retry"`

**Recover**
- As under WireFailedWires and WireOutboxBacklog.

## WireFailedWires

**Means:** a wire is `FAILED`. It will **not** be retried.

**Check**
- Logs: `jsonPayload.message="wire_failed"` gives the transaction id and the reason.
- `GET /api/v1/wires/<id>` shows the stored state.
- Check the ledger before assuming nothing settled: `kubectl --context $C -n wire port-forward deploy/customer-verification-<colour> 8082`, then `curl "http://localhost:8082/api/v1/ledger?limit=200"` and look for the id.

**Recover**
- There is no requeue tool. After fixing the cause, ask the sender to submit again **with a new transaction id**, only after confirming the ledger holds no settlement for the old one.
- Record the wire and the decision.

## WireOutboxBacklog

**Means:** wires are waiting for another delivery attempt. After about 150 seconds they become `FAILED`, so this is urgent despite being a warning.

**Check**
- Health of customer-verification and transaction-clearance.
- Logs: `jsonPayload.message="wire_pending_retry"`

**Recover**
- Restore the failing service. Delivery resumes by itself.

## WireStuckWire

**Means:** a wire was accepted more than 5 minutes ago and is still `RECEIVED`, `SUBMITTED` or `PENDING_RETRY`. It is
neither settled nor refused.

**Check**
- `GET /api/v1/wires` for wires in those states, oldest first.
- Health of customer-verification and transaction-clearance.
- Is the outbox running? Logs: `jsonPayload.message="outbox_poll_failed" OR jsonPayload.message="outbox_lock_lost"`

**Recover**
- Restore the failing service or database; the outbox picks the wire up by itself. Do not edit the wire's status by
  hand: check the ledger first, as under WireFailedWires.

## WireNoPublisherLeader

**Means:** nothing is publishing the ledger to BigQuery. Settlement continues.

**Check**
- Publisher pods in both regions; logs `jsonPayload.message:"lease_"`
- MongoDB health.

**Recover**
- Restart the publisher deployment of the live colour. It resumes from its checkpoint.

## WireLedgerStreamLag

**Means:** the analytics feed is more than 60 seconds behind.

**Check**
- Publisher logs: `jsonPayload.message="ledger_stream_error"`
- Pub/Sub topic `wire-ledger-events` and its permissions.

**Recover**
- Fix the cause; the publisher catches up from its checkpoint. No manual replay is needed.

## WirePublishErrors

**Means:** publishing has failed repeatedly.

**Check**
- Same checks as WireLedgerStreamLag.

**Recover**
- If one entry fails over and over, note its transaction id and escalate: it blocks the whole feed.

## WireDeadLetters

**Means:** BigQuery refused events repeatedly. They are kept **7 days** only.

**Check**
- `gcloud pubsub subscriptions pull wire-ledger-events-dlq-hold --limit=5 --project wireplatformservice` (without `--auto-ack`)
- Compare the message with `infra/bigquery/clearance_ledger.schema.json`.

**Recover**
- Fix the schema or data, republish to `wire-ledger-events`, then acknowledge. The dedup view tolerates duplicates.

## WireBigQueryBacklog

**Means:** the BigQuery subscription is more than 10 minutes behind.

**Check**
- Subscription state in Pub/Sub; BigQuery table and the Pub/Sub service account permission.

**Recover**
- Restore the permission or table. Delivery resumes by itself.

## WireContainerRestarts

**Means:** a container restarted more than twice in 15 minutes.

**Check**
- `kubectl describe pod <pod>`: look for `OOMKilled` or failing probes.
- `logs <pod> --previous`

**Recover**
- After a release: roll back. Out of memory: compare `jvm_memory_used_bytes` before raising the limit.

## WireMemoryNearLimit

**Means:** a container uses over 90 % of its memory limit.

**Check**
- `jvm_memory_used_bytes` by area; recent load.

**Recover**
- Restart the pod if it is growing without load, and keep the metrics for analysis.

## wire App 1 unreachable

**Means:** the uptime check cannot reach the public readiness path. Users are probably affected.

**Check**
- `curl -i https://app.wireplatformservice.com/actuator/health/readiness`
- Gateway and HTTPRoute: `kubectl --context $C -n wire get gateway,httproute`
- Certificate and DNS.

**Recover**
- A 403 means an access policy is blocking the check.
- Otherwise restore the services, or roll back a recent release.

