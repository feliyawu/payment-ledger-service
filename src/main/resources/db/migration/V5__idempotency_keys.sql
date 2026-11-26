-- V5: idempotency keys (ADR 0008).
-- A row is claimed (INSERT ... ON CONFLICT DO NOTHING) in the same transaction as the write it
-- protects, and completed with the response before commit. If the write fails, the transaction
-- rolls back and the key disappears with it, so the client may retry with the same key.

CREATE TABLE idempotency_keys (
    idempotency_key   VARCHAR(255)  PRIMARY KEY,
    request_hash      CHAR(64)      NOT NULL,   -- SHA-256 hex of endpoint + request body
    response_status   INTEGER,
    response_body     TEXT,                     -- TEXT, not JSONB: replay must be byte-identical
    response_location VARCHAR(2048),
    created_at        TIMESTAMPTZ   NOT NULL DEFAULT now()
);
