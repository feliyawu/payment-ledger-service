package io.ledger.service;

import java.util.function.Supplier;

import io.ledger.exception.IdempotencyKeyConflictException;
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
     * </ul>
     *
     * <p>Tools available: {@link IdempotencyRecordRepository#insertIfAbsent},
     * {@code repository.findById(key)}, {@link IdempotencyRecord#getRequestHash},
     * {@link IdempotencyRecord#complete}, {@link IdempotencyRecord#toReplay}.
     */
    @Transactional
    public IdempotentResponse execute(String key, String requestHash, Supplier<IdempotentResponse> action) {
        // Claim the key BEFORE doing any work. A concurrent duplicate blocks here until this
        // transaction ends, so the action can never run twice for one key.
        boolean firstRequest = repository.insertIfAbsent(key, requestHash) == 1;

        if (firstRequest) {
            IdempotentResponse response = action.get();   // throws -> rollback, claim is undone
            IdempotencyRecord record = repository.findById(key).orElseThrow();
            record.complete(response);                    // saved at commit (dirty checking)
            return response;
        }

        // The key exists and its transaction has committed, so the record holds a response.
        IdempotencyRecord record = repository.findById(key).orElseThrow();
        if (!record.getRequestHash().equals(requestHash)) {
            throw new IdempotencyKeyConflictException(key);
        }
        return record.toReplay();
    }
}
