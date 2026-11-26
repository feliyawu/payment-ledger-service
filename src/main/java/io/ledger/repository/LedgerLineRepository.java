package io.ledger.repository;

import io.ledger.model.LedgerLine;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface LedgerLineRepository extends JpaRepository<LedgerLine, Long> {

    @Query("select coalesce(sum(l.amount), 0) from LedgerLine l where l.accountId = :accountId")
    long sumAmountByAccountId(@Param("accountId") long accountId);
}
