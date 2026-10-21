# 6. Cached balance column, updated in the posting transaction

- Status: Accepted
- Date: 2026-10-21

## Context

The source of truth for a balance is `SUM(ledger_lines.amount)`. Summing on every transfer gets
slower as history grows, and the transfer needs a value it can check under a lock.

## Decision

- `accounts.balance` caches the sum. It is changed only by `LedgerService.post`, in the same
  transaction as the ledger lines and while holding the account's row lock, so the two can
  never disagree after a commit.
- The "no negative balance" rule is checked twice: in Java (clear 422 error) and by the
  `accounts_balance_non_negative` CHECK constraint (last line of defence).
- `GET /accounts/{id}/balance` reads the cached value. Tests compare it with the derived sum
  after every scenario, including the concurrency tests.

## Consequences

- Balance reads and checks are O(1).
- Any code path that inserted ledger lines without `LedgerService` would desynchronise the cache.
  The reconciliation job (Milestone 6) detects such drift.
- The CHECK constraint duplicates `AccountType.allowsNegativeBalance()`; adding an account type
  needs a migration as well as a code change.
