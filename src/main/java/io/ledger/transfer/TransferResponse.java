package io.ledger.transfer;

import java.time.Instant;

public record TransferResponse(
        Long journalEntryId,
        Long fromAccountId,
        Long toAccountId,
        long amount,
        String description,
        Instant createdAt) {
}
