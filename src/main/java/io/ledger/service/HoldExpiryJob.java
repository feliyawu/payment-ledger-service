package io.ledger.service;

import java.time.Instant;
import java.util.List;

import io.ledger.repository.HoldRepository;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Releases holds that were never captured, once their deadline has passed (ADR 0019).
 *
 * <p>One transaction per hold, on purpose. Releasing locks the hold's accounts; doing many holds
 * in one transaction would lock accounts of different holds in an order that is not globally
 * ascending, and could deadlock with transfers.
 */
@Component
public class HoldExpiryJob {

    private static final Logger log = LoggerFactory.getLogger(HoldExpiryJob.class);

    private final HoldRepository holdRepository;
    private final HoldService holdService;
    private final int batchSize;
    private final Counter expiredCounter;

    public HoldExpiryJob(
            HoldRepository holdRepository,
            HoldService holdService,
            MeterRegistry meterRegistry,
            @Value("${ledger.holds.expiry-batch-size:100}") int batchSize) {
        this.holdRepository = holdRepository;
        this.holdService = holdService;
        this.batchSize = batchSize;
        this.expiredCounter = Counter.builder("ledger.holds.expired")
                .description("Holds released by the expiry job")
                .register(meterRegistry);
    }

    @Scheduled(cron = "${ledger.holds.expiry-cron:0 * * * * *}")
    public void run() {
        int expired = expireDue(Instant.now());
        if (expired > 0) {
            log.info("Released {} expired hold(s)", expired);
        }
    }

    /** Expires every hold due at {@code now}, batch by batch. */
    public int expireDue(Instant now) {
        int total = 0;
        List<Long> due;
        do {
            due = holdRepository.findExpiredIds(now, batchSize);
            int expiredInBatch = 0;
            for (Long id : due) {
                if (holdService.expireIfDue(id, now)) {
                    expiredInBatch++;
                }
            }
            total += expiredInBatch;
            expiredCounter.increment(expiredInBatch);
            // Stop when the batch was short, or when nothing in it could be expired (all were
            // captured/voided meanwhile), so a hold that keeps failing cannot loop us forever.
            if (expiredInBatch == 0) {
                break;
            }
        } while (due.size() == batchSize);
        return total;
    }
}
