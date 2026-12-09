package io.ledger.model;

/**
 * Kind of account. Decides which balance rules apply (see CLAUDE.md domain rules).
 *
 * <p>Each constant must state its rules in its constructor, so adding a new type
 * does not compile until someone decides them explicitly.
 */
public enum AccountType {

    /** A user's wallet. Can never spend more than it holds. */
    CUSTOMER(false),

    /**
     * Internal platform account, e.g. money entering or leaving the system.
     * Goes negative by design: its balance mirrors money that came from outside the ledger.
     */
    SYSTEM(true),

    /**
     * Money reserved by holds of one payer account (ADR 0019). Created automatically by
     * {@code HoldService}, never through the API, and only {@code HoldService} moves money in or out.
     */
    HOLD(false);

    private final boolean allowsNegativeBalance;

    AccountType(boolean allowsNegativeBalance) {
        this.allowsNegativeBalance = allowsNegativeBalance;
    }

    public boolean allowsNegativeBalance() {
        return allowsNegativeBalance;
    }
}
