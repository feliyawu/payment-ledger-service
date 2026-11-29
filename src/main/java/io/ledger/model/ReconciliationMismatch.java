package io.ledger.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import org.hibernate.annotations.Immutable;

/** One account whose cached balance disagreed with the sum of its ledger lines. */
@Entity
@Immutable
@Table(name = "reconciliation_mismatches")
public class ReconciliationMismatch {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "run_id", nullable = false, updatable = false)
    private ReconciliationRun run;

    @Column(name = "account_id", nullable = false, updatable = false)
    private long accountId;

    @Column(name = "cached_balance", nullable = false, updatable = false)
    private long cachedBalance;

    @Column(name = "derived_balance", nullable = false, updatable = false)
    private long derivedBalance;

    protected ReconciliationMismatch() {
        // for JPA
    }

    ReconciliationMismatch(ReconciliationRun run, long accountId, long cachedBalance, long derivedBalance) {
        this.run = run;
        this.accountId = accountId;
        this.cachedBalance = cachedBalance;
        this.derivedBalance = derivedBalance;
    }

    public long getAccountId() {
        return accountId;
    }

    public long getCachedBalance() {
        return cachedBalance;
    }

    public long getDerivedBalance() {
        return derivedBalance;
    }
}
