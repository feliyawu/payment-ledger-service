-- V14: API key rotation with a grace period (ADR 0022).
--
-- A rotation moves the current key to previous_key_hash and stores a new key_hash. The previous key
-- keeps working until previous_key_expires_at, so a client can switch without downtime. At most
-- two keys per client are valid at a time; rotating again replaces the previous key.

ALTER TABLE api_clients
    ADD COLUMN previous_key_hash       CHAR(64),
    ADD COLUMN previous_key_expires_at TIMESTAMPTZ,
    -- Both set or both empty.
    ADD CONSTRAINT api_clients_previous_key_check
        CHECK ((previous_key_hash IS NULL) = (previous_key_expires_at IS NULL));

-- Every authenticated request looks a key up in either column.
CREATE UNIQUE INDEX api_clients_previous_key_hash_idx
    ON api_clients (previous_key_hash) WHERE previous_key_hash IS NOT NULL;
