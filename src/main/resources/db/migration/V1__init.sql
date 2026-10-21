-- V1: baseline migration.
-- Intentionally contains no tables. It establishes Flyway's history so every later
-- schema change (accounts, journal entries, ledger lines, ...) is a versioned migration.
-- Rule: never edit a migration after it has been applied; add a new V<N>__*.sql instead.
SELECT 1;
