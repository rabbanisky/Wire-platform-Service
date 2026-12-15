# Dashboards

| File | Shows |
|---|---|
| `wire-overview.json` | Public traffic, success rate, latency, dependency health, pod resources |
| `wire-slo.json` | SLO compliance, error budget left, burn rate |
| `wire-transactions.json` | Wire outcomes, decisions, time to final status, retries |
| `wire-services.json` | One service at a time: requests, errors, latency, JVM, container |
| `wire-messaging.json` | Outbox, publisher, Pub/Sub backlog and dead letters |
| `wire-database.json` | MongoDB pool, commands, transactions, failures |

## Import

In Grafana: **Dashboards > New > Import**, upload a file and choose the data sources:

- **Application metrics:** a Prometheus data source holding the `wire_*`, `http_*`, `jvm_*` and `mongodb_*` series
  (Grafana Cloud metrics, or Managed Prometheus).
- **Google Cloud Monitoring:** the Cloud Monitoring data source for project `wireplatformservice`, with a service
  account that has `roles/monitoring.viewer`. It serves the CPU, memory, restart and Pub/Sub panels.

Importing a file again with the same `uid` replaces that dashboard. CI checks that every file parses and every query
is valid PromQL (`deploy/monitoring/check_rules.py`).
