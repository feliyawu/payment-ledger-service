-- V2: accounts. Balance is intentionally absent; it is derived from ledger lines (Milestone 3+).
CREATE TABLE accounts (
    id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name       VARCHAR(100) NOT NULL,
    type       VARCHAR(20)  NOT NULL,
    currency   CHAR(3)      NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now(),

    CONSTRAINT accounts_type_check     CHECK (type IN ('CUSTOMER', 'SYSTEM')),
    CONSTRAINT accounts_currency_check CHECK (currency ~ '^[A-Z]{3}$')
);
