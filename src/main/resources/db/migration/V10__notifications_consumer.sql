-- V10: Kafka consumer for account notifications (ADR 0017).
-- In a real system the consumer would be its own service with its own database. It lives in this
-- app to keep the project small, so these tables deliberately have NO foreign keys to the ledger:
-- a consumer's data is a projection of events, not part of the ledger.

-- Deduplication memory. Kafka delivers at least once, so the same event can arrive twice.
-- The consumer INSERTs (consumer, event_id) in the same transaction as its side effect;
-- a conflict means "already handled" and the message is skipped.
CREATE TABLE processed_events (
    consumer     VARCHAR(100) NOT NULL,
    event_id     UUID         NOT NULL,
    processed_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    PRIMARY KEY (consumer, event_id)
);

CREATE TABLE account_notifications (
    id               BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    account_id       BIGINT       NOT NULL,
    event_id         UUID         NOT NULL,   -- the Kafka event that produced this notification
    journal_entry_id BIGINT       NOT NULL,
    amount           BIGINT       NOT NULL,   -- minor units; positive = money in, negative = money out
    message          VARCHAR(500) NOT NULL,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- GET /accounts/{id}/notifications reads one account's newest notifications first.
CREATE INDEX account_notifications_account_idx ON account_notifications (account_id, id DESC);
