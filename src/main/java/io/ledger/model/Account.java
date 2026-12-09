package io.ledger.model;

import java.time.Instant;
import java.util.Objects;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "accounts")
public class Account {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 100)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private AccountType type;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(nullable = false, length = 3)
    private String currency;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    /** The API client that owns this account (ADR 0020); null = created before auth, admin only. */
    @Column(name = "owner_client_id", updatable = false)
    private Long ownerClientId;

    /** Cached SUM of this account's ledger lines, in minor units. */
    @Column(nullable = false)
    private long balance;

    protected Account() {
        // for JPA
    }

    public Account(String name, AccountType type, String currency, Long ownerClientId) {
        this.name = Objects.requireNonNull(name, "name");
        this.ownerClientId = ownerClientId;
        this.type = Objects.requireNonNull(type, "type");
        this.currency = Objects.requireNonNull(currency, "currency");
        this.createdAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public AccountType getType() {
        return type;
    }

    public String getCurrency() {
        return currency;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Long getOwnerClientId() {
        return ownerClientId;
    }

    public long getBalance() {
        return balance;
    }

    /**
     * Keeps the cached balance in step with a ledger posting. Only {@code LedgerService} calls this,
     * in the same transaction as the ledger lines and while holding this account's row lock.
     * Balance rules (e.g. no negative balance) are checked by the service, not here.
     */
    public void applyLedgerDelta(long delta) {
        this.balance = Math.addExact(this.balance, delta);
    }
}
