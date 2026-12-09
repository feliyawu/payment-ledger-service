-- V11: account statements (ADR 0018).
-- Every ledger line stores the account balance right after it ("balance_after"), like a bank
-- statement. LedgerService computes it while holding the account's row lock, so it is exact.
-- It makes the statement and "balance as of <time>" a single index lookup instead of a SUM over
-- all of the account's history.

ALTER TABLE ledger_lines ADD COLUMN balance_after BIGINT;

-- Backfill existing lines with a running total per account, in insertion (id) order.
-- ledger_lines is append-only (V3 trigger). This one-off backfill is the only exception: the
-- trigger is switched off for this statement only and switched back on in the same transaction,
-- so no other session can ever see the table without it.
ALTER TABLE ledger_lines DISABLE TRIGGER ledger_lines_append_only;

UPDATE ledger_lines l
   SET balance_after = s.running
  FROM (SELECT id,
               sum(amount) OVER (PARTITION BY account_id ORDER BY id)::BIGINT AS running
          FROM ledger_lines) s
 WHERE l.id = s.id;

ALTER TABLE ledger_lines ENABLE TRIGGER ledger_lines_append_only;

ALTER TABLE ledger_lines ALTER COLUMN balance_after SET NOT NULL;

-- Statement: newest lines of one account first, paged by line id (keyset pagination).
-- It also serves every "WHERE account_id = ?" query, so the old single-column index can go.
DROP INDEX ledger_lines_account_id_idx;
CREATE INDEX ledger_lines_account_id_id_idx ON ledger_lines (account_id, id DESC);

-- Balance as of a point in time: the newest line of the account at or before that time.
CREATE INDEX ledger_lines_account_id_created_at_idx ON ledger_lines (account_id, created_at DESC, id DESC);
