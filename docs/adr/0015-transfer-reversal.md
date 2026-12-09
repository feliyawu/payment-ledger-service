# 15. Transfer reversal (refund) as a new reversing entry

- Status: Accepted
- Date: 2026-12-04

## Context

A transfer sometimes has to be undone: a refund, or a transfer sent by mistake. The ledger is
append-only (ADR 0004), so the original journal entry and its lines can never be changed or
deleted. The undo itself moves money, so it needs every rule a transfer has: locking, balance
checks, idempotency, an event. On top of that, a transfer must not be refunded twice.

## Decision

- **`POST /transfers/{entryId}/reversal`**, `Idempotency-Key` required, optional body
  `{"description": "..."}`. It posts a **new** journal entry whose lines mirror the original with
  flipped signs, through `LedgerService.post` (the only writer of ledger lines). The new entry
  stores `reverses_entry_id`; the original row is untouched.
- **At most one reversal per entry**, enforced in two layers:
  1. `TransferService.reverse` locks the original entry row (`SELECT ... FOR UPDATE`; no UPDATE is
     issued, so the append-only trigger does not fire), then checks whether a reversal exists.
     Concurrent reversals of the same entry run one after the other, and every loser gets a clean
     **409**.
  2. `UNIQUE (reverses_entry_id)` in the database (V8) is the final guard if code ever bypasses
     step 1. A violation is mapped to the same 409.

  Why the row lock and not only the UNIQUE index: without it, the second request waits on the
  account locks, then fails the *balance check* (the money is already back) with a misleading
  422 before it ever reaches the INSERT that would give 409.
- **Lock order**: the entry first, then accounts in ascending id order (ADR 0005). Transfers never
  lock entries and nobody waits for an entry while holding an account, so no lock cycle exists.
- **Reversing a reversal is rejected (422).** Re-doing a payment is simply a new transfer; this
  keeps the history one level deep and easy to read.
- **Full reversal only. No negative balances.** If the receiver already spent the money, the
  reversal fails with the existing 422 "Insufficient funds". Real systems sometimes let the balance
  go negative and recover the debt later; that would break the domain rule that customer
  balances never go below zero, so it is out of scope, as are partial refunds.
- **Idempotency fingerprint includes the entry id** (`POST /transfers/12/reversal`), so one key
  reused for a different transfer returns 409 instead of replaying the wrong refund. A missing
  body and `{}` are normalised to the same request.
- **`TransferReversed` outbox event**, keyed by the original transfer's source account: the same
  Kafka key as its `TransferCompleted`, so consumers see the two in order.

## Consequences

- Balances, reconciliation and the cache need no change: a reversal is an ordinary posting.
- `journal_entries` has a nullable `reverses_entry_id`. The database does not check that the
  reversal's lines really mirror the original; `TransferService` builds them from the original's
  lines and tests cover it.
- There is still no `GET /transfers/{id}`, so the 201 response carries no `Location` header.
