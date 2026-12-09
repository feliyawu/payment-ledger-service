package io.ledger.dto;

import jakarta.validation.constraints.Size;

/** Optional body of {@code POST /transfers/{id}/reversal}. */
public record ReversalRequest(@Size(max = 255) String description) {

    public static final ReversalRequest EMPTY = new ReversalRequest(null);
}
