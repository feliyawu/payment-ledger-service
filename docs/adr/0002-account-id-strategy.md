# 2. Use database-generated BIGINT ids for accounts

- Status: Accepted
- Date: 2026-10-21

## Context

Accounts need a primary key. Transfers (Milestone 4) will lock several accounts, and CLAUDE.md
requires locking them in ascending id order to avoid deadlocks, so ids must have a stable total order.
Options considered: `BIGINT GENERATED ALWAYS AS IDENTITY`, random UUID (v4), time-ordered UUID (v7).

## Decision

Use `BIGINT GENERATED ALWAYS AS IDENTITY`.

## Consequences

- Small (8 bytes), sequential inserts keep the B-tree index compact, and ordering is trivial.
- `GENERATED ALWAYS` prevents clients or code from inserting their own ids.
- Ids are guessable (1, 2, 3, ...). Acceptable here because the API has no authentication or
  multi-tenancy. If that changes, add a separate public UUID column instead of changing the key.
- JPA uses `GenerationType.IDENTITY`, which disables JDBC insert batching for accounts. Account
  creation is low volume, so this does not matter.
