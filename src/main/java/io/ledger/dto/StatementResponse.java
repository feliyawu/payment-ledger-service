package io.ledger.dto;

import java.time.Instant;
import java.util.List;

/**
 * One page of an account statement, newest line first.
 *
 * @param nextCursor pass as {@code ?cursor=} to get the next (older) page; {@code null} on the last page
 */
public record StatementResponse(long accountId, String currency, List<Line> lines, String nextCursor) {

    /**
     * @param amount       minor units: positive = money in, negative = money out
     * @param balanceAfter the account balance right after this line
     */
    public record Line(
            long lineId, long journalEntryId, long amount, long balanceAfter, String description, Instant createdAt) {
    }
}
