package io.ledger.service;

import java.time.Duration;
import java.time.Instant;

import io.ledger.repository.IdempotencyRecordRepository;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Deletes idempotency keys older than the retention window (ADR 0016). After that, a request
 * with the same key is treated as new and runs again, so the window must be longer than any client
 * keeps retrying. Set {@code ledger.idempotency.cleanup-cron} to "-" to disable the job.
 */
@Component
public class IdempotencyCleanupJob {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyCleanupJob.class);

    private final IdempotencyRecordRepository repository;
    private final Duration retention;
    private final int batchSize;
    private final Counter deletedKeys;

    public IdempotencyCleanupJob(
            IdempotencyRecordRepository repository,
            MeterRegistry meterRegistry,
            @Value("${ledger.idempotency.retention:24h}") Duration retention,
            @Value("${ledger.idempotency.cleanup-batch-size:1000}") int batchSize) {
        if (retention.isNegative() || retention.isZero()) {
            throw new IllegalArgumentException("ledger.idempotency.retention must be positive, got " + retention);
        }
        if (batchSize < 1) {
            throw new IllegalArgumentException("ledger.idempotency.cleanup-batch-size must be >= 1, got " + batchSize);
        }
        this.repository = repository;
        this.retention = retention;
        this.batchSize = batchSize;
        this.deletedKeys = Counter.builder("ledger.idempotency.keys.expired")
                .description("Idempotency keys deleted by the cleanup job")
                .register(meterRegistry);
    }

    @Scheduled(cron = "${ledger.idempotency.cleanup-cron:0 30 * * * *}")
    public void run() {
        Instant cutoff = Instant.now().minus(retention);
        int deleted = deleteCreatedBefore(cutoff);
        log.info("Idempotency cleanup deleted {} key(s) created before {}", deleted, cutoff);
    }

    /**
     * Deletes every key created before {@code cutoff}, one batch (one transaction) at a time.
     * The cutoff is fixed, so the loop ends: new keys are always newer than it.
     */
    public int deleteCreatedBefore(Instant cutoff) {
        int total = 0;
        int deleted;
        do {
            deleted = repository.deleteBatchCreatedBefore(cutoff, batchSize);
            total += deleted;
            deletedKeys.increment(deleted);
        } while (deleted == batchSize);   // a short batch means nothing older is left
        return total;
    }
}
