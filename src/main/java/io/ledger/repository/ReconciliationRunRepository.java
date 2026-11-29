package io.ledger.repository;

import io.ledger.model.ReconciliationRun;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ReconciliationRunRepository extends JpaRepository<ReconciliationRun, Long> {

    /**
     * Transaction-scoped PostgreSQL advisory lock: true if acquired, false if another transaction
     * holds it. Released automatically at commit or rollback, so a crashed run never leaves it stuck.
     */
    @Query(value = "select pg_try_advisory_xact_lock(:lockId)", nativeQuery = true)
    boolean tryAdvisoryXactLock(@Param("lockId") long lockId);
}
