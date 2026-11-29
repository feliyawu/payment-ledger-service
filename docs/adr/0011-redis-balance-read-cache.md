# 11. Redis as a read-only cache for balance queries

- Status: Accepted
- Date: 2026-11-29

## Context

`GET /accounts/{id}/balance` is the most frequent read. CLAUDE.md allows a cached balance only if
it is updated in the same DB transaction as the ledger lines. `accounts.balance` (ADR 0006) already
satisfies that. Redis cannot join a PostgreSQL transaction, so it can never be that kind of cache.

## Decision

- Redis is a **read cache for display only**. `LedgerService.post` (transfers, balance checks)
  never reads it; the authoritative check stays on PostgreSQL under a row lock (ADR 0005).
- **Cache-aside**: `balanceOf` reads Redis; on a miss it reads PostgreSQL and stores the result
  with a TTL (`ledger.balance-cache.ttl`, default 30 s). Key `ledger:balance:{accountId}`.
- **Evict after commit.** `post` registers a `TransactionSynchronization.afterCommit` that deletes
  the affected keys. Evicting before commit would let a concurrent reader load the old balance and
  put it straight back.
- **Fail open.** Any Redis error is logged and treated as a miss: Redis down makes reads slower,
  never wrong and never failing. Client timeout 500 ms.
- `ledger.balance-cache.enabled=false` turns it off entirely.

## Consequences

- A remaining race: a reader that loaded the old balance from PostgreSQL just *before* the commit
  can write it to Redis just *after* the eviction. The stale value then lives until the TTL. This is
  why the TTL is short and why the cache is display-only. (A "delayed double delete" or versioned
  values would narrow the window; not worth the complexity here.)
- Balance reads may lag a committed transfer by at most the TTL; money movement is unaffected.
- One more piece of infrastructure (Redis in Compose and Testcontainers).
