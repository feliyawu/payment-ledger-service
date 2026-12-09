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

/**
 * A reservation of money (ADR 0019). Unlike ledger lines this row changes: its status moves from
 * AUTHORIZED to one final state. The money itself only ever moves through journal entries, whose
 * ids are recorded here. The rules for a transition live in {@code HoldService}; the methods below
 * only record a transition that the service already decided, while holding this row's lock.
 */
@Entity
@Table(name = "holds")
public class Hold {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "from_account_id", nullable = false, updatable = false)
    private long fromAccountId;

    @Column(name = "to_account_id", nullable = false, updatable = false)
    private long toAccountId;

    @Column(name = "hold_account_id", nullable = false, updatable = false)
    private long holdAccountId;

    @Column(nullable = false, updatable = false)
    private long amount;

    @Column(name = "captured_amount")
    private Long capturedAmount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private HoldStatus status;

    @Column(nullable = false, updatable = false)
    private String description;

    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    @Column(name = "authorize_entry_id", nullable = false, updatable = false)
    private long authorizeEntryId;

    @Column(name = "settle_entry_id")
    private Long settleEntryId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "settled_at")
    private Instant settledAt;

    protected Hold() {
        // for JPA
    }

    public Hold(long fromAccountId, long toAccountId, long holdAccountId, long amount, String description,
                Instant expiresAt, long authorizeEntryId) {
        this.fromAccountId = fromAccountId;
        this.toAccountId = toAccountId;
        this.holdAccountId = holdAccountId;
        this.amount = amount;
        this.description = Objects.requireNonNull(description, "description");
        this.expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
        this.authorizeEntryId = authorizeEntryId;
        this.status = HoldStatus.AUTHORIZED;
        this.createdAt = Instant.now();
    }

    /** Records a capture of {@code captured} (the rest went back to the payer in the same entry). */
    public void markCaptured(long captured, long entryId, Instant when) {
        this.status = HoldStatus.CAPTURED;
        this.capturedAmount = captured;
        this.settleEntryId = entryId;
        this.settledAt = when;
    }

    /** Records that the whole amount went back to the payer, by void or by expiry. */
    public void markReleased(HoldStatus finalStatus, long entryId, Instant when) {
        if (finalStatus != HoldStatus.VOIDED && finalStatus != HoldStatus.EXPIRED) {
            throw new IllegalArgumentException("Not a release status: " + finalStatus);
        }
        this.status = finalStatus;
        this.settleEntryId = entryId;
        this.settledAt = when;
    }

    public Long getId() {
        return id;
    }

    public long getFromAccountId() {
        return fromAccountId;
    }

    public long getToAccountId() {
        return toAccountId;
    }

    public long getHoldAccountId() {
        return holdAccountId;
    }

    public long getAmount() {
        return amount;
    }

    public Long getCapturedAmount() {
        return capturedAmount;
    }

    public HoldStatus getStatus() {
        return status;
    }

    public String getDescription() {
        return description;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public long getAuthorizeEntryId() {
        return authorizeEntryId;
    }

    public Long getSettleEntryId() {
        return settleEntryId;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getSettledAt() {
        return settledAt;
    }
}
