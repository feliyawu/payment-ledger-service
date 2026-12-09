package io.ledger.repository;

import java.time.Instant;

import io.ledger.model.IdempotencyRecord;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface IdempotencyRecordRepository extends JpaRepository<IdempotencyRecord, IdempotencyRecord.Key> {

    /**
     * Claims a key. Returns 1 if this transaction inserted the row (first request), 0 if the key
     * already exists.
     *
     * <p>If another transaction has inserted the same key but not committed yet, PostgreSQL makes
     * this statement wait on the primary-key index until that transaction ends: after a commit it
     * returns 0, after a rollback it inserts and returns 1. Requires an active transaction.
     */
    @Modifying
    @Query(value = """
            INSERT INTO idempotency_keys (client_id, idempotency_key, request_hash)
            VALUES (:clientId, :key, :requestHash)
            ON CONFLICT (client_id, idempotency_key) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(@Param("clientId") long clientId, @Param("key") String key,
                       @Param("requestHash") String requestHash);

    /**
     * Deletes up to {@code batchSize} keys created before {@code cutoff}, oldest first, in its own
     * short transaction. Returns how many rows were deleted.
     *
     * <p>Small batches keep each transaction (and its row locks) short. {@code SKIP LOCKED} lets two
     * app instances run the job at the same time without waiting on each other's rows.
     */
    @Transactional
    @Modifying
    @Query(value = """
            DELETE FROM idempotency_keys
            WHERE (client_id, idempotency_key) IN (
                SELECT client_id, idempotency_key FROM idempotency_keys
                WHERE created_at < :cutoff
                ORDER BY created_at
                LIMIT :batchSize
                FOR UPDATE SKIP LOCKED)
            """, nativeQuery = true)
    int deleteBatchCreatedBefore(@Param("cutoff") Instant cutoff, @Param("batchSize") int batchSize);
}
