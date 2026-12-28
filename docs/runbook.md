# Runbook

What to do when something goes wrong. Each section: **symptom → check → act → escalate**.
The objectives these protect are in [slo.md](slo.md).

Commands assume the local Docker Compose stack (container names `ledger-app`, `ledger-postgres`,
`ledger-kafka`). On Cloud Run, use the Cloud Run logs and Cloud SQL instead; the queries and
metrics are the same. Every log line carries `[traceId-spanId]`: grep one trace id to see a whole
request.

Start with the Grafana dashboard "Payment Ledger" (`docker compose --profile observability up -d`,
then http://localhost:3000): the top row shows the objectives and how many alerts are firing.
Each alert in `observability/alerts.yml` links to the section below that handles it.

```bash
# Shortcuts used below
metrics() { curl -s localhost:8080/actuator/prometheus | grep -E "$1"; }
psql_ledger() { docker exec -i ledger-postgres psql -U ledger -d ledger "$@"; }
```

## 1. Reconciliation found mismatches (objective 3)

**Symptom.** `ledger_reconciliation_mismatches > 0`, or `POST /reconciliations` returns
`mismatchCount > 0`. This is the most serious alert: a cached balance disagrees with the ledger.

**Check.**
- The response lists each mismatch: `accountId`, `cachedBalance`, `derivedBalance`.
  `GET /reconciliations/{id}` shows a past run.
- Rerun it once: a run during heavy traffic should not report drift (balances are read under the
  same snapshot), so a second mismatch on the same accounts confirms it.
- Look at the latest lines of each account:
  ```sql
  SELECT id, journal_entry_id, amount, balance_after, created_at
    FROM ledger_lines WHERE account_id = :id ORDER BY id DESC LIMIT 20;
  ```
  `balance_after` jumping by a different amount than `amount` points at the first bad write.

**Act.**
1. Stop writes to the affected accounts if you can: deactivate the owning API client
   (`UPDATE api_clients SET active = false WHERE id = (SELECT owner_client_id FROM accounts WHERE id = :id);`).
   There is no API endpoint for this yet.
2. **The ledger lines are the truth** (ADR 0006). Never UPDATE or DELETE them (the database
   refuses anyway, ADR 0004). If money really moved wrongly, correct it with a **reversal**
   (`POST /transfers/{entryId}/reversal`, ADR 0015), not by editing rows.
3. If only the cache is wrong, rebuild it from the lines in one transaction:
   ```sql
   BEGIN;
   SELECT id FROM accounts WHERE id = :id FOR UPDATE;
   UPDATE accounts SET balance = (SELECT coalesce(sum(amount), 0) FROM ledger_lines WHERE account_id = :id)
    WHERE id = :id;
   COMMIT;
   ```
   Then delete the Redis entry (`docker exec ledger-redis redis-cli DEL ledger:balance:<id>`) or
   wait 30 s for it to expire, and rerun reconciliation.
4. Find the code path that wrote the cache without the lines: only `LedgerService` may change it.

**Escalate.** Always. A mismatch is a bug, even when the fix is quick; write it up.

## 2. Outbox backlog does not drain (objective 4)

**Symptom.** `ledger_outbox_pending` stays above 0 for more than a minute and keeps growing.
`ledger_outbox_publish_failures_total` increases.

**Check.**
- Is Kafka up? `docker compose ps kafka`; app logs show `OutboxPublisher` errors with the cause.
- `metrics 'ledger_outbox_(pending|published_total|publish_failures_total)'`

**Act.**
- Transfers keep working: the event is already committed with the transfer (ADR 0010). Nothing is
  lost while Kafka is down.
- Bring Kafka back (`docker compose up -d kafka`). The publisher retries every 500 ms, oldest event
  first, and drains on its own. Watch `ledger_outbox_pending` fall to ~0.
- If one event fails every time while Kafka is healthy, the publisher stops at it to keep order.
  Find it: `SELECT id, event_type, created_at FROM outbox_events WHERE published_at IS NULL ORDER BY id LIMIT 5;`
  and check the error in the logs.

**Escalate** if Kafka is up and the backlog still grows for 15 minutes.

## 3. Messages in the dead letter topic

**Symptom.** `ledger_notifications_dead_lettered_total` increases.

**Check.** Read what landed there:
```bash
docker exec ledger-kafka /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server localhost:9092 --topic ledger.events.DLT --from-beginning \
  --property print.headers=true --timeout-ms 5000
```
The `kafka_dlt-exception-message` header says why it failed.

**Act.**
- Broken message (`InvalidEventException`, missing fields): fix the producer side; the record
  itself cannot be processed.
- Consumer bug or a dependency that was down: fix it, then replay the records to `ledger.events`.
  Replaying is safe: the consumer claims each event id in `processed_events` (ADR 0017), so a
  record that was already handled is skipped.
- The ledger itself is never affected: notifications are downstream of committed transfers.

**Escalate** if more than a handful arrive in an hour.

## 4. 5xx errors rise, or requests time out (objective 1)

**Symptom.** The availability SLI drops; clients see 500 or time-outs.

**Check.**
- Logs: `docker logs ledger-app --since 10m | grep -E "ERROR|Exception"`; take a trace id and grep it.
- Database connections: `metrics 'hikaricp_connections_(active|pending|max)'`.
  `pending > 0` for long means every connection is busy: slow queries or a lock queue.
- Traces (when sampling is on): open a slow request in Jaeger. The `connection` span covers the
  whole time the request held a connection; the **pool wait is the time until its `acquired`
  event**, so a late `acquired` means the pool was exhausted. A long `query` span on
  `... for no key update` means it waited for an account lock; otherwise the slow statement is the
  long `query` span (its SQL is in `jdbc.query[0]`).
- Long-running queries and lock waits:
  ```sql
  SELECT pid, now() - query_start AS running, wait_event_type, state, left(query, 80)
    FROM pg_stat_activity WHERE datname = 'ledger' AND state <> 'idle' ORDER BY running DESC;
  ```

**Act.**
- Database down: restore it first; the app reconnects on its own.
- One query holding locks for long: `SELECT pg_cancel_backend(<pid>);` and find where it came from.
- **Retry storm**: many `409` responses on `/transfers` with title "Idempotent request in progress",
  plus a rise in `ledger_idempotency_replays_total`. Clients are retrying the same request in bursts.
  Since ADR 0021 the copies are turned away at once and no longer hold connections, so latency for
  other users should stay normal (see "Results: retry storm" in `load/README.md`). If
  `hikaricp_connections_pending` still rises, look for another cause. Ask the client to honour
  `Retry-After` and back off with jitter; if one client ignores it, deactivate its key until it does.
- After a deploy: roll back to the previous revision, then investigate.

**Escalate** when the error budget burns fast: more than 2% of it in one hour.

## 5. Latency rises on one account (hot account)

**Symptom.** p99 of `POST /transfers` rises while p50 stays low; one account appears in most of
the slow requests.

**Check.** This is row-lock queueing (ADR 0005): every transfer from that account waits for the
previous one. `load/README.md` shows the pattern: at 500 transfers/s to one account, p99 was 26×
the median.

**Act.**
- Short term: nothing is wrong with correctness; the queue drains when the burst ends.
- If it is permanent (a merchant or a settlement account), split it into several sub-accounts and
  spread transfers over them, then sweep to the main account periodically.

**Escalate** if the latency objective (99% ≤ 300 ms) is at risk.

## 6. Spike in 401 or 403

**Symptom.** `ledger_auth_failures_total` jumps, or many 401/403 in the request metrics.

**Check.**
- 401 = unknown, missing or deactivated key. 403 = valid key, not allowed (ADR 0020).
- One client after a key rotation: they are using the old key.
- Many different sources: someone is guessing keys.

**Act.**
- Rotation: the old key works until `previousKeyValidUntil` (`GET /admin/clients/{id}`). If it has
  expired, give the client its current key again or rotate once more (ADR 0022).
- Guessing: keys are 256-bit random values and only their SHA-256 hash is stored, so guessing does
  not work; block the source at the edge (Cloud Run ingress / load balancer) if it costs capacity.
- A leaked key: rotate with `{"previousKeyValidFor":"PT0S"}` so the old key stops at once
  (`POST /admin/clients/{id}/key-rotation`), or `POST /admin/clients/{id}/deactivation` to lock the
  client out completely.

## 7. The app does not start, or every call is 401

**Check the startup log** (`docker logs ledger-app | head -50`):

| Message | Cause | Fix |
|---|---|---|
| `bootstrap-admin-key must be at least 32` | `LEDGER_ADMIN_API_KEY` is set but too short | Generate one: `openssl rand -base64 32` |
| `No bootstrap admin key configured` (warning) | `LEDGER_ADMIN_API_KEY` is empty: the app starts, but with no clients yet every call is 401 | Set it in `.env` (local) or Secret Manager (Cloud Run), restart |
| Flyway error | A migration failed or was edited after it ran | Never edit an applied migration; add a new one |
| Connection refused to Postgres / Kafka | Dependency not up | `docker compose ps`; start it, wait for `healthy` |

## 8. A client gets 429 Too Many Requests

**Symptom.** A client reports `429`, or `ledger_rate_limit_rejected_total` rises.

**Check.**
- `metrics 'ledger_rate_limit'`: rejections, and `ledger_rate_limit_unavailable_total` (Redis was
  unreachable, so requests were let through without a limit).
- Which client: the first 429 of each client per minute logs
  `Client {id} exceeded its rate limit`; the counters in Redis are
  `docker exec ledger-redis redis-cli --scan --pattern 'ledger:ratelimit:*'` (key =
  `clientId:minute`).
- The limit is per CLIENT key per clock minute (default 600, `RATE_LIMIT_PER_MINUTE`). ADMIN keys
  are never limited (ADR 0023).

**Act.**
- A retry loop without backoff: ask the client to honour `Retry-After` and `RateLimit-Remaining`.
  A 429 never ran the request, so retrying with the same `Idempotency-Key` is safe.
- A leaked or abused key: deactivate the client (section 6).
- Real traffic above the limit: raise `RATE_LIMIT_PER_MINUTE` and restart. It applies to every
  client.
- `unavailable` rising: Redis is down; fix Redis (`docker compose ps`). The ledger keeps working.
