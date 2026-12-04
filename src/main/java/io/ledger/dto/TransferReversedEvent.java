package io.ledger.dto;

import java.time.Instant;
import java.util.List;

/** Payload of the {@code TransferReversed} event published to Kafka via the outbox. */
public record TransferReversedEvent(
        Long journalEntryId,
        long reversesEntryId,
        List<LineResponse> lines,
        Instant occurredAt) {

    public static final String TYPE = "TransferReversed";
}
