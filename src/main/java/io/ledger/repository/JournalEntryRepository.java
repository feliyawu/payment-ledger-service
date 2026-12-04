package io.ledger.repository;

import java.util.Optional;

import io.ledger.model.JournalEntry;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface JournalEntryRepository extends JpaRepository<JournalEntry, Long> {

    /**
     * Row lock on the entry (no UPDATE happens, so the append-only trigger does not fire).
     * Serializes reversals of the same entry: the second one waits, then sees the first.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from JournalEntry e where e.id = :id")
    Optional<JournalEntry> findByIdForUpdate(@Param("id") long id);

    boolean existsByReversesEntryId(long reversesEntryId);
}
