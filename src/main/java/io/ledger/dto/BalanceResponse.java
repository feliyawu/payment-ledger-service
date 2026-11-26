package io.ledger.dto;

/**
 * Balance in minor units, derived from ledger lines.
 */
public record BalanceResponse(Long accountId, String currency, long balance) {
}
