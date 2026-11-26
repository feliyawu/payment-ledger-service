package io.ledger.exception;

/**
 * A request was well-formed but breaks a business rule. Mapped to 422 by {@link GlobalExceptionHandler}.
 */
public class DomainException extends RuntimeException {

    public DomainException(String message) {
        super(message);
    }
}
