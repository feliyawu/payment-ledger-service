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
`DURATION` per scenario (default `1m`). Example: `k6 run -e DURATION=30s load/transfers.js`.

## Reading the result

- Compare `http_req_duration{scenario:spread}` with `{scenario:hotAccount}`: the gap is the cost
  of serializing on one row lock. Sharding a hot account into sub-accounts is the usual fix.
- With the observability profile running, watch `ledger_outbox_pending` in Prometheus during the
  run: it should rise briefly and return to ~0.
