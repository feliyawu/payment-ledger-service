package io.ledger.exception;

/**
 * An admin action on an API client breaks a rule (e.g. deactivating the last active admin).
 * Mapped to 422.
 */
public class InvalidClientOperationException extends DomainException {

    public InvalidClientOperationException(String message) {
        super(message);
    }
}
