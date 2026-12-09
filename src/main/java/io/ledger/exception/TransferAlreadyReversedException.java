package io.ledger.exception;

/**
 * The journal entry already has a reversal. Mapped to 409 by {@link GlobalExceptionHandler}:
 * the request is valid, it just conflicts with the current state of the ledger.
 */
public class TransferAlreadyReversedException extends RuntimeException {

    public TransferAlreadyReversedException(long entryId) {
        super("Journal entry " + entryId + " has already been reversed");
    }
}
