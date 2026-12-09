package io.ledger.exception;

/** A hold request breaks a business rule (e.g. capture more than held). Mapped to 422. */
public class InvalidHoldException extends DomainException {

    public InvalidHoldException(String message) {
        super(message);
    }
}
