package io.ledger.dto;

/** One ledger line as shown to clients: positive = money in, negative = money out. */
public record LineResponse(long accountId, long amount) {
}
