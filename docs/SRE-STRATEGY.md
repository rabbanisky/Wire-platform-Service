# SRE strategy

## Aim

Know when a payment is delayed, refused or lost before a user reports it, and decide from numbers how much risk the
next change may carry.

## Practices

| Practice | How it is done here | Document |
|---|---|---|
| Service level objectives | Six targets over 30 days, measured at the public service | [SLO-ERROR-BUDGETS.md](SLO-ERROR-BUDGETS.md) |
| Alerting | Symptoms and error-budget burn, by email from Cloud Monitoring | [ALERTING-STRATEGY.md](ALERTING-STRATEGY.md) |
| Response | One runbook section for every alert | [RUNBOOKS.md](RUNBOOKS.md) |
| Telemetry | Metrics and JSON logs | [OBSERVABILITY-ARCHITECTURE.md](OBSERVABILITY-ARCHITECTURE.md) |
| Safe change | Blue/green with a monitored shift and automatic rollback | [DEPLOY.md](DEPLOY.md) |

## Gaps

- No on-call rota or named owners; alerts go to one email address.
- No distributed tracing.
- No synthetic transactions: with little traffic, a broken submission path may go unnoticed until someone uses it. A
  synthetic wire would write real ledger records, so it needs a marked test customer and a decision first.
- No load or failover testing, so the targets are untested.
- Database replication health is not measured.
