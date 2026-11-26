package io.ledger.repository;

import io.ledger.model.JournalEntry;

import org.springframework.data.jpa.repository.JpaRepository;

public interface JournalEntryRepository extends JpaRepository<JournalEntry, Long> {
}
