package io.ledger.dto;

import java.time.Instant;
import java.util.List;

import io.ledger.model.ReconciliationRun;

public record ReconciliationResponse(
        Long id,
        Instant startedAt,
        Instant finishedAt,
        int accountsChecked,
        int mismatchCount,
        List<Mismatch> mismatches) {

    public record Mismatch(long accountId, long cachedBalance, long derivedBalance) {
    }

    /** Must be called inside a transaction: mismatches are loaded lazily. */
    public static ReconciliationResponse from(ReconciliationRun run) {
        return new ReconciliationResponse(
                run.getId(),
                run.getStartedAt(),
                run.getFinishedAt(),
                run.getAccountsChecked(),
                run.getMismatchCount(),
                run.getMismatches().stream()
                        .map(m -> new Mismatch(m.getAccountId(), m.getCachedBalance(), m.getDerivedBalance()))
                        .toList());
    }
}
