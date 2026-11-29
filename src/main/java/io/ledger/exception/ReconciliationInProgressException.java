package io.ledger.exception;

/** Another reconciliation holds the lock. Mapped to 409 by {@link GlobalExceptionHandler}. */
public class ReconciliationInProgressException extends RuntimeException {

    public ReconciliationInProgressException() {
        super("A reconciliation is already running; try again when it has finished");
    }
}
