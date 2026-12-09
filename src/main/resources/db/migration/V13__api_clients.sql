-- V13: API key authentication, account ownership, per-client idempotency keys (ADR 0020).

-- Callers of the API. Only the SHA-256 hash of each key is stored: a database leak does not leak
-- usable keys. Keys are 32 random bytes, so a fast hash is enough (unlike human passwords).
CREATE TABLE api_clients (
    id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name       VARCHAR(100) NOT NULL,
    role       VARCHAR(20)  NOT NULL,
    key_hash   CHAR(64)     NOT NULL UNIQUE,   -- SHA-256 hex of the API key
    active     BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now(),

    CONSTRAINT api_clients_role_check CHECK (role IN ('CLIENT', 'ADMIN'))
);

-- Who owns each account. NULL for accounts created before this migration: only ADMIN can use them.
ALTER TABLE accounts ADD COLUMN owner_client_id BIGINT REFERENCES api_clients (id);
CREATE INDEX accounts_owner_client_id_idx ON accounts (owner_client_id);

-- Idempotency keys become per client: two clients may pick the same key without colliding.
-- Existing keys (from before authentication) get client 0, which no real client has.
ALTER TABLE idempotency_keys ADD COLUMN client_id BIGINT NOT NULL DEFAULT 0;
ALTER TABLE idempotency_keys DROP CONSTRAINT idempotency_keys_pkey;
ALTER TABLE idempotency_keys ADD PRIMARY KEY (client_id, idempotency_key);
