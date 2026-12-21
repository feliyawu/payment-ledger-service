# Load tests (k6)

`transfers.js` drives the API with three scenarios and ends with a reconciliation that fails the
run if any cached balance drifted from the ledger. So it checks **correctness under load**, not
only speed.

| Scenario | What it shows | Threshold |
|---|---|---|
| `spread` | Normal traffic across 50 accounts | p95 < 300 ms |
| `hotAccount` | Every transfer from one account: row-lock contention (ADR 0005) | p95 < 1 s |
| `replays` | Same `Idempotency-Key` twice: second is a replay (ADR 0008) | all checks pass |
| `retryStorm` (optional) | `STORM_SIZE` copies of one request at once, like a client retrying a timeout in a burst | every copy 201 or 409 + `Retry-After`, one original, one journal entry; a retry after `Retry-After` replays it |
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
`DURATION` per scenario (default `1m`), `HOT_RATE` transfers/s out of the hot account (default `20`),
`STORM_RATE` retry-storm bursts/s (default `0` = off) and `STORM_SIZE` copies per burst (default `10`).
Example: `k6 run -e DURATION=30s -e HOT_RATE=200 load/transfers.js`, or
`k6 run -e STORM_RATE=10 -e STORM_SIZE=50 load/transfers.js` for a retry storm.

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

## Results: retry storm (2026-12-16, before ADR 0021)

Same laptop and setup as above (`HOT_RATE` 20). The retry storm sends bursts of identical
requests, all with one `Idempotency-Key`, at the same moment. The first copy claims the key
(`INSERT ... ON CONFLICT`); every other copy **waits on that claim, holding a database
connection**, until the first commits, then replays its response (ADR 0008). The pool has 10
connections. Latency of the `spread` scenario, i.e. ordinary users who are not retrying, in ms:

| Storm | Duplicate requests/s | DB connections: max active / max waiting | p50 | p95 | p99 | max |
|---|---|---|---|---|---|---|
| off | 0 | 3 / 0 | 5.6 | 9.6 | 11.9 | 22 |
| 5 bursts/s × 20 copies | 100 | 3 / 0 | 5.0 | 10.6 | 17.7 | 29 |
| 10 bursts/s × 50 copies | 500 | **10 / 15** | 4.2 | 13.5 | **107.5** | 292 |

Connection counts were sampled from `/actuator/prometheus` about five times a second; Prometheus
itself scrapes every 15 s and misses bursts this short.

- **Correctness held.** In all 900 bursts every copy got 201, exactly one was the original and
  the rest were replays, and all copies carried the same journal entry: money moved once.
  Reconciliation found 0 mismatches.
- **Ordinary users paid for it.** With 50-copy bursts the pool ran out (10 of 10 busy, 15
  requests waiting for a connection) and the p99 of users who were not retrying rose 9× (12 →
  108 ms). Their median did not move: the damage is in the tail, during each burst.
- **Burstiness, not volume, is the problem.** 500 duplicates/s × ~5 ms each is only ~2.5
  connections on average (Little's law). But 50 arrive in the same instant, and 49 of them sit on
  a connection while they wait.

What would fix it:

- Answer a duplicate whose original is **still running** with `409` and `Retry-After` at once,
  instead of waiting, so it never holds a connection. The client retries and gets the replay.
  **Done in ADR 0021**, results below.
- A short `lock_timeout` on the claim, so a waiting copy gives up instead of queueing (rejected in
  ADR 0021: the copy still holds a connection for the timeout).
- Clients that retry with **exponential backoff and jitter** do not create bursts in the first
  place; that is the root cause of a real retry storm, and stays a client-side rule.

### After ADR 0021 (2026-12-21)

Each request with an `Idempotency-Key` first tries a non-blocking PostgreSQL advisory lock for that
key. A copy that arrives while the original is still running gets `409` + `Retry-After: 1` at once;
the script then waits `Retry-After` and retries once, which must replay the original. Same laptop,
same runs (`DURATION=1m`, `HOT_RATE` 20), pool sampled the same way:

| Storm | DB connections: max active / max waiting | p50 | p95 | p99 | max |
|---|---|---|---|---|---|
| off | 5 / 0 | 5.1 | 9.7 | 13.7 | 71 |
| 5 bursts/s × 20 copies | 4 / 0 | 5.1 | 10.8 | 16.2 | 38 |
| 10 bursts/s × 50 copies | 8 / **0** | 4.3 | 15.0 | **20.0** | 78 |

- **No request waited for a connection**, even in the 50-copy bursts (before: 15 waiting). The
  p99 of ordinary users in that run fell from 107.5 to 20 ms, close to the 5×20 storm.
- **Correctness held**: in every burst exactly one copy was the original and all 201s carried the
  same journal entry; every retry after `Retry-After` was a replay of it; 0 unexpected responses
  and reconciliation found 0 mismatches.
- Across these runs about 61,000 copies were answered 409 and about 5,500 were replays (copies
  that arrived after the original had committed). A 409 costs one short query, not a wait.
- The "off" row moved a little between days (p99 11.9 → 13.7 ms): treat differences of a few ms
  as noise. The 108 → 20 ms change is not.

Two traps found while running this. k6's `http.batch` sends at most 6 requests per host at once
by default (`batchPerHost`), which quietly turned each burst into a polite queue; the script now
raises the limit to `STORM_SIZE`. And in the largest run k6 took about 9 minutes after teardown to
exit, so the per-second rates in that summary are wrong (latencies and counts are not); this k6
delay was not investigated further.
