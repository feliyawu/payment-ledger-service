package io.ledger.ledger;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;

import org.hibernate.annotations.Immutable;

/**
 * One business event (e.g. a transfer), made of two or more ledger lines that sum to zero.
 * {@code @Immutable}: Hibernate never issues UPDATE for it; the database rejects UPDATE/DELETE too.
 */
@Entity
@Immutable
@Table(name = "journal_entries")
public class JournalEntry {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 255)
    private String description;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @OneToMany(mappedBy = "journalEntry", cascade = CascadeType.PERSIST)
    private List<LedgerLine> lines = new ArrayList<>();

    protected JournalEntry() {
        // for JPA
    }

    public JournalEntry(String description) {
        this.description = Objects.requireNonNull(description, "description");
        this.createdAt = Instant.now();
    }

    public void addLine(long accountId, long amount) {
        lines.add(new LedgerLine(this, accountId, amount));
    }

    public Long getId() {
        return id;
    }

    public String getDescription() {
        return description;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public List<LedgerLine> getLines() {
        return Collections.unmodifiableList(lines);
    }
}
