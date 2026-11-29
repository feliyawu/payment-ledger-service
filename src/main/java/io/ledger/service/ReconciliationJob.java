package io.ledger.service;

import io.ledger.dto.ReconciliationResponse;
import io.ledger.exception.ReconciliationInProgressException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Nightly reconciliation. Set {@code ledger.reconciliation.cron} to "-" to disable it. */
@Component
public class ReconciliationJob {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationJob.class);

    private final ReconciliationService reconciliationService;

    public ReconciliationJob(ReconciliationService reconciliationService) {
        this.reconciliationService = reconciliationService;
    }

    @Scheduled(cron = "${ledger.reconciliation.cron:0 0 2 * * *}")
    public void run() {
        try {
            ReconciliationResponse result = reconciliationService.reconcile();
            if (result.mismatchCount() > 0) {
                // A mismatch means a bug or a manual DB edit: alert a human, never auto-correct.
                log.error("Reconciliation {} found {} mismatched account(s) out of {}: {}",
                        result.id(), result.mismatchCount(), result.accountsChecked(), result.mismatches());
            } else {
                log.info("Reconciliation {} checked {} account(s), no mismatches",
                        result.id(), result.accountsChecked());
            }
        } catch (ReconciliationInProgressException e) {
            // Another instance is already running it (e.g. several replicas share one cron).
            log.info("Skipping scheduled reconciliation: {}", e.getMessage());
        }
    }
}
