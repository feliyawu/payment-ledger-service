package io.ledger.model;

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
import jakarta.persistence.OrderBy;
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

    /** Set only on a reversing entry: the id of the entry it undoes. Unique in the database. */
    @Column(name = "reverses_entry_id", updatable = false)
    private Long reversesEntryId;

    @OneToMany(mappedBy = "journalEntry", cascade = CascadeType.PERSIST)
    @OrderBy("id")
    private List<LedgerLine> lines = new ArrayList<>();

    protected JournalEntry() {
        // for JPA
    }

    public JournalEntry(String description) {
        this(description, null);
    }

    public JournalEntry(String description, Long reversesEntryId) {
        this.description = Objects.requireNonNull(description, "description");
        this.reversesEntryId = reversesEntryId;
        this.createdAt = Instant.now();
    }

    /**
     * @param balanceAfter the account's balance right after this line. Only {@code LedgerService}
     *                     knows it (it holds the account lock), so only it should add lines.
     */
    public void addLine(long accountId, long amount, long balanceAfter) {
        lines.add(new LedgerLine(this, accountId, amount, balanceAfter));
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

    public Long getReversesEntryId() {
        return reversesEntryId;
    }

    public boolean isReversal() {
        return reversesEntryId != null;
    }

    public List<LedgerLine> getLines() {
        return Collections.unmodifiableList(lines);
    }
}
