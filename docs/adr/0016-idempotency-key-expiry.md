# 16. Idempotency keys expire after a retention window

- Status: Accepted
- Date: 2026-12-09

## Context

ADR 0008 stores one row per `Idempotency-Key` and never deletes it, so `idempotency_keys` grows by
one row for every write request. Keys only matter while a client might still retry the same
request, which happens within minutes or hours, not months.

Deleting a key has a cost. After deletion the server no longer knows the key, so a retry that
arrives late is treated as a new request and **moves money again**. The retention window must be
longer than any client keeps retrying.

## Decision

- A scheduled `IdempotencyCleanupJob` deletes keys whose `created_at` is older than
  `ledger.idempotency.retention` (default **24 h**, the same as Stripe's documented window).
  It runs hourly (`ledger.idempotency.cleanup-cron`, "-" disables it).
- It deletes in **batches** (`cleanup-batch-size`, default 1000), with each batch in its own short
  transaction, using `DELETE ... WHERE key IN (SELECT ... ORDER BY created_at LIMIT n FOR UPDATE
  SKIP LOCKED)`. One huge DELETE would hold many row locks and bloat WAL in one go. `SKIP LOCKED`
  lets several app instances run the job together without blocking each other.
- Migration V9 adds an index on `created_at` so each batch is an index range scan.
- **Race with a live request:** a request can see that its key exists (`insertIfAbsent` returns
  0), and the job can delete that row before the request's `findById`. `IdempotencyService` then
  treats the key as new and claims it again. Without this, the request would fail with a 500.
- The metric `ledger.idempotency.keys.expired` counts deleted keys.

Alternatives considered:

1. **Never expire.** Simplest and safest for late retries, but storage grows forever.
2. **Check expiry when the key is read** (ignore rows older than retention even if not yet deleted).
   This gives an exact window instead of "24 h plus up to one job interval". It adds a second
   expiry rule to keep in sync with the job for little gain, so the job stays the only rule.
3. **Partition the table by day and drop old partitions.** Cheapest deletes at very high volume,
   but too much machinery for this project.

## Consequences

- Retention is **at least** 24 h and at most 24 h plus one job interval (hourly), because a key is
  removed only when the job runs.
- A retry after expiry runs again. `IdempotencyCleanupIT` shows this on purpose. Clients must not
  retry a request for longer than the retention window.
- Deleting from `idempotency_keys` does not break the append-only rule. That rule covers ledger
  lines and journal entries, which are money records. Idempotency keys are request bookkeeping.
