# 19. Holds (authorize → capture / void) as ledger movements into a per-payer HOLD account

- Status: Accepted
- Date: 2026-12-09

## Context

Many payments are two-step. A hotel reserves 1,000 at check-in and charges 800 at check-out; a
card payment is authorized first and captured later. Between the two steps the money must not be
spendable by the payer, but it must not belong to the payee yet either. If the payee never
captures, the reservation must end by itself.

## Decision

- **A hold moves money through the ledger** into a HOLD sub-account of the payer. Every step is an
  ordinary balanced journal entry posted by `LedgerService`:

  | Step | Lines |
  |---|---|
  | authorize A | payer −A, payerHOLD +A |
  | capture C ≤ A | payerHOLD −A, payee +C, payer +(A−C) (only if A > C) |
  | void / expire | payerHOLD −A, payer +A |

  The payer's account balance is therefore the **available** balance. Its HOLD sub-account holds
  the reserved total, and the two together are what the payer owns. Reconciliation, statements
  and `balance_after` cover holds without any extra code.
- **New account type `HOLD`**: never negative, never created through the API (400), created by
  `HoldService` on a payer's first hold and linked through `hold_accounts`. Transfers and
  reversals refuse HOLD accounts (422), so only the holds API can move that money.
- **One HOLD account per payer, not one shared account.** `LedgerService` row-locks every account
  in an entry. A shared HOLD account would be locked by every authorize, capture and void in the
  system, so they would all run one after another (a "hot account"). Per payer, a hold only waits
  for that payer's own activity, which it locks anyway.
- **State in a `holds` row:** `AUTHORIZED → CAPTURED | VOIDED | EXPIRED`. Capture, void and expiry
  first take `SELECT ... FOR UPDATE` on the hold row, then check the status. Of two concurrent
  requests one wins; the other waits, sees the final status and returns 409. CHECK constraints keep
  the row consistent (`captured_amount` only when CAPTURED, a settle entry exactly when settled).
- **Lock order:** the hold row (or, for authorize, the payer account) first, then the accounts in
  ascending id order inside `LedgerService.post`. The payer's HOLD account is always created after
  the payer, so its id is higher and authorize's early payer lock keeps the ascending order. Nothing
  locks an account first and a hold second, so this cannot deadlock.
- **Lazy creation is race-free** because authorize locks the payer before it looks for or creates
  the HOLD account. 100 parallel first holds produce exactly one.
- **Expiry:** default 7 days (`ledger.holds.default-expiry`), or 60 s to 30 days per request.
  `HoldExpiryJob` runs every minute. It lists due holds without locking, then expires each one in
  **its own transaction**, re-checking the status under the hold lock. Expiring many holds in one
  transaction would lock accounts of different holds out of ascending order. A capture after the
  deadline is refused (409) even if the job has not run yet.
- Writes need an `Idempotency-Key` like every write endpoint. Outbox events: `HoldAuthorized`,
  `HoldCaptured`, `HoldVoided`, `HoldExpired`, keyed by the payer. The notification consumer
  (ADR 0017) skips them as unknown types.

Alternatives considered:

1. **A `held_amount` column on accounts** (available = balance − held). Simpler, but reserved money
   would live outside the ledger. Reconciliation could not check it, and a bug could reserve money
   that does not exist without any journal entry showing it.
2. **One HOLD account per currency.** Fewer accounts, but it is the hot spot described above.
3. **Several partial captures per hold.** Real card networks allow it. One capture (with automatic
   release of the rest) covers the hotel and shop cases and keeps the state machine small.

## Consequences

- Every cent of a hold is visible in the ledger, and `consistentBalance` checks pass for the HOLD
  account too.
- The `GET /accounts/{id}/balance` of a payer shows the available balance. The reserved amount is
  on the payer's HOLD account and on each `GET /holds/{id}`.
- A refund after capture is a new transfer from the payee. Capture entries cannot be reversed,
  because a reversal would refill the HOLD account of a hold that is already settled.
- Two more scheduled tasks run per minute per instance. Expiry is safe to run on several instances:
  the per-hold lock and status check make a second expiry a no-op.
- **Lesson from building this:** the first version of the HOLD guard in `TransferService` used
  `accountRepository.findAllById(...)`. That loaded the accounts, unlocked, into Hibernate's
  persistence context. `LedgerService` then ran `SELECT ... FOR UPDATE`, and the database row was
  locked, but Hibernate returned the **already-loaded object with its old balance**. Parallel
  transfers overspent, and the cached balance drifted from the ledger. `TransferConcurrencyIT` and
  reconciliation caught it at once. The guard now queries ids only (`findHoldAccountIds`). Rule:
  never load an `Account` entity in a transaction before `LedgerService` locks it.
