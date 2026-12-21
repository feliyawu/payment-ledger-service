package io.ledger.service;

import java.util.Optional;
import java.util.function.Supplier;

import io.ledger.exception.IdempotencyKeyConflictException;
import io.ledger.exception.IdempotencyRequestInProgressException;
import io.ledger.model.IdempotencyRecord;
import io.ledger.model.IdempotentResponse;
import io.ledger.repository.IdempotencyRecordRepository;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Runs a write at most once per Idempotency-Key. See ADR 0008.
 */
@Service
public class IdempotencyService {

    private final IdempotencyRecordRepository repository;

    public IdempotencyService(IdempotencyRecordRepository repository) {
        this.repository = repository;
    }

    /**
     * Runs {@code action} the first time a key is seen; replays the stored response afterwards.
     *
     * <p>Everything happens in ONE transaction: the key claim, the action (transfers join this
     * transaction), and storing the response. If the action throws, the whole transaction rolls
     * back, including the claim, so the client may retry with the same key.
     *
     * <p>Contract (checked by {@code IdempotencyServiceTest} and {@code IdempotencyApiIT}):
     * <ul>
     *   <li>new key: run the action once, store its response on the record, return it</li>
     *   <li>known key, same hash: do NOT run the action; return the stored response as a replay</li>
     *   <li>known key, different hash: do NOT run the action; throw
     *       {@link IdempotencyKeyConflictException}</li>
     *   <li>action throws: let the exception propagate; do not store anything</li>
     *   <li>key deleted by the cleanup job mid-request: treat it as a new key</li>
     *   <li>same key still running in another transaction: do NOT wait or run the action; throw
     *       {@link IdempotencyRequestInProgressException}</li>
     * </ul>
     *
     * <p>Tools available: {@link IdempotencyRecordRepository#insertIfAbsent},
     * {@code repository.findById(id)}, {@link IdempotencyRecord#getRequestHash},
     * {@link IdempotencyRecord#complete}, {@link IdempotencyRecord#toReplay}.
     */
    @Transactional
    public IdempotentResponse execute(long clientId, String key, String requestHash, Supplier<IdempotentResponse> action) {
        IdempotencyRecord.Key id = new IdempotencyRecord.Key(clientId, key);
        // A duplicate of a request that is still running must not wait for it: waiting holds a DB
        // connection, and a retry storm then starves unrelated requests (ADR 0021). The lock is held
        // until this transaction ends, so whoever holds it is the only in-flight request for this key.
        if (!repository.tryLockKey(clientId, key)) {
            throw new IdempotencyRequestInProgressException(key);
        }
        // Claim the key BEFORE doing any work. With the lock held no uncommitted claim for this key
        // can exist, so this never waits, and the action can never run twice for one key.
        if (repository.insertIfAbsent(clientId, key, requestHash) == 1) {
            return runAndStore(id, action);
        }

        // The key exists and its transaction has committed, so the record holds a response.
        Optional<IdempotencyRecord> existing = repository.findById(id);
        if (existing.isEmpty()) {
            // The cleanup job deleted this expired key between our INSERT and this SELECT (ADR 0016).
            // An expired key counts as unknown, so claim it again exactly like a new key.
            if (repository.insertIfAbsent(clientId, key, requestHash) == 1) {
                return runAndStore(id, action);
            }
            // Another request claimed it in the meantime and has committed: replay that one.
            existing = Optional.of(repository.findById(id).orElseThrow());
        }

        IdempotencyRecord record = existing.get();
        if (!record.getRequestHash().equals(requestHash)) {
            throw new IdempotencyKeyConflictException(key);
        }
        return record.toReplay();
    }

    private IdempotentResponse runAndStore(IdempotencyRecord.Key id, Supplier<IdempotentResponse> action) {
        IdempotentResponse response = action.get();   // throws -> rollback, claim is undone
        IdempotencyRecord record = repository.findById(id).orElseThrow();
        record.complete(response);                    // saved at commit (dirty checking)
        return response;
    }
}
