# 4. Enforce ledger integrity in the database, not only in Java

- Status: Accepted
- Date: 2026-10-21

## Context

Two rules must never break: ledger rows are append-only, and every journal entry balances
(at least two lines, amounts sum to zero). The service validates both, but code has bugs, and
people can run SQL by hand or from scripts that bypass the service.

## Decision

Enforce both rules again in PostgreSQL (migration `V3__create_ledger.sql`):

- `BEFORE UPDATE OR DELETE` row triggers and `BEFORE TRUNCATE` statement triggers on
  `journal_entries` and `ledger_lines` raise an error.
- A `DEFERRABLE INITIALLY DEFERRED` constraint trigger checks each entry at **commit** time.
  It must be deferred because the lines of one entry are inserted one statement at a time;
  checking after each insert would reject every entry after its first line.
- The trigger sums as `NUMERIC`, so it cannot overflow the way `long` arithmetic can.
- Entities are also marked Hibernate `@Immutable`, so the ORM never generates UPDATEs.

## Consequences

- An unbalanced or modified ledger is impossible, whatever the client.
- The balance check runs once per inserted line at commit (O(lines²) per entry). Entries have a
  handful of lines, so this is negligible; revisit if bulk imports appear.
- Test data cannot be cleaned with DELETE/TRUNCATE; tests create fresh accounts instead.
- A superuser can still drop the triggers. That is an operational control (permissions, audit),
  out of scope here.

## Later changes

- ADR 0018 added `ledger_lines.balance_after`. Its migration (V11) backfills existing rows with the
  one and only UPDATE ever run on ledger lines. It disables the append-only trigger for that single
  statement and re-enables it in the same migration transaction, so no other session ever sees the
  table unprotected.
