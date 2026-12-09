package io.ledger.dto;

import java.time.Instant;
import java.util.List;

public record ReversalResponse(
        Long journalEntryId,
        Long reversesEntryId,
        String description,
        List<LineResponse> lines,
        Instant createdAt) {
}
