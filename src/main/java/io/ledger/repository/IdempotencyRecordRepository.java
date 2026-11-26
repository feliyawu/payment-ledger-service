package io.ledger.repository;

import io.ledger.model.IdempotencyRecord;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface IdempotencyRecordRepository extends JpaRepository<IdempotencyRecord, String> {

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
            INSERT INTO idempotency_keys (idempotency_key, request_hash)
            VALUES (:key, :requestHash)
            ON CONFLICT (idempotency_key) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(@Param("key") String key, @Param("requestHash") String requestHash);
}
