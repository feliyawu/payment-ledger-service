# 3. Signed amounts on ledger lines

- Status: Accepted
- Date: 2026-10-21

## Context

Each ledger line moves money on one account. Two common models:

1. `direction` column (`DEBIT`/`CREDIT`) plus a positive `amount`. Matches accounting vocabulary,
   but every sum needs `CASE WHEN direction = ... THEN amount ELSE -amount END`, and the meaning of
   debit/credit depends on the account's normal side (asset vs liability).
2. One signed `amount`: positive = money into the account, negative = money out.

## Decision

Use a single signed `BIGINT amount` (minor units, see ADR 0001). Zero is rejected by a CHECK constraint.

## Consequences

- Balance is `SUM(amount)`; "debits equal credits" becomes "`SUM(amount)` of an entry is 0".
- Queries and the database balance check stay simple.
- Debit/credit wording can still be produced in reports (negative = debit to the paying account).
- Every account is read from the same perspective, so asset vs liability semantics are not modelled.
  That is enough for a wallet ledger; a general-ledger product would need option 1.
