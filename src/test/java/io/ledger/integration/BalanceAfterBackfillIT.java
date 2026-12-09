package io.ledger.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import javax.sql.DataSource;

import io.ledger.TestcontainersConfiguration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * V11 backfills balance_after for ledger lines that existed before it (ADR 0018). The app's own
 * schema is migrated while still empty, so this test migrates a separate schema to V10, writes some
 * history, then applies V11 and checks the running balances and that the append-only trigger is back.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class BalanceAfterBackfillIT {

    private static final String SCHEMA = "backfill_v11";

    @Autowired
    private DataSource dataSource;

    @Autowired
    private TransactionTemplate transactions;

    @Test
    void backfillsRunningBalancePerAccountAndKeepsLedgerAppendOnly() {
        flyway("10").migrate();
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);

        long system = jdbc.queryForObject("INSERT INTO " + SCHEMA + ".accounts (name, type, currency) "
                + "VALUES ('sys', 'SYSTEM', 'IDR') RETURNING id", Long.class);
        long alice = jdbc.queryForObject("INSERT INTO " + SCHEMA + ".accounts (name, type, currency) "
                + "VALUES ('alice', 'CUSTOMER', 'IDR') RETURNING id", Long.class);
        long bob = jdbc.queryForObject("INSERT INTO " + SCHEMA + ".accounts (name, type, currency) "
                + "VALUES ('bob', 'CUSTOMER', 'IDR') RETURNING id", Long.class);
        entry(jdbc, system, -1_000, alice, 1_000);
        entry(jdbc, alice, -300, bob, 300);
        entry(jdbc, bob, -100, alice, 100);

        flyway("11").migrate();

        assertThat(balancesAfter(jdbc, alice)).containsExactly(1_000L, 700L, 800L);
        assertThat(balancesAfter(jdbc, bob)).containsExactly(300L, 200L);
        assertThat(balancesAfter(jdbc, system)).containsExactly(-1_000L);
        assertThatThrownBy(() -> jdbc.update("UPDATE " + SCHEMA + ".ledger_lines SET amount = 1"))
                .hasMessageContaining("append-only");
    }

    private void entry(JdbcTemplate jdbc, long from, long fromAmount, long to, long toAmount) {
        // One transaction per entry: the "balanced entry" trigger is checked at COMMIT.
        transactions.executeWithoutResult(status -> {
            // The V3 trigger functions use unqualified table names, resolved via search_path at
            // run time. Point it at this schema, or they would check public.ledger_lines instead.
            jdbc.execute("SET LOCAL search_path TO " + SCHEMA);
            long entryId = jdbc.queryForObject(
                    "INSERT INTO " + SCHEMA + ".journal_entries (description) VALUES ('t') RETURNING id", Long.class);
            jdbc.update("INSERT INTO " + SCHEMA + ".ledger_lines (journal_entry_id, account_id, amount) VALUES (?, ?, ?)",
                    entryId, from, fromAmount);
            jdbc.update("INSERT INTO " + SCHEMA + ".ledger_lines (journal_entry_id, account_id, amount) VALUES (?, ?, ?)",
                    entryId, to, toAmount);
        });
    }

    private static List<Long> balancesAfter(JdbcTemplate jdbc, long accountId) {
        return jdbc.queryForList("SELECT balance_after FROM " + SCHEMA + ".ledger_lines WHERE account_id = ? ORDER BY id",
                Long.class, accountId);
    }

    private Flyway flyway(String target) {
        return Flyway.configure()
                .dataSource(dataSource)
                .schemas(SCHEMA)
                .locations("classpath:db/migration")
                .target(target)
                .load();
    }
}
