-- V12: holds, i.e. authorize -> capture / void (ADR 0019).
-- A hold reserves money by moving it, through the ledger, from the payer's account into the
-- payer's own HOLD sub-account. Capture moves it on to the payee (any rest back to the payer);
-- void or expiry moves it all back. Every step is an ordinary balanced journal entry.

-- New account type. HOLD accounts are created by the service, never through the API, and like
-- CUSTOMER accounts they can never go negative (accounts_balance_non_negative from V4 already
-- allows only SYSTEM to be negative).
ALTER TABLE accounts DROP CONSTRAINT accounts_type_check;
ALTER TABLE accounts ADD CONSTRAINT accounts_type_check CHECK (type IN ('CUSTOMER', 'SYSTEM', 'HOLD'));

-- One HOLD sub-account per payer account, created on its first hold. Per payer rather than one
-- shared account: a shared one would be row-locked by every hold in the system (a hot spot).
CREATE TABLE hold_accounts (
    account_id      BIGINT PRIMARY KEY REFERENCES accounts (id),
    hold_account_id BIGINT NOT NULL UNIQUE REFERENCES accounts (id)
);

CREATE TABLE holds (
    id                 BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    from_account_id    BIGINT       NOT NULL REFERENCES accounts (id),
    to_account_id      BIGINT       NOT NULL REFERENCES accounts (id),
    hold_account_id    BIGINT       NOT NULL REFERENCES accounts (id),
    amount             BIGINT       NOT NULL,
    captured_amount    BIGINT,
    status             VARCHAR(20)  NOT NULL,
    description        VARCHAR(255) NOT NULL,
    expires_at         TIMESTAMPTZ  NOT NULL,
    authorize_entry_id BIGINT       NOT NULL REFERENCES journal_entries (id),
    settle_entry_id    BIGINT       REFERENCES journal_entries (id),   -- capture, void or expiry entry
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT now(),
    settled_at         TIMESTAMPTZ,

    CONSTRAINT holds_amount_positive CHECK (amount > 0),
    CONSTRAINT holds_status_check CHECK (status IN ('AUTHORIZED', 'CAPTURED', 'VOIDED', 'EXPIRED')),
    CONSTRAINT holds_distinct_accounts CHECK (from_account_id <> to_account_id),
    -- Captured amount exists exactly when captured, and never exceeds the hold.
    CONSTRAINT holds_captured_amount CHECK (
        (status = 'CAPTURED' AND captured_amount > 0 AND captured_amount <= amount)
        OR (status <> 'CAPTURED' AND captured_amount IS NULL)),
    -- A settled hold has its settling entry; an open one does not.
    CONSTRAINT holds_settlement CHECK (
        (status = 'AUTHORIZED' AND settle_entry_id IS NULL AND settled_at IS NULL)
        OR (status <> 'AUTHORIZED' AND settle_entry_id IS NOT NULL AND settled_at IS NOT NULL))
);

-- The expiry job looks only at open holds, oldest deadline first.
CREATE INDEX holds_open_expiry_idx ON holds (expires_at) WHERE status = 'AUTHORIZED';
