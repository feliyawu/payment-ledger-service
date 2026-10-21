package io.ledger.transfer;

import io.ledger.common.DomainException;

public class InvalidTransferException extends DomainException {

    public InvalidTransferException(String message) {
        super(message);
    }
}
