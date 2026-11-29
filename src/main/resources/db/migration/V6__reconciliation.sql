-- V6: reconciliation runs (ADR 0009).
-- A run compares every account's cached balance with SUM(ledger_lines.amount), the source of
-- truth. Mismatches are recorded, never auto-corrected: a mismatch means a bug to investigate.

CREATE TABLE reconciliation_runs (
    id               BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    started_at       TIMESTAMPTZ NOT NULL,
    finished_at      TIMESTAMPTZ NOT NULL,
    accounts_checked INTEGER     NOT NULL,
    mismatch_count   INTEGER     NOT NULL
);

CREATE TABLE reconciliation_mismatches (
    id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    run_id          BIGINT NOT NULL REFERENCES reconciliation_runs (id),
    account_id      BIGINT NOT NULL REFERENCES accounts (id),
    cached_balance  BIGINT NOT NULL,
    derived_balance BIGINT NOT NULL
);

CREATE INDEX reconciliation_mismatches_run_id_idx ON reconciliation_mismatches (run_id);
