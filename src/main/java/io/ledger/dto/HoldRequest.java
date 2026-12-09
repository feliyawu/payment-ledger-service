package io.ledger.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * Body of {@code POST /holds}. Reserves {@code amount} (minor units) on the payer's account for a
 * later capture by the payee.
 *
 * @param expiresInSeconds optional, default 7 days; an uncaptured hold is released after this
 */
public record HoldRequest(
        @NotNull Long fromAccountId,
        @NotNull Long toAccountId,
        @NotNull @Positive Long amount,
        @Size(max = 255) String description,
        @Min(60) @Max(2_592_000) Long expiresInSeconds) {   // 1 minute .. 30 days
}
