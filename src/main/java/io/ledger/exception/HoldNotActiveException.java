package io.ledger.exception;

import io.ledger.model.HoldStatus;

/**
 * The hold is no longer AUTHORIZED (already captured, voided or expired), or its deadline has
 * passed. Mapped to 409: the request is valid, it conflicts with the hold's current state.
 */
public class HoldNotActiveException extends RuntimeException {

    public HoldNotActiveException(long holdId, HoldStatus status) {
        super("Hold " + holdId + " is " + status + ", not AUTHORIZED");
    }

    public HoldNotActiveException(long holdId, String reason) {
        super("Hold " + holdId + " " + reason);
    }
}
