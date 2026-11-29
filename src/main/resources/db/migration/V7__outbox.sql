-- V7: transactional outbox (ADR 0010).
-- Events are inserted in the same transaction as the business change, then published to Kafka
-- by a poller. So an event exists if and only if the change committed.

CREATE TABLE outbox_events (
    id             BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_id       UUID         NOT NULL UNIQUE,   -- consumers deduplicate on this
    event_type     VARCHAR(100) NOT NULL,
    aggregate_id   VARCHAR(64)  NOT NULL,          -- Kafka message key: keeps per-key ordering
    payload        TEXT         NOT NULL,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    published_at   TIMESTAMPTZ
);

-- The poller only ever looks at unpublished rows; keep that lookup small and fast.
CREATE INDEX outbox_events_unpublished_idx ON outbox_events (id) WHERE published_at IS NULL;
