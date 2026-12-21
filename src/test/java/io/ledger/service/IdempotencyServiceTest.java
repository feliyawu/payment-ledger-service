package io.ledger.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import io.ledger.exception.IdempotencyKeyConflictException;
import io.ledger.exception.IdempotencyRequestInProgressException;
import io.ledger.model.IdempotencyRecord;
import io.ledger.model.IdempotentResponse;
import io.ledger.repository.IdempotencyRecordRepository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class IdempotencyServiceTest {

    private static final long CLIENT = 7L;
    private static final String KEY = "key-1";
    private static final IdempotencyRecord.Key ID = new IdempotencyRecord.Key(CLIENT, KEY);
    private static final String HASH = "a".repeat(64);
    private static final IdempotentResponse FRESH = IdempotentResponse.fresh(201, "{\"id\":1}", null);

    @Mock
    private IdempotencyRecordRepository repository;

    @InjectMocks
    private IdempotencyService service;

    private final AtomicInteger actionRuns = new AtomicInteger();
    private final Supplier<IdempotentResponse> action = () -> {
        actionRuns.incrementAndGet();
        return FRESH;
    };

    @BeforeEach
    void noOtherRequestInFlight() {
        when(repository.tryLockKey(CLIENT, KEY)).thenReturn(true);
    }

    @Test
    void newKeyRunsActionOnceAndStoresResponse() {
        IdempotencyRecord record = mock(IdempotencyRecord.class);
        when(repository.insertIfAbsent(CLIENT, KEY, HASH)).thenReturn(1);
        when(repository.findById(ID)).thenReturn(Optional.of(record));

        IdempotentResponse response = service.execute(CLIENT, KEY, HASH, action);

        assertThat(response).isEqualTo(FRESH);
        assertThat(actionRuns).hasValue(1);
        verify(record).complete(FRESH);
    }

    @Test
    void knownKeyWithSameHashReplaysWithoutRunningAction() {
        IdempotencyRecord record = mock(IdempotencyRecord.class);
        IdempotentResponse stored = new IdempotentResponse(201, "{\"id\":1}", null, true);
        when(repository.insertIfAbsent(CLIENT, KEY, HASH)).thenReturn(0);
        when(repository.findById(ID)).thenReturn(Optional.of(record));
        when(record.getRequestHash()).thenReturn(HASH);
        when(record.toReplay()).thenReturn(stored);

        IdempotentResponse response = service.execute(CLIENT, KEY, HASH, action);

        assertThat(response).isEqualTo(stored);
        assertThat(actionRuns).hasValue(0);
        verify(record, never()).complete(any());
    }

    @Test
    void knownKeyWithDifferentHashIsConflict() {
        IdempotencyRecord record = mock(IdempotencyRecord.class);
        when(repository.insertIfAbsent(CLIENT, KEY, HASH)).thenReturn(0);
        when(repository.findById(ID)).thenReturn(Optional.of(record));
        when(record.getRequestHash()).thenReturn("b".repeat(64));

        assertThatThrownBy(() -> service.execute(CLIENT, KEY, HASH, action))
                .isInstanceOf(IdempotencyKeyConflictException.class);
        assertThat(actionRuns).hasValue(0);
        verify(record, never()).complete(any());
    }

    @Test
    void keyDeletedByCleanupMidRequestIsClaimedAgainAndRuns() {
        IdempotencyRecord record = mock(IdempotencyRecord.class);
        // 1st INSERT: key exists. SELECT: gone (cleanup job deleted it). 2nd INSERT: claimed.
        when(repository.insertIfAbsent(CLIENT, KEY, HASH)).thenReturn(0, 1);
        when(repository.findById(ID)).thenReturn(Optional.empty()).thenReturn(Optional.of(record));

        IdempotentResponse response = service.execute(CLIENT, KEY, HASH, action);

        assertThat(response).isEqualTo(FRESH);
        assertThat(actionRuns).hasValue(1);
        verify(record).complete(FRESH);
    }

    @Test
    void keyDeletedByCleanupThenClaimedByAnotherRequestIsReplayed() {
        IdempotencyRecord record = mock(IdempotencyRecord.class);
        IdempotentResponse stored = new IdempotentResponse(201, "{\"id\":1}", null, true);
        // Deleted between our INSERT and SELECT, then another request claimed and committed it.
        when(repository.insertIfAbsent(CLIENT, KEY, HASH)).thenReturn(0, 0);
        when(repository.findById(ID)).thenReturn(Optional.empty()).thenReturn(Optional.of(record));
        when(record.getRequestHash()).thenReturn(HASH);
        when(record.toReplay()).thenReturn(stored);

        IdempotentResponse response = service.execute(CLIENT, KEY, HASH, action);

        assertThat(response).isEqualTo(stored);
        assertThat(actionRuns).hasValue(0);
    }

    @Test
    void failingActionPropagatesAndStoresNothing() {
        IdempotencyRecord record = mock(IdempotencyRecord.class);
        when(repository.insertIfAbsent(CLIENT, KEY, HASH)).thenReturn(1);
        // lenient: storing nothing may mean never loading the record either
        org.mockito.Mockito.lenient().when(repository.findById(ID)).thenReturn(Optional.of(record));
        Supplier<IdempotentResponse> failing = () -> {
            throw new IllegalStateException("boom");
        };

        assertThatThrownBy(() -> service.execute(CLIENT, KEY, HASH, failing)).hasMessage("boom");
        verify(record, never()).complete(any());
    }

    @Test
    void keyStillRunningElsewhereFailsFastWithoutClaimingOrRunning() {
        when(repository.tryLockKey(CLIENT, KEY)).thenReturn(false);

        assertThatThrownBy(() -> service.execute(CLIENT, KEY, HASH, action))
                .isInstanceOf(IdempotencyRequestInProgressException.class);
        assertThat(actionRuns).hasValue(0);
        verify(repository).tryLockKey(CLIENT, KEY);
        verifyNoMoreInteractions(repository);   // no claim, no lookup: nothing that could wait
    }
}
