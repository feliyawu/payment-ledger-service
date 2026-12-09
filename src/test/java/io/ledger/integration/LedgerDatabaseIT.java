package io.ledger.integration;

import io.ledger.TestcontainersConfiguration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Proves the ledger rules hold in the database itself, even when application code is bypassed.
 * Uses plain SQL on purpose.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class LedgerDatabaseIT {

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private TransactionTemplate transaction;

    private long systemAccount;
    private long customerAccount;

    @BeforeEach
    void createAccounts() {
        systemAccount = insertAccount("SYSTEM");
        customerAccount = insertAccount("CUSTOMER");
    }

    @Test
    void balancedEntryCommitsAndBalanceIsDerivedFromLines() {
        postInOneTransaction(-10_000, 10_000);

        assertThat(balanceOf(customerAccount)).isEqualTo(10_000);
        assertThat(balanceOf(systemAccount)).isEqualTo(-10_000);
    }

    @Test
    void unbalancedEntryIsRejectedAtCommit() {
        assertThatThrownBy(() -> postInOneTransaction(-10_000, 9_999))
                .hasStackTraceContaining("unbalanced");

        assertThat(balanceOf(customerAccount)).isZero();
    }

    @Test
    void entryWithSingleLineIsRejectedAtCommit() {
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            long entryId = insertEntry();
            insertLine(entryId, customerAccount, 10_000);
        })).hasStackTraceContaining("unbalanced");
    }

    @Test
    void entryWithoutLinesIsRejectedAtCommit() {
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> insertEntry()))
                .hasStackTraceContaining("unbalanced");
    }

    @Test
    void zeroAmountIsRejected() {
        assertThatThrownBy(() -> postInOneTransaction(0, 0))
                .hasStackTraceContaining("ledger_lines_amount_nonzero");
    }

    @Test
    void ledgerLinesCannotBeUpdatedOrDeleted() {
        long entryId = postInOneTransaction(-10_000, 10_000);

        assertThatThrownBy(() -> jdbc.update(
                "UPDATE ledger_lines SET amount = 1 WHERE journal_entry_id = ?", entryId))
                .hasStackTraceContaining("append-only");
        assertThatThrownBy(() -> jdbc.update(
                "DELETE FROM ledger_lines WHERE journal_entry_id = ?", entryId))
                .hasStackTraceContaining("append-only");
        assertThatThrownBy(() -> jdbc.execute("TRUNCATE ledger_lines"))
                .hasStackTraceContaining("append-only");
    }

    @Test
    void journalEntriesCannotBeUpdatedOrDeleted() {
        long entryId = postInOneTransaction(-10_000, 10_000);

        assertThatThrownBy(() -> jdbc.update(
                "UPDATE journal_entries SET description = 'changed' WHERE id = ?", entryId))
                .hasStackTraceContaining("append-only");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM journal_entries WHERE id = ?", entryId))
                .hasStackTraceContaining("append-only");
    }

    private long postInOneTransaction(long systemAmount, long customerAmount) {
        return transaction.execute(status -> {
            long entryId = insertEntry();
            insertLine(entryId, systemAccount, systemAmount);
            insertLine(entryId, customerAccount, customerAmount);
            return entryId;
        });
    }

    private long insertAccount(String type) {
        return jdbc.queryForObject(
                "INSERT INTO accounts (name, type, currency) VALUES ('test', ?, 'IDR') RETURNING id",
                Long.class, type);
    }

    private long insertEntry() {
        return jdbc.queryForObject(
                "INSERT INTO journal_entries (description) VALUES ('test') RETURNING id", Long.class);
    }

    private void insertLine(long entryId, long accountId, long amount) {
        // balance_after is not what these tests check (they test the triggers), so any value will do.
        jdbc.update("INSERT INTO ledger_lines (journal_entry_id, account_id, amount, balance_after) VALUES (?, ?, ?, 0)",
                entryId, accountId, amount);
    }

    private long balanceOf(long accountId) {
        return jdbc.queryForObject(
                "SELECT coalesce(sum(amount), 0) FROM ledger_lines WHERE account_id = ?", Long.class, accountId);
    }
}
