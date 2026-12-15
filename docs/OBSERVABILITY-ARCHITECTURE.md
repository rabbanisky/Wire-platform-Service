# Observability architecture

This document covers application logs and metrics. Alerts are in [ALERTING-STRATEGY.md](ALERTING-STRATEGY.md),
targets in [SLO-ERROR-BUDGETS.md](SLO-ERROR-BUDGETS.md) and dashboards in [deploy/grafana](../deploy/grafana/README.md).

## Metrics

Each service publishes Prometheus metrics at `/actuator/prometheus`; the collector sends them to Managed Prometheus.
Besides the HTTP, JVM and business counters:

| Metric | From | Meaning |
|---|---|---|
| `wire_health_up{component}` | all | 1 up, 0 down |
| `mongodb_driver_commands_seconds{command,collection,server_address,status}` | all | Database calls and their duration |
| `mongodb_driver_pool_size`, `_checkedout`, `_waitqueuesize` | all | Connection pool; a wait queue above 0 means saturation |
| `wire_completion_seconds{outcome}` | user-wire-transaction | Time from accepting a wire to its final status |
| `wire_outbox_pending` | user-wire-transaction | Wires waiting for redelivery |
| `wire_outbox_oldest_age_seconds` | user-wire-transaction | Age of the oldest wire without a final status |
| `wire_ledger_publish_seconds{outcome}` | publisher | Time for Pub/Sub to accept one event |
| `wire_ledger_stream_lag_seconds` | publisher | Delay of the analytics feed |

- The two `wire_outbox_*` values come from the shared database, so every pod reports the same number. Query them with
  `max`, never `sum`.
- Public API latency has bucket boundaries at 300 ms and 1 s, so the share of requests within those limits is exact.
- The `currency` label of `wire_settled_amount_total` is `CAD`, `USD`, `EUR`, `GBP` or `other`; the ledger keeps the
  value as received.
- No id (transaction, customer, request) is ever a metric label.

Measure what users experience on `user-wire-transaction` with `uri!~"/actuator.*"`. The other services' request
metrics also contain the dependency checks.

## Application logs

Each service writes one JSON object per line to standard output
(`libs/wire-common/.../logging/GcpJsonLogFormatter.java`). GKE sends the lines to Cloud Logging, which reads `severity`
and `time` and keeps the other fields in `jsonPayload`.

| Field | Present | Meaning |
|---|---|---|
| `time`, `severity` | always | `severity` is `ERROR`, `WARNING`, `INFO` or `DEBUG` |
| `message` | always | For application events, a fixed name such as `wire_failed`. It names the operation; search on it |
| `logger`, `thread` | always | |
| `service`, `version` | always | `version` is the image tag, which is the commit that was released |
| `environment`, `region`, `track` | always | `track` is the blue/green colour |
| `request_id` | during a request or redelivery | The correlation id. Sent between services as `X-Request-ID` and returned to the caller |
| `trace_id` | during a request or redelivery | From the W3C `traceparent` header. There are no spans yet, so there is no `span_id` |
| `error_category` | warnings and errors from the application | `authentication`, `conflict`, `database`, `dependency`, `delivery`, `publish`, `leadership`, `health`, `unexpected` |
| `error`, `error_type`, `stack_trace` | when there is a failure | Stack traces only for unexpected failures; an outage of MongoDB or Pub/Sub gives one line per failure |

Event details (`transaction_id`, `status`, `attempts` and so on) are fields of their own. Values are cut at 1,000
characters and stack traces at 16,000. These fields are for logs only; never copy an id into a metric label.

### What is not logged

Amounts, request and response bodies, signing secrets and connection strings. Customer ids, transaction ids and the
caller's address are logged because they are needed to investigate a payment. Two limits:

- `error` holds text from exceptions and from the downstream service's reply. A MongoDB error can repeat parts of the
  command that failed.
- With `LEDGER_SINK=log` (local runs only) the publisher writes each whole ledger event, amounts included. The cluster
  uses Pub/Sub.

### Searching

```
resource.type="k8s_container" resource.labels.namespace_name="wire"
jsonPayload.transaction_id="T-0001"
```

Add `severity>=WARNING` for problems only, or use `jsonPayload.request_id` to follow one request through all services.

### Examples

Common fields (`logger`, `thread`, `environment`, `region`, `track`) are left out, and long values are shortened. The
first five come from test runs; the last two show the shape of events that the tests do not produce.

Success:

```json
{"severity":"INFO","message":"wire_completed","service":"user-wire-transaction","request_id":"8903e5c0...","trace_id":"8bd2b8e5...","transaction_id":"T-0001","status":"SETTLED","attempts":1}
```

Business rejection (not an error):

```json
{"severity":"INFO","message":"clearance_result","service":"transaction-clearance","request_id":"822ed0d5...","transaction_id":"T-0008","customer_id":"C1006","status":"REJECTED","rejection_code":"NO_STRUCTURING"}
```

Outbox retry:

```json
{"severity":"WARNING","message":"wire_pending_retry","service":"user-wire-transaction","request_id":"req-check-42","error_category":"dependency","transaction_id":"LOG-1","attempts":1,"next_attempt_at":"2026-12-15T02:53:54Z","error":"verification unreachable: ... Connection refused"}
```

Retries used up (this is the application's dead-letter case; the wire needs an operator):

```json
{"severity":"ERROR","message":"wire_failed","service":"user-wire-transaction","error_category":"delivery","transaction_id":"OUTBOX-1","attempts":3,"error":"verification unreachable: ... Connection refused"}
```

Unhandled exception (written by the web server, once):

```json
{"severity":"ERROR","message":"Servlet.service() for servlet [dispatcherServlet] ... threw exception ...","request_id":"req-500","error_category":"unexpected","error_type":"java.lang.IllegalStateException","stack_trace":"java.lang.IllegalStateException: ..."}
```

MongoDB failure:

```json
{"severity":"ERROR","message":"wire_store_unavailable","service":"user-wire-transaction","request_id":"...","error_category":"database","error":"com.mongodb.MongoTimeoutException: ..."}
```

Pub/Sub publish failure (the entry is sent again):

```json
{"severity":"WARNING","message":"ledger_stream_error","service":"ledger-analytics-publisher","error_category":"publish","error_type":"java.util.concurrent.ExecutionException","error":"java.util.concurrent.ExecutionException: ..."}
```

Messages that Pub/Sub moves to its dead-letter topic never pass through application code, so there is no log event for
them here.

### Health changes

`health_down` (with the component and the reason) and `health_recovered` are written when a health check changes, not
on every check. A service that is starting can report `health_down` once before its dependencies are ready.

### Configuration

`logging.structured.format.console` in each service's `application.yml` selects the format. The deployment template
sets `SERVICE_VERSION` and `ENVIRONMENT`; without them the fields read `dev` and `local`.
