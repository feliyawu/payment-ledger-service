package io.ledger.model;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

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

/** The result of one reconciliation: how many accounts were checked and which ones disagreed. */
@Entity
@Immutable
@Table(name = "reconciliation_runs")
public class ReconciliationRun {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "started_at", nullable = false, updatable = false)
    private Instant startedAt;

    @Column(name = "finished_at", nullable = false, updatable = false)
    private Instant finishedAt;

    @Column(name = "accounts_checked", nullable = false, updatable = false)
    private int accountsChecked;

    @Column(name = "mismatch_count", nullable = false, updatable = false)
    private int mismatchCount;

    @OneToMany(mappedBy = "run", cascade = CascadeType.PERSIST)
    @OrderBy("accountId")
    private List<ReconciliationMismatch> mismatches = new ArrayList<>();

    protected ReconciliationRun() {
        // for JPA
    }

    public ReconciliationRun(Instant startedAt, Instant finishedAt, int accountsChecked) {
        this.startedAt = startedAt;
        this.finishedAt = finishedAt;
        this.accountsChecked = accountsChecked;
    }

    public void addMismatch(long accountId, long cachedBalance, long derivedBalance) {
        mismatches.add(new ReconciliationMismatch(this, accountId, cachedBalance, derivedBalance));
        mismatchCount = mismatches.size();
    }

    public Long getId() {
        return id;
    }

    public Instant getStartedAt() {
        return startedAt;
    }

    public Instant getFinishedAt() {
        return finishedAt;
    }

    public int getAccountsChecked() {
        return accountsChecked;
    }

    public int getMismatchCount() {
        return mismatchCount;
    }

    public List<ReconciliationMismatch> getMismatches() {
        return Collections.unmodifiableList(mismatches);
    }
}
