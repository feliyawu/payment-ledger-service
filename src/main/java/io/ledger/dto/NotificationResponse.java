package io.ledger.dto;

import java.time.Instant;

/** One account notification. {@code amount} is in minor units: positive = in, negative = out. */
public record NotificationResponse(
        long id,
        long accountId,
        long journalEntryId,
        long amount,
        String message,
        Instant createdAt) {
}
