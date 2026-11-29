package io.ledger.service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import io.ledger.dto.ReconciliationResponse;
import io.ledger.exception.NotFoundException;
import io.ledger.exception.ReconciliationInProgressException;
import io.ledger.model.ReconciliationRun;
import io.ledger.repository.BalanceSnapshotRepository;
import io.ledger.repository.BalanceSnapshotRepository.BalanceSnapshot;
import io.ledger.repository.BalanceSnapshotRepository.IdRange;
import io.ledger.repository.ReconciliationRunRepository;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Checks that every account's cached balance equals the sum of its ledger lines (ADR 0009).
 * Accounts are split into id ranges ("chunks") that are scanned in parallel.
 */
@Service
@Transactional(readOnly = true)
public class ReconciliationService {

    /** Arbitrary, app-wide id for the advisory lock that allows one run at a time. */
    public static final long RECONCILIATION_LOCK_ID = 4_242_001L;

    private final BalanceSnapshotRepository snapshots;
    private final ReconciliationRunRepository runs;
    private final int parallelism;
    private final int chunkSize;
    private final Counter runsCounter;
    private final AtomicInteger lastMismatchCount = new AtomicInteger();

    public ReconciliationService(
            BalanceSnapshotRepository snapshots,
            ReconciliationRunRepository runs,
            MeterRegistry meterRegistry,
            @Value("${ledger.reconciliation.parallelism:4}") int parallelism,
            @Value("${ledger.reconciliation.chunk-size:1000}") int chunkSize) {
        if (parallelism < 1 || chunkSize < 1) {
            throw new IllegalArgumentException("parallelism and chunk-size must be at least 1");
        }
        this.snapshots = snapshots;
        this.runs = runs;
        this.parallelism = parallelism;
        this.chunkSize = chunkSize;
        this.runsCounter = meterRegistry.counter("ledger.reconciliation.runs");
        // Alert when > 0: some cached balance disagrees with the ledger (ADR 0009).
        meterRegistry.gauge("ledger.reconciliation.mismatches", lastMismatchCount);
    }

    /**
     * Runs a full reconciliation and stores the result. Only one run at a time, across all app
     * instances: the advisory lock lives in PostgreSQL, not in this JVM.
     */
    @Transactional
    public ReconciliationResponse reconcile() {
        if (!runs.tryAdvisoryXactLock(RECONCILIATION_LOCK_ID)) {
            throw new ReconciliationInProgressException();
        }
        Instant startedAt = now();

        IdRange range = snapshots.accountIdRange();
        List<ChunkResult> results = range == null ? List.of() : scanInParallel(range);

        int checked = results.stream().mapToInt(ChunkResult::checked).sum();
        ReconciliationRun run = new ReconciliationRun(startedAt, now(), checked);
        results.stream()
                .flatMap(result -> result.mismatches().stream())
                .sorted(Comparator.comparingLong(BalanceSnapshot::accountId))
                .forEach(m -> run.addMismatch(m.accountId(), m.cachedBalance(), m.derivedBalance()));

        ReconciliationResponse response = ReconciliationResponse.from(runs.save(run));
        runsCounter.increment();
        lastMismatchCount.set(response.mismatchCount());
        return response;
    }

    public ReconciliationResponse get(long id) {
        return runs.findById(id)
                .map(ReconciliationResponse::from)
                .orElseThrow(() -> new NotFoundException("Reconciliation", id));
    }

    // PostgreSQL stores microseconds; truncating keeps the first response equal to a later GET.
    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    /** How many accounts a chunk checked, and only the ones that disagreed (keeps memory small). */
    private record ChunkResult(int checked, List<BalanceSnapshot> mismatches) {
    }

    private List<ChunkResult> scanInParallel(IdRange range) {
        List<Callable<ChunkResult>> chunks = new ArrayList<>();
        for (long from = range.minId(); from <= range.maxId(); from += chunkSize) {
            long chunkFrom = from;
            long chunkTo = Math.min(from + chunkSize - 1, range.maxId());
            chunks.add(() -> scanChunk(chunkFrom, chunkTo));
        }

        // Each worker thread borrows its own DB connection; the pool must be larger than
        // parallelism + 1 (this coordinating transaction holds one connection too).
        try (ExecutorService pool = Executors.newFixedThreadPool(parallelism)) {
            List<ChunkResult> results = new ArrayList<>();
            for (Future<ChunkResult> future : pool.invokeAll(chunks)) {
                results.add(future.get());
            }
            return results;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Reconciliation interrupted", e);
        } catch (ExecutionException e) {
            throw new IllegalStateException("Reconciliation chunk failed", e.getCause());
        }
    }

    private ChunkResult scanChunk(long fromId, long toId) {
        List<BalanceSnapshot> rows = snapshots.snapshot(fromId, toId);
        List<BalanceSnapshot> mismatches = rows.stream().filter(row -> !row.matches()).toList();
        return new ChunkResult(rows.size(), mismatches);
    }
}
