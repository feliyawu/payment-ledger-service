package io.ledger.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.hibernate.annotations.Immutable;

/** Links a payer account to its HOLD sub-account (ADR 0019). */
@Entity
@Immutable
@Table(name = "hold_accounts")
public class HoldAccount {

    @Id
    @Column(name = "account_id")
    private Long accountId;

    @Column(name = "hold_account_id", nullable = false, updatable = false)
    private Long holdAccountId;

    protected HoldAccount() {
        // for JPA
    }

    public HoldAccount(long accountId, long holdAccountId) {
        this.accountId = accountId;
        this.holdAccountId = holdAccountId;
    }

    public Long getAccountId() {
        return accountId;
    }

    public Long getHoldAccountId() {
        return holdAccountId;
    }
}
