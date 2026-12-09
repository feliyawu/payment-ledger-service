-- V9: idempotency key expiry (ADR 0016).
-- The cleanup job deletes keys older than the retention window:
--   WHERE created_at < :cutoff ORDER BY created_at LIMIT :batch
-- Without this index every run would scan the whole table.
-- (Plain CREATE INDEX locks writes on this table for a moment. Fine at this size; a large
-- production table would use CREATE INDEX CONCURRENTLY in a non-transactional migration.)

CREATE INDEX idempotency_keys_created_at_idx ON idempotency_keys (created_at);
