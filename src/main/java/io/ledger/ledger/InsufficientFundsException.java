package io.ledger.ledger;

import io.ledger.common.DomainException;

public class InsufficientFundsException extends DomainException {

    public InsufficientFundsException(long accountId, long balance, long delta) {
        super("Insufficient funds in account " + accountId + ": balance " + balance + ", change " + delta);
    }
}
