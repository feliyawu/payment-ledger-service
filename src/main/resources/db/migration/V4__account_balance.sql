-- V4: cached balance on accounts.
-- Source of truth stays SUM(ledger_lines.amount); this column is a cache that LedgerService
-- updates in the same transaction as the ledger lines, while holding the account's row lock.

ALTER TABLE accounts ADD COLUMN balance BIGINT NOT NULL DEFAULT 0;

UPDATE accounts a
   SET balance = s.total
  FROM (SELECT account_id, sum(amount)::BIGINT AS total
          FROM ledger_lines
         GROUP BY account_id) s
 WHERE a.id = s.account_id;

-- Last line of defence: only SYSTEM accounts may go negative (mirrors AccountType).
ALTER TABLE accounts
    ADD CONSTRAINT accounts_balance_non_negative CHECK (type = 'SYSTEM' OR balance >= 0);
