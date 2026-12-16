# Service level objectives

What "working" means for the ledger, as numbers we can measure with the metrics the app already
exports (`/actuator/prometheus`, ADR 0012). When an objective is at risk, the
[runbook](runbook.md) says what to check and what to do.

The targets are a **choice, not a measurement**. Local k6 runs (`load/README.md`) show p99 well
under 50 ms, but on a laptop. The targets below are what a single small Cloud Run instance with
Cloud SQL (ADR 0013) can promise honestly. A tighter target (99.99%) would need several instances,
a highly available database and on-call cover, which this project does not have.

## Objectives

All windows are 30 days, rolling. 4xx responses (400, 401, 403, 404, 409, 422) are correct answers
to bad or conflicting requests, so they count as good.

| # | Objective | SLI (what we measure) | Target |
|---|---|---|---|
| 1 | Transfers are available | `POST /transfers` responses that are not 5xx | 99.9% |
| 2 | Transfers are fast | `POST /transfers` answered in ≤ 300 ms | 99% |
| 3 | Balances are correct | Accounts whose cached balance differs from their ledger lines | 0, always |
| 4 | Events are published promptly | Time the outbox has unpublished events without draining | < 1 minute |

### 1. Availability

```promql
1 - (
  sum(rate(http_server_requests_seconds_count{method="POST", uri="/transfers", status=~"5.."}[30d]))
  /
  sum(rate(http_server_requests_seconds_count{method="POST", uri="/transfers"}[30d]))
)
```

### 2. Latency

`application.yml` adds an exact histogram bucket at 300 ms (`management.metrics.distribution.slo`),
so this is a count, not an estimate between buckets:

```promql
sum(rate(http_server_requests_seconds_bucket{method="POST", uri="/transfers", le="0.3"}[30d]))
/
sum(rate(http_server_requests_seconds_count{method="POST", uri="/transfers"}[30d]))
```

Why 300 ms and not the ~10 ms seen locally: real deployments add network hops, a managed database
in another zone and cold starts. 300 ms is still fast for a payment API, and it leaves room for a
hot account to queue on its row lock (ADR 0005) without breaking the objective.

### 3. Correctness

This one has **no error budget**. A ledger that is wrong 0.1% of the time is a ledger nobody can
use. The nightly reconciliation (02:00, ADR 0009) compares every cached balance with the sum of its
ledger lines and publishes the result:

```promql
ledger_reconciliation_mismatches > 0                       # breach: the last run found drift
increase(ledger_reconciliation_runs_total[26h]) == 0       # breach: no run in the last 26 hours
```

The second line matters as much as the first: "0 mismatches" means nothing if reconciliation
stopped running.

### 4. Event freshness

Transfers commit their event to the outbox in the same transaction (ADR 0010); a publisher polls
every 500 ms. The backlog rising under load is normal. The backlog **never reaching zero for a
whole minute** means Kafka is down or too slow:

```promql
min_over_time(ledger_outbox_pending[1m]) > 0
```

Transfers keep working while this is breached; only downstream consumers (notifications) fall
behind. That is why it is an objective, not part of availability.

## Error budget

99.9% availability leaves **0.1% of transfer requests** per 30 days that may fail. At constant
traffic that is about **43 minutes** of full outage a month; the request-based number is the one
that counts.

| Budget left | What we do |
|---|---|
| > 50% | Ship features as usual |
| 10–50% | Every deploy needs a rollback plan; look at what spent the budget |
| < 10% | Freeze features; only reliability fixes until the window recovers |
| Objective 3 breached | Stop everything: follow runbook §1 before any other work |

## What is not covered

- **Reads** (`GET /accounts/{id}/balance`, statements): served from Redis and the database; they
  can get their own objective once there is real traffic to set it from.
- **Notification delivery** to users: the consumer is idempotent and has a dead letter topic
  (ADR 0017); runbook §3 covers it, but there is no objective yet.
- **Alert delivery**: the alert rules in `observability/alerts.yml` follow these objectives and show
  in Prometheus and on the Grafana dashboard, but nothing routes them to email or chat
  (no Alertmanager).
