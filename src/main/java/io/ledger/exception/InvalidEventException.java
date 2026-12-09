package io.ledger.exception;

/**
 * A Kafka message that can never be processed: missing headers or a payload that is not valid
 * JSON for its event type. Retrying cannot fix it, so the consumer's error handler sends it to the
 * dead letter topic straight away (ADR 0017).
 */
public class InvalidEventException extends RuntimeException {

    public InvalidEventException(String message) {
        super(message);
    }

    public InvalidEventException(String message, Throwable cause) {
        super(message, cause);
    }
}
