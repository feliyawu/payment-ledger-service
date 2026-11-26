package io.ledger.exception;

/**
 * The Idempotency-Key was already used for a different request (other endpoint or other body).
 * Mapped to 409 by {@link GlobalExceptionHandler}. Not a {@link DomainException}, which means 422.
 */
public class IdempotencyKeyConflictException extends RuntimeException {

    public IdempotencyKeyConflictException(String key) {
        super("Idempotency-Key '" + key + "' was already used with a different request");
    }
}
