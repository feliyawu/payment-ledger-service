package io.ledger.exception;

/**
 * A journal entry breaks a posting rule (too few lines, zero amount, unbalanced, mixed currencies).
 */
public class InvalidJournalEntryException extends DomainException {

    public InvalidJournalEntryException(String message) {
        super(message);
    }
}
