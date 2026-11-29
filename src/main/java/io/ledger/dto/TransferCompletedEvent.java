package io.ledger.dto;

import java.time.Instant;

/** Payload of the {@code TransferCompleted} event published to Kafka via the outbox. */
public record TransferCompletedEvent(
        Long journalEntryId,
        long fromAccountId,
        long toAccountId,
        long amount,
        Instant occurredAt) {

    public static final String TYPE = "TransferCompleted";
}
