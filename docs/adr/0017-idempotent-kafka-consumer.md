# 17. Idempotent Kafka consumer for account notifications

- Status: Accepted
- Date: 2026-12-09

## Context

ADR 0010 publishes `TransferCompleted` (and now `TransferReversed`) events to `ledger.events`
with **at-least-once** delivery: the same event can arrive more than once, and every message
carries a unique `eventId` header for deduplication. Until now nothing in the project consumed
these events, so the "consumers must be idempotent" half of the pattern was never shown.

A consumer can receive duplicates for two reasons:

1. **Producer side:** the outbox publisher crashed after Kafka accepted a message but before it
   marked the row published, so it sends the message again.
2. **Consumer side:** the consumer finished its work but crashed before committing its Kafka
   offset, so after a restart Kafka delivers the same record again.

## Decision

- **Consumer:** `TransferNotificationConsumer` (`@KafkaListener`, group `ledger-notifications`)
  reads `ledger.events` and builds per-account notifications ("Sent 300 to account 7",
  "Refund of transfer 42: received 300"). They are readable at `GET /accounts/{id}/notifications`.
- **Deduplication in the same DB transaction.** `NotificationService.handle` first runs
  `INSERT INTO processed_events (consumer, event_id) ... ON CONFLICT DO NOTHING`. A result of 0 means
  the event is a duplicate, so it is skipped. Otherwise it inserts the notifications. The claim and
  the notifications commit **together**, so they are either both done or both undone.
- **Offset after commit.** `spring.kafka.listener.ack-mode: record`. Spring commits the offset after
  the listener returns, which is after the DB commit. A crash in between leads to a redelivery,
  which the claim turns into a no-op. The order is DB first, offset second. The reverse order would
  lose events: the offset says "done" while the DB rolled back.
- **Errors** (`KafkaConsumerConfig`, a `DefaultErrorHandler`):
  - `InvalidEventException` (missing or invalid headers, payload not valid JSON for its type):
    retrying cannot help, so the record goes **straight to the dead letter topic**
    `ledger.events.DLT`.
  - Any other exception (e.g. database briefly unavailable): retry the same record, 3 attempts in
    total 1 s apart, then send it to the DLT.
  - The DLT keeps the original key, headers and partition number, so it has the same 3 partitions
    as the source topic.
- **Unknown event types** are claimed and skipped, so a newer producer that adds event types does
  not break this consumer.
- **No foreign keys** from `processed_events` or `account_notifications` to the ledger tables.
  In production this consumer would be a separate service with its own database. It lives in this
  app only to keep the project small. Its tables are a projection of events, not part of the ledger.
- A new `messaging` package holds Kafka entry points (inbound, like `controller` for HTTP), next to
  the layers of ADR 0007.
- Metrics: `ledger.notifications.events{result=processed|duplicate|skipped}` and
  `ledger.notifications.dead.lettered`.

Alternatives considered:

1. **Kafka exactly-once (transactions).** This only covers read-from-Kafka, write-to-Kafka. The side
   effect here is a PostgreSQL write, which Kafka transactions cannot include. A dedup table in the
   same DB transaction is the standard answer.
2. **Natural idempotency** (e.g. `UNIQUE (event_id, account_id)` on notifications). This works for
   this one table, but a dedup table works for any side effect, including ones without a natural key.
3. **Commit the offset before processing (at-most-once).** No duplicates, but a crash loses the
   event. That is not acceptable for money-related notifications.

## Consequences

- Each event produces notifications exactly once, even with duplicate deliveries.
  `NotificationConsumerIT` shows this by sending the same `eventId` twice.
- Notifications are **eventually consistent**: they appear shortly after the transfer (outbox poll
  every 0.5 s, plus consumer lag), not within the same HTTP request.
- One broken record no longer blocks its partition. It is parked in the DLT for a human to inspect
  or replay. Nothing replays the DLT automatically yet.
- `processed_events` grows by one row per event. It can be pruned like idempotency keys (ADR 0016)
  once events older than Kafka's retention can no longer be redelivered. That cleanup is future work.
- While a record is being retried, later records on the same partition wait. This is the price of
  keeping per-account order.
