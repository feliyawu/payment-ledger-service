# 9. Parallel reconciliation of cached balances

- Status: Accepted
- Date: 2026-11-29

## Context

`accounts.balance` is a cache of `SUM(ledger_lines.amount)` (ADR 0006). `LedgerService` keeps
them in step inside one transaction, but a bug, a bad migration or a manual SQL edit could make
them drift. Ledger lines are append-only, so the cache is the only thing that can be wrong.
Real ledgers run reconciliation jobs to detect this before a customer does.

## Decision

- **Compare, don't fix.** A run records every account where cache != sum of lines, in
  `reconciliation_runs` / `reconciliation_mismatches`, and logs an error. It never rewrites
  balances: a mismatch is a bug to investigate, and silently "fixing" it would hide the bug.
- **One SQL statement per chunk** returns cached and derived balance side by side. A single
  statement sees one consistent snapshot, so a transfer committing during the scan is either
  fully visible (balance and lines) or not at all. Two separate queries could report false
  mismatches.
- **Parallel by id range.** Accounts are split into chunks of `ledger.reconciliation.chunk-size`
  ids (default 1000), scanned by `ledger.reconciliation.parallelism` threads (default 4), each with
  its own connection. Only mismatches are kept in memory.
- **One run at a time, across instances**: `pg_try_advisory_xact_lock`. If it is taken, the API
  returns 409 and the scheduled job skips. The lock is released at commit or rollback, so a crash
  can never leave it stuck (unlike a "RUNNING" status row).
- Triggers: nightly `@Scheduled` cron (`ledger.reconciliation.cron`, default 02:00, `-` disables)
  and `POST /reconciliations` (idempotent like every write endpoint). `GET /reconciliations/{id}`
  returns a stored run.

## Consequences

- Drift is detected and recorded with both values, which makes investigation possible.
- Without snapshot isolation across chunks, the run is not a point-in-time view of the whole
  ledger; each account is still checked consistently, which is what matters here.
- The connection pool must exceed `parallelism + 1` (the coordinating transaction holds one).
- Alerting is only a log line for now; Milestone 9 (observability) should turn it into a metric.
