-- V8: transfer reversals (ADR 0015).
-- A reversal is a NEW journal entry whose lines mirror the original with flipped signs.
-- The original is never changed; the link lives on the new row only.
-- (ADD COLUMN is DDL, not a row UPDATE, so the append-only triggers from V3 do not fire.)

ALTER TABLE journal_entries
    ADD COLUMN reverses_entry_id BIGINT REFERENCES journal_entries (id);

-- An entry can be reversed at most once. This is the last line of defence against a double
-- refund: even if two requests slip past the Java checks, the second INSERT fails here.
-- (NULLs are not equal to each other, so ordinary entries are unaffected.)
ALTER TABLE journal_entries
    ADD CONSTRAINT journal_entries_reverses_entry_id_key UNIQUE (reverses_entry_id);

ALTER TABLE journal_entries
    ADD CONSTRAINT journal_entries_no_self_reversal CHECK (reverses_entry_id <> id);
