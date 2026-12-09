# 18. Account statement with stored running balance and cursor pagination

- Status: Accepted
- Date: 2026-12-09

## Context

Clients need what a bank statement shows: each movement on an account, newest first, with the
balance after it. They also need "what was the balance on date X?" (month-end reports, disputes).
Until now the API only exposed the current balance.

Two questions:

1. **Where does "balance after this line" come from?** Computing it on read means summing every
   older line of the account for each page: `SUM(amount) OVER (ORDER BY id)` over the account's whole
   history. That cost grows forever.
2. **How to page?** `LIMIT/OFFSET` makes page 1,000 read and throw away 50,000 rows, and if new
   lines arrive between two requests the client sees duplicates or misses rows.

## Decision

- **Store `balance_after` on each ledger line** (V11). `LedgerService.post` computes it while it
  holds the row lock of every account in the entry, so no other posting can interleave and the
  running balance is exact. An account that appears twice in one entry gets two running values.
- **Backfill** existing lines with a window function in the migration. Ledger lines are append-only
  (V3 trigger), so the migration disables `ledger_lines_append_only` for this one UPDATE and enables
  it again in the same transaction. No other session ever sees the table without the trigger. This
  is the only place in the codebase that updates ledger lines, and it is a schema migration, not
  application code.
- **Keyset (cursor) pagination:** `GET /accounts/{id}/statement?limit=50&cursor=...` runs
  `WHERE account_id = ? AND id < :cursor ORDER BY id DESC LIMIT limit+1`. The extra row tells us
  whether a next page exists. The cursor is **opaque** (Base64 of `v1:<lineId>`), so its contents can
  change later without breaking clients. A tampered cursor returns 400.
- **Balance as of a time:** `GET /accounts/{id}/balance?asOf=<instant>` returns the `balance_after`
  of the account's newest line with `created_at <= asOf`, or 0 if there is none. It bypasses the
  Redis cache, which holds only current balances.
- Indexes: `(account_id, id DESC)` replaces `(account_id)` for the statement and every other
  per-account query. `(account_id, created_at DESC, id DESC)` serves `asOf`.

## Consequences

- A statement page and an `asOf` lookup are each one index range scan, whatever the account's age.
- One extra `BIGINT` per ledger line.
- `balance_after` is only correct because every posting goes through `LedgerService` with the
  account locked. That rule (CLAUDE.md) now protects one more invariant. `StatementIT` checks it
  with 50 parallel transfers: the sequence of `balance_after` values has no gaps.
- `asOf` relies on `created_at` growing with `id` per account. That holds because `created_at` is
  set after the account lock is taken. With several app instances it also depends on their clocks
  being in sync (NTP), which is normal for servers.
- A line inserted directly with SQL (outside `LedgerService`) must provide `balance_after`, so the
  trigger tests in `LedgerDatabaseIT` pass a dummy value.
