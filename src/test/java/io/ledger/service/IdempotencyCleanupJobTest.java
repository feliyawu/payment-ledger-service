package io.ledger.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;

import io.ledger.repository.IdempotencyRecordRepository;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class IdempotencyCleanupJobTest {

    private static final Instant CUTOFF = Instant.parse("2026-12-08T10:00:00Z");

    private final IdempotencyRecordRepository repository = mock(IdempotencyRecordRepository.class);
    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();

    @Test
    void deletesBatchByBatchUntilAShortBatch() {
        when(repository.deleteBatchCreatedBefore(CUTOFF, 2)).thenReturn(2, 2, 1);
        IdempotencyCleanupJob job = new IdempotencyCleanupJob(repository, meterRegistry, Duration.ofHours(24), 2);

        int deleted = job.deleteCreatedBefore(CUTOFF);

        assertThat(deleted).isEqualTo(5);
        verify(repository, times(3)).deleteBatchCreatedBefore(CUTOFF, 2);
        assertThat(meterRegistry.counter("ledger.idempotency.keys.expired").count()).isEqualTo(5.0);
    }

    @Test
    void exactMultipleOfBatchSizeNeedsOneEmptyBatchToStop() {
        when(repository.deleteBatchCreatedBefore(CUTOFF, 2)).thenReturn(2, 0);
        IdempotencyCleanupJob job = new IdempotencyCleanupJob(repository, meterRegistry, Duration.ofHours(24), 2);

        assertThat(job.deleteCreatedBefore(CUTOFF)).isEqualTo(2);
        verify(repository, times(2)).deleteBatchCreatedBefore(CUTOFF, 2);
    }

    @Test
    void scheduledRunUsesNowMinusRetentionAsCutoff() {
        when(repository.deleteBatchCreatedBefore(any(), eq(1000))).thenReturn(0);
        IdempotencyCleanupJob job = new IdempotencyCleanupJob(repository, meterRegistry, Duration.ofHours(24), 1000);
        Instant before = Instant.now().minus(Duration.ofHours(24));

        job.run();

        ArgumentCaptor<Instant> cutoff = ArgumentCaptor.forClass(Instant.class);
        verify(repository).deleteBatchCreatedBefore(cutoff.capture(), eq(1000));
        assertThat(cutoff.getValue()).isBetween(before, Instant.now().minus(Duration.ofHours(24)));
    }

    @Test
    void rejectsNonPositiveRetentionAndBatchSize() {
        assertThatThrownBy(() -> new IdempotencyCleanupJob(repository, meterRegistry, Duration.ZERO, 10))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new IdempotencyCleanupJob(repository, meterRegistry, Duration.ofHours(1), 0))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
