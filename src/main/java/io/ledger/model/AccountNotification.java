package io.ledger.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.hibernate.annotations.Immutable;

/** A message for one account, built by the notification consumer from a Kafka event (ADR 0017). */
@Entity
@Immutable
@Table(name = "account_notifications")
public class AccountNotification {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "account_id", nullable = false, updatable = false)
    private long accountId;

    @Column(name = "event_id", nullable = false, updatable = false)
    private UUID eventId;

    @Column(name = "journal_entry_id", nullable = false, updatable = false)
    private long journalEntryId;

    @Column(nullable = false, updatable = false)
    private long amount;

    @Column(nullable = false, updatable = false, length = 500)
    private String message;

    @Column(name = "created_at", nullable = false, insertable = false, updatable = false)
    private Instant createdAt;

    protected AccountNotification() {
        // for JPA
    }

    public AccountNotification(long accountId, UUID eventId, long journalEntryId, long amount, String message) {
        this.accountId = accountId;
        this.eventId = Objects.requireNonNull(eventId, "eventId");
        this.journalEntryId = journalEntryId;
        this.amount = amount;
        this.message = Objects.requireNonNull(message, "message");
    }

    public Long getId() {
        return id;
    }

    public long getAccountId() {
        return accountId;
    }

    public UUID getEventId() {
        return eventId;
    }

    public long getJournalEntryId() {
        return journalEntryId;
    }

    public long getAmount() {
        return amount;
    }

    public String getMessage() {
        return message;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
