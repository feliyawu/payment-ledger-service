package io.ledger.ledger;

/**
 * Input for one line of a journal entry. {@code amount} is signed minor units:
 * positive = money into the account, negative = money out.
 */
public record PostingLine(long accountId, long amount) {
}
