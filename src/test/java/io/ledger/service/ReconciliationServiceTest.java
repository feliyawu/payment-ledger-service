package io.ledger.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import io.ledger.dto.ReconciliationResponse;
import io.ledger.exception.ReconciliationInProgressException;
import io.ledger.model.ReconciliationRun;
import io.ledger.repository.BalanceSnapshotRepository;
import io.ledger.repository.BalanceSnapshotRepository.BalanceSnapshot;
import io.ledger.repository.BalanceSnapshotRepository.IdRange;
import io.ledger.repository.ReconciliationRunRepository;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ReconciliationServiceTest {

    @Mock
    private BalanceSnapshotRepository snapshots;

    @Mock
    private ReconciliationRunRepository runs;

    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();

    private ReconciliationService service;

    @BeforeEach
    void setUp() {
        service = new ReconciliationService(snapshots, runs, meterRegistry, 2, 2);   // 2 threads, 2 accounts per chunk
    }

    @Test
    void refusesToRunWhenAnotherRunHoldsTheLock() {
        when(runs.tryAdvisoryXactLock(ReconciliationService.RECONCILIATION_LOCK_ID)).thenReturn(false);

        assertThatThrownBy(service::reconcile).isInstanceOf(ReconciliationInProgressException.class);
        verify(snapshots, never()).snapshot(anyLong(), anyLong());
    }

    @Test
    void splitsAccountsIntoChunksAndRecordsOnlyMismatchesSortedById() {
        when(runs.tryAdvisoryXactLock(ReconciliationService.RECONCILIATION_LOCK_ID)).thenReturn(true);
        when(snapshots.accountIdRange()).thenReturn(new IdRange(1, 5));
        when(snapshots.snapshot(1, 2)).thenReturn(List.of(ok(1), ok(2)));
        when(snapshots.snapshot(3, 4)).thenReturn(List.of(new BalanceSnapshot(3, 50, 40), ok(4)));
        when(snapshots.snapshot(5, 5)).thenReturn(List.of(new BalanceSnapshot(5, 0, 10)));
        when(runs.save(any(ReconciliationRun.class))).thenAnswer(inv -> inv.getArgument(0));

        ReconciliationResponse result = service.reconcile();

        assertThat(result.accountsChecked()).isEqualTo(5);
        assertThat(result.mismatchCount()).isEqualTo(2);
        assertThat(result.mismatches()).containsExactly(
                new ReconciliationResponse.Mismatch(3, 50, 40),
                new ReconciliationResponse.Mismatch(5, 0, 10));
        assertThat(meterRegistry.get("ledger.reconciliation.mismatches").gauge().value()).isEqualTo(2);
        assertThat(meterRegistry.get("ledger.reconciliation.runs").counter().count()).isEqualTo(1);
    }

    @Test
    void emptyLedgerProducesAnEmptyRun() {
        when(runs.tryAdvisoryXactLock(ReconciliationService.RECONCILIATION_LOCK_ID)).thenReturn(true);
        when(snapshots.accountIdRange()).thenReturn(null);
        when(runs.save(any(ReconciliationRun.class))).thenAnswer(inv -> inv.getArgument(0));

        ReconciliationResponse result = service.reconcile();

        assertThat(result.accountsChecked()).isZero();
        assertThat(result.mismatches()).isEmpty();
        verify(snapshots, never()).snapshot(anyLong(), anyLong());
    }

    private static BalanceSnapshot ok(long accountId) {
        return new BalanceSnapshot(accountId, 100, 100);
    }
}
