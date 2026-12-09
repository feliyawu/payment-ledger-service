package io.ledger.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import io.ledger.model.Hold;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface HoldRepository extends JpaRepository<Hold, Long> {

    /**
     * Row lock on the hold. Capture, void and expiry all take it first, so only one of them can
     * move a hold out of AUTHORIZED; the others wait, then see the final status.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select h from Hold h where h.id = :id")
    Optional<Hold> findByIdForUpdate(@Param("id") long id);

    /** Ids of open holds past their deadline, oldest first. No lock: each is re-checked under lock. */
    @Query(value = """
            SELECT id FROM holds
            WHERE status = 'AUTHORIZED' AND expires_at < :now
            ORDER BY expires_at
            LIMIT :limit
            """, nativeQuery = true)
    List<Long> findExpiredIds(@Param("now") Instant now, @Param("limit") int limit);
}
