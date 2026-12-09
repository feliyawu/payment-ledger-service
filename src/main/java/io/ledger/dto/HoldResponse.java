package io.ledger.dto;

import java.time.Instant;

import io.ledger.model.Hold;
import io.ledger.model.HoldStatus;

/** A hold as shown to clients. {@code capturedAmount} is set only when CAPTURED. */
public record HoldResponse(
        long id,
        long fromAccountId,
        long toAccountId,
        long amount,
        Long capturedAmount,
        HoldStatus status,
        String description,
        Instant expiresAt,
        long authorizeEntryId,
        Long settleEntryId,
        Instant createdAt,
        Instant settledAt) {

    public static HoldResponse from(Hold hold) {
        return new HoldResponse(hold.getId(), hold.getFromAccountId(), hold.getToAccountId(), hold.getAmount(),
                hold.getCapturedAmount(), hold.getStatus(), hold.getDescription(), hold.getExpiresAt(),
                hold.getAuthorizeEntryId(), hold.getSettleEntryId(), hold.getCreatedAt(), hold.getSettledAt());
    }
}
