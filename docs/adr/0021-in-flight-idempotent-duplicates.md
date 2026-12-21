# 21. Answer duplicates of an in-flight request with 409 + Retry-After

- Status: Accepted
- Date: 2026-12-21

## Context

ADR 0008 claims an `Idempotency-Key` with `INSERT ... ON CONFLICT DO NOTHING` in the same
transaction as the write. When a second request with the same key arrives while the first is still
running, PostgreSQL makes its INSERT **wait** on the primary-key index until the first commits, and
then it replays the stored response.

That is correct, but waiting is not free: each waiting copy holds a database connection. The k6
retry-storm scenario (`load/README.md`, "Results: retry storm") sent bursts of 50 identical
requests. The pool of 10 connections ran out (15 requests waiting for one), and the p99 of
ordinary users who were not retrying rose from 12 to 108 ms. Money still moved once.

## Options

1. **Keep waiting** (ADR 0008). Simple; a duplicate gets 201 without retrying. A burst of
   duplicates can starve the connection pool for everyone.
2. **`SET LOCAL lock_timeout`** before the claim (e.g. 50 ms), then map the timeout to 409. Small
   change, but a copy still holds a connection for the timeout, the right value depends on how long
   transfers take, and a timeout aborts the transaction, so it must be rolled back cleanly.
3. **Non-blocking advisory lock per key**: `pg_try_advisory_xact_lock(hash(client, key))` before
   the claim. If another transaction holds it, answer 409 + `Retry-After` at once.

## Decision

Option 3.

- `IdempotencyService.execute` first calls `IdempotencyRecordRepository.tryLockKey`:
  `pg_try_advisory_xact_lock(hashtextextended('<clientId>:<key>', 0))`. It never waits.
- **Not acquired:** another request with this key is still running. Throw
  `IdempotencyRequestInProgressException`, mapped to **409** with title
  "Idempotent request in progress" and **`Retry-After: 1`**. Nothing is claimed or run.
- **Acquired:** continue exactly as in ADR 0008. The lock is transaction-scoped, so it is held until
  the original commits or rolls back, and released automatically even if the app crashes.
- Because the lock is taken before the claim, no uncommitted claim for that key can exist when the
  INSERT runs, so the INSERT no longer waits either.

The same reconciliation pattern (ADR 0009) already uses `pg_try_advisory_xact_lock`.

## Consequences

- A duplicate holds a connection only for one short query, never while the original runs.
  Measured with the same k6 storm (10 bursts/s × 50 copies): requests waiting for a connection
  15 → 0, spread p99 107.5 → 20 ms. Money still moved once in every burst.
- **API contract change.** A duplicate sent while the original is running now gets 409 instead of
  a delayed 201. Clients must retry after `Retry-After`; they then get the original response as a
  replay. A duplicate sent after the original finished still gets the replay directly. Stripe
  answers concurrent same-key requests the same way.
- Two 409s now exist for idempotency. Clients tell them apart by the problem title (and by
  `Retry-After`): "Idempotency key reused" means a different request used the key and must not be
  retried; "Idempotent request in progress" means retry the same request later.
- **Hash collisions:** two different (client, key) pairs can map to the same 64-bit lock id. The
  only effect is a rare 409 for a request that could have run; its retry succeeds. The advisory lock
  id space is shared with the reconciliation lock (a fixed id); a collision there is just as rare
  and just as harmless.
- Tests: `IdempotencyServiceTest` (lock not acquired: no claim, no action),
  `IdempotencyApiIT.duplicateOfARequestStillRunningGets409RetryAfterAtOnce` (holds the lock in a
  second connection; fails on the old code with 201), and
  `parallelDuplicatesTransferExactlyOnceAndNeverWait`.
- Does not fix the root cause of a real retry storm: clients that retry without backoff and
  jitter. That stays a client-side rule (runbook §4).
