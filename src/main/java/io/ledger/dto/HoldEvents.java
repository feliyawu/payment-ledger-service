package io.ledger.dto;

import java.time.Instant;

/** Outbox event payloads for holds (ADR 0019). All are keyed by the payer account in Kafka. */
public final class HoldEvents {

    private HoldEvents() {
    }

    public record HoldAuthorized(long holdId, long fromAccountId, long toAccountId, long amount,
                                 Instant expiresAt, long journalEntryId) {
        public static final String TYPE = "HoldAuthorized";
    }

    /** {@code releasedAmount} went back to the payer in the same entry. */
    public record HoldCaptured(long holdId, long fromAccountId, long toAccountId, long capturedAmount,
                               long releasedAmount, long journalEntryId) {
        public static final String TYPE = "HoldCaptured";
    }

    public record HoldVoided(long holdId, long fromAccountId, long amount, long journalEntryId) {
        public static final String TYPE = "HoldVoided";
    }

    public record HoldExpired(long holdId, long fromAccountId, long amount, long journalEntryId) {
        public static final String TYPE = "HoldExpired";
    }
}
