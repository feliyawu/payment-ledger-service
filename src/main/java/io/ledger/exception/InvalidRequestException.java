package io.ledger.exception;

/**
 * A request parameter is malformed in a way Bean Validation cannot express (e.g. a tampered
 * pagination cursor). Mapped to 400 by {@link GlobalExceptionHandler}.
 */
public class InvalidRequestException extends RuntimeException {

    public InvalidRequestException(String message) {
        super(message);
    }
}
