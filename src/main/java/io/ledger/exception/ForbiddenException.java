package io.ledger.exception;

/** The caller is authenticated but may not use this resource (e.g. someone else's account). 403. */
public class ForbiddenException extends RuntimeException {

    public ForbiddenException(String message) {
        super(message);
    }
}
