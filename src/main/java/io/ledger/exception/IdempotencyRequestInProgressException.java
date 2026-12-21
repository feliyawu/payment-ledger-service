package io.ledger.exception;

/**
 * Another request with the same Idempotency-Key is still running. Mapped to 409 with a
 * {@code Retry-After} header by {@link GlobalExceptionHandler}: the client should retry the same
 * request later and will then get the original result as a replay. See ADR 0021.
 */
public class IdempotencyRequestInProgressException extends RuntimeException {

    /** Seconds the client should wait before retrying; a transfer normally finishes well within this. */
    public static final int RETRY_AFTER_SECONDS = 1;

    public IdempotencyRequestInProgressException(String key) {
        super("A request with Idempotency-Key '" + key + "' is still being processed; retry the same request later");
    }
}
