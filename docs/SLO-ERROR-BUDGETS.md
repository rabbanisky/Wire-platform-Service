# SLOs and error budgets

Targets over a rolling 30 days, agreed on 2026-12-14. They are goals to manage against, not measured guarantees: traffic
is very low (about 25 submissions a day when last measured), so revisit them after a load test or a month of data.

## Indicators

| SLO | Good event | All events | Target | Budget |
|---|---|---|--:|--:|
| Availability | public request without a 5xx | all public requests | 99.9 % | 0.1 % (43 min of a full outage) |
| Read latency | `GET /api/v1/wires*` under 300 ms | those requests | 99 % | 1 % |
| Submit latency | `POST /api/v1/wires` under 300 ms | those requests | 95 % | 5 % |
| Submit latency | `POST /api/v1/wires` under 1 s | those requests | 99 % | 1 % |
| Completion | wire reaches a final status other than `FAILED` within 5 min | wires that reach a final status | 99.9 % | 0.1 % |
| Feed freshness | a minute in which the ledger feed is under 60 s behind | all minutes | 99 % | 1 % (about 7 h) |

"Public" means `user-wire-transaction`, without `/actuator`. The queries are in
`deploy/monitoring/rules/wire-alerts.yaml` (alerts) and `deploy/grafana/wire-slo.json` (dashboard).

The latency queries count only requests from pods that publish the threshold's histogram bucket, so requests served by
a release older than the threshold are left out instead of being counted as slow.

What these do not see:

- A request that never reaches the application (load balancer or cluster down). The uptime check covers that.
- A wire that never reaches a final status is not counted in Completion. The `WireStuckWire` alert covers it.

## Error budget

Error budget = `1 - target`. Budget left = `1 - (bad share over 30 days / budget)`. Burn rate = `bad share / budget`:
at 1 the budget lasts exactly 30 days, at 14.4 it is gone in about 2 days.

| Alert | Fires when the burn rate is | Meaning |
|---|---|---|
| `WireSLO…Burn` | above 14.4 over 1 h **and** 5 min, or above 6 over 6 h **and** 30 min | act now |
| `WireSLO…Budget` | above 1 over 3 days **and** 6 h | plan reliability work |

Both also need at least 10 events and 2 bad ones in the longer window, so a single failure in a quiet hour does not
page. Single failed wires are still reported at once by `WireFailedWires`. Freshness has no burn-rate alert;
`WireLedgerStreamLag` covers it.

The budget windows look back over data older than 25 hours, so Cloud Monitoring evaluates them every 5 minutes.

## What the budget decides

| Budget left | Releases | Work |
|---|---|---|
| above 50 % | as normal | as planned |
| 25 to 50 % | as normal, watch the SLO dashboard afterwards | look at the causes |
| below 25 % | only changes that are tested and reversible | reliability first |
| exhausted | fixes only | reliability only |

This is advisory: nothing blocks a release automatically. The release monitor separately rolls back a new colour on
its own errors, latency or failed wires.

## Review

Look at the SLO dashboard weekly and after every incident. Change a target only with the reason written here.
