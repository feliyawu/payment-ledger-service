# Load tests (k6)

`transfers.js` drives the API with three scenarios and ends with a reconciliation that fails the
run if any cached balance drifted from the ledger. So it checks **correctness under load**, not
only speed.

| Scenario | What it shows | Threshold |
|---|---|---|
| `spread` | Normal traffic across 50 accounts | p95 < 300 ms |
| `hotAccount` | Every transfer from one account: row-lock contention (ADR 0005) | p95 < 1 s |
| `replays` | Same `Idempotency-Key` twice: second is a replay (ADR 0008) | all checks pass |
| teardown | `POST /reconciliations` must report 0 mismatches (ADR 0009) | hard fail |

Any response other than 201 or 422 counts as `unexpected_responses` and fails the run.

## Run

Start the stack (`docker compose up -d --build`), then either:

```bash
# k6 installed locally (brew install k6)
k6 run -e API_KEY=$LEDGER_ADMIN_API_KEY load/transfers.js

# or with Docker (macOS/Windows: reach the host via host.docker.internal)
docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 -e API_KEY=$LEDGER_ADMIN_API_KEY grafana/k6:0.54.0 run - < load/transfers.js
```

Options: `API_KEY` (required, an ADMIN key, ADR 0020), `BASE_URL` (default `http://localhost:8080`), `CUSTOMERS` (default 50),
`DURATION` per scenario (default `1m`), `HOT_RATE` transfers/s out of the hot account (default `20`).
Example: `k6 run -e DURATION=30s -e HOT_RATE=200 load/transfers.js`.

To see p99 in the summary, add `--summary-trend-stats="med,p(95),p(99),max"`.

## Reading the result

- Compare `http_req_duration{scenario:spread}` with `{scenario:hotAccount}`: the gap is the cost
  of serializing on one row lock. Sharding a hot account into sub-accounts is the usual fix.
- With the observability profile running, watch `ledger_outbox_pending` in Prometheus during the
  run: it should rise briefly and return to ~0.

## Results (2026-12-16)

One laptop: Apple M4 (10 cores, 16 GB), OrbStack. k6 v2.4, the app (Java 21), PostgreSQL 16,
Kafka and Redis all ran on the same machine and shared its CPU. Each run: 1 minute, `spread` at
50/s and `replays` at 5/s, plus the hot account at `HOT_RATE`. Latency of the `hotAccount`
scenario, in ms:

| `HOT_RATE` | p50 | p95 | p99 | max | p99 / p50 | Dropped iterations |
|---|---|---|---|---|---|---|
| 20 | 5.1 | 9.5 | 14.0 | 26 | 2.8× | 0 |
| 100 | 3.6 | 7.2 | 11.8 | 65 | 3.2× | 0 |
| 200 | 2.6 | 5.0 | 21.9 | 112 | 8.4× | 3 |
| 500 | 2.0 | 12.1 | 50.9 | 243 | 26× | 44 |

Correctness held in every run: all checks passed, no response other than 201/422, and the
reconciliation in teardown found 0 mismatches (up to 558 requests/s in the 500 run).

What the numbers show:

- **The row lock shows up in the tail, not the median.** From 200/s the p99 grows much faster
  than the p50: most transfers still get the lock at once, but a few wait behind others. At
  500/s the p99 is 26× the median.
- **The median got faster as load rose.** That is warm-up (JIT, CPU leaving power saving, a warm
  connection pool), not the lock.
- **At 500/s the laptop itself saturates.** The `spread` scenario, which does not share a lock,
  also reached p99 ≈ 51 ms. So that run measures CPU contention as well as the hot row.
- **The lock is held for only part of each request.** A request takes ~3–5 ms end to end
  (HTTP, auth, idempotency, JSON), so one hot account does not saturate at 1000 / 5 = 200/s.
  These runs did not reach its limit.

These are local numbers: trust the pattern, not the absolute values. A real capacity number needs
the load generator on a separate machine and the database on its own host. If one account needs
more throughput than its row lock allows, the usual fix is to split it into sub-accounts.
