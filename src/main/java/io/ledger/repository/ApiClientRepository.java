package io.ledger.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import io.ledger.model.ApiClient;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface ApiClientRepository extends JpaRepository<ApiClient, Long> {

    /**
     * Lookup on every request: the current key, or a previous key still in its grace period (ADR 0022).
     * Served by the UNIQUE index on key_hash and the partial UNIQUE index on previous_key_hash.
     */
    @Query("""
            select c from ApiClient c
            where c.active = true
              and (c.keyHash = :keyHash or (c.previousKeyHash = :keyHash and c.previousKeyExpiresAt > :now))
            """)
    Optional<ApiClient> findActiveByKey(@Param("keyHash") String keyHash, @Param("now") Instant now);

    /** Row lock, so two rotations or (de)activations of one client cannot overwrite each other. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from ApiClient c where c.id = :id")
    Optional<ApiClient> findByIdForUpdate(@Param("id") long id);

    /**
     * Locks every active ADMIN row, in id order (no deadlocks between two callers). Taken before
     * counting admins, so two admins deactivating each other at once cannot leave zero.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from ApiClient c where c.role = io.ledger.model.ClientRole.ADMIN and c.active = true order by c.id")
    List<ApiClient> lockActiveAdmins();

    List<ApiClient> findAllByOrderByIdAsc();

    /**
     * Creates the bootstrap admin, but only when no active ADMIN exists: on the first start, or to
     * recover after every admin was deactivated. Otherwise a rotated bootstrap key would come back
     * on every restart (ADR 0022). ON CONFLICT keeps two instances starting at once from inserting twice.
     */
    @Transactional
    @Modifying
    @Query(value = """
            INSERT INTO api_clients (name, role, key_hash)
            SELECT :name, 'ADMIN', :keyHash
            WHERE NOT EXISTS (SELECT 1 FROM api_clients WHERE role = 'ADMIN' AND active)
            ON CONFLICT (key_hash) DO NOTHING
            """, nativeQuery = true)
    int insertAdminIfNoneActive(@Param("name") String name, @Param("keyHash") String keyHash);
}
