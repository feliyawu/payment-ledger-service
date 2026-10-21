-- V3: double-entry ledger.
-- Amounts are signed minor units: positive = money into the account, negative = money out.
-- An account balance is SUM(amount) over its ledger lines.

CREATE TABLE journal_entries (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    description VARCHAR(255) NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE ledger_lines (
    id               BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    journal_entry_id BIGINT      NOT NULL REFERENCES journal_entries (id),
    account_id       BIGINT      NOT NULL REFERENCES accounts (id),
    amount           BIGINT      NOT NULL,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT ledger_lines_amount_nonzero CHECK (amount <> 0)
);

CREATE INDEX ledger_lines_account_id_idx ON ledger_lines (account_id);
CREATE INDEX ledger_lines_journal_entry_id_idx ON ledger_lines (journal_entry_id);

-- Rule: the ledger is append-only. Corrections are new reversing entries.
CREATE FUNCTION reject_ledger_modification() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% is append-only: % is not allowed', TG_TABLE_NAME, TG_OP;
END;
$$;

CREATE TRIGGER journal_entries_append_only
    BEFORE UPDATE OR DELETE ON journal_entries
    FOR EACH ROW EXECUTE FUNCTION reject_ledger_modification();

CREATE TRIGGER journal_entries_no_truncate
    BEFORE TRUNCATE ON journal_entries
    FOR EACH STATEMENT EXECUTE FUNCTION reject_ledger_modification();

CREATE TRIGGER ledger_lines_append_only
    BEFORE UPDATE OR DELETE ON ledger_lines
    FOR EACH ROW EXECUTE FUNCTION reject_ledger_modification();

CREATE TRIGGER ledger_lines_no_truncate
    BEFORE TRUNCATE ON ledger_lines
    FOR EACH STATEMENT EXECUTE FUNCTION reject_ledger_modification();

-- Rule: every journal entry has at least two lines and its amounts sum to zero.
-- Checked at COMMIT (deferred), because the lines of one entry are inserted one by one.
CREATE FUNCTION check_journal_entry_balanced() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
    entry_id   BIGINT;
    line_count INTEGER;
    total      NUMERIC;
BEGIN
    IF TG_TABLE_NAME = 'journal_entries' THEN
        entry_id := NEW.id;
    ELSE
        entry_id := NEW.journal_entry_id;
    END IF;

    SELECT count(*), coalesce(sum(amount), 0)
      INTO line_count, total
      FROM ledger_lines
     WHERE journal_entry_id = entry_id;

    IF line_count < 2 OR total <> 0 THEN
        RAISE EXCEPTION 'journal entry % is unbalanced (lines=%, sum=%)', entry_id, line_count, total;
    END IF;
    RETURN NULL;
END;
$$;

CREATE CONSTRAINT TRIGGER journal_entries_balanced
    AFTER INSERT ON journal_entries
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION check_journal_entry_balanced();

CREATE CONSTRAINT TRIGGER ledger_lines_balanced
    AFTER INSERT ON ledger_lines
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION check_journal_entry_balanced();
