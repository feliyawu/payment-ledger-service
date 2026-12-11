# 10. Transactional outbox for publishing ledger events to Kafka

- Status: Accepted
- Date: 2026-11-29

## Context

Other systems (notifications, analytics, fraud checks) need to know when a transfer completes.
Publishing to Kafka directly from `TransferService` creates a **dual-write** problem: the database
and Kafka cannot share one transaction.

- Send, then commit: if the commit fails, Kafka announced a transfer that never happened.
- Commit, then send: if the app crashes or Kafka is down in between, the transfer happened but
  nobody is told, and nothing will ever retry.

## Decision

- **Outbox table.** `TransferService` inserts a `TransferCompleted` row into `outbox_events` in
  the same transaction as the ledger lines (`OutboxService.record` uses `Propagation.MANDATORY`
  to refuse being called outside a transaction). The event exists if and only if the transfer
  committed.
- **Polling publisher.** `OutboxPublisher` runs every 500 ms: it locks the oldest unpublished rows
  with `FOR UPDATE SKIP LOCKED`, sends each to Kafka, waits for the broker ack, and sets
  `published_at`. `SKIP LOCKED` lets several instances poll without waiting on each other.
- **At-least-once delivery.** If the app dies after Kafka accepted a message but before the commit,
  the row is sent again. Every message carries a unique `eventId` header; consumers deduplicate.
- **Ordering.** The message key is the source account id, so events for one account go to one
  partition and stay in order. The publisher stops a batch at the first failure so a later event
  is never published before an earlier one.
- **Producer settings**: `acks=all`, `enable.idempotence=true`. Topic `ledger.events`, 3 partitions.

Alternatives considered: **CDC** (Debezium reading the PostgreSQL WAL) removes polling latency and
load, but adds Kafka Connect to operate. Worth it at higher volume; polling is simpler to run and
to explain at this scale.

## Consequences

- No lost and no phantom events, at the cost of up to ~0.5 s publish latency.
- Consumers must be idempotent (dedupe on `eventId`).
- Published rows accumulate; a cleanup job (delete rows published more than N days ago) is future work.
- A new `config` package holds infrastructure beans (Kafka topic), next to the layers of ADR 0007.

## Later changes

- More event types use the same outbox: `TransferReversed` (ADR 0015) and `HoldAuthorized`,
  `HoldCaptured`, `HoldVoided`, `HoldExpired` (ADR 0019). Events keep the source account as the
  Kafka key, so one account's events stay in order.
- The first consumer exists: account notifications, idempotent through a `processed_events` table
  (ADR 0017).
