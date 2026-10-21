package io.ledger.ledger;

/**
 * Balance in minor units, derived from ledger lines.
 */
public record BalanceResponse(Long accountId, String currency, long balance) {
}
