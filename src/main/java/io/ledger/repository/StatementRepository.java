package io.ledger.repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Read-only queries for account statements (ADR 0018). Plain SQL: a statement is a joined,
 * paged projection, not entities.
 */
@Repository
public class StatementRepository {

    /** One statement row: a ledger line plus the description of its journal entry. */
    public record StatementRow(
            long lineId, long journalEntryId, long amount, long balanceAfter, String description, Instant createdAt) {
    }

    private final JdbcClient jdbc;

    public StatementRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Up to {@code limit} lines of the account with an id below {@code beforeLineId}, newest first.
     * Keyset pagination: "WHERE id < cursor" is an index range scan however deep the page is.
     */
    public List<StatementRow> linesBefore(long accountId, long beforeLineId, int limit) {
        return jdbc.sql("""
                        SELECT l.id, l.journal_entry_id, l.amount, l.balance_after, e.description, l.created_at
                          FROM ledger_lines l
                          JOIN journal_entries e ON e.id = l.journal_entry_id
                         WHERE l.account_id = :accountId
                           AND l.id < :beforeLineId
                         ORDER BY l.id DESC
                         LIMIT :limit
                        """)
                .param("accountId", accountId)
                .param("beforeLineId", beforeLineId)
                .param("limit", limit)
                .query((rs, row) -> new StatementRow(
                        rs.getLong("id"),
                        rs.getLong("journal_entry_id"),
                        rs.getLong("amount"),
                        rs.getLong("balance_after"),
                        rs.getString("description"),
                        rs.getTimestamp("created_at").toInstant()))
                .list();
    }

    /** Balance after the account's newest line at or before {@code asOf}; empty if it had none yet. */
    public Optional<Long> balanceAsOf(long accountId, Instant asOf) {
        return jdbc.sql("""
                        SELECT balance_after
                          FROM ledger_lines
                         WHERE account_id = :accountId
                           AND created_at <= :asOf
                         ORDER BY created_at DESC, id DESC
                         LIMIT 1
                        """)
                .param("accountId", accountId)
                .param("asOf", Timestamp.from(asOf))
                .query(Long.class)
                .optional();
    }
}
