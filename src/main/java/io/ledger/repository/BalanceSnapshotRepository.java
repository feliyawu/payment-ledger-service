package io.ledger.repository;

import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Read-only queries for reconciliation. Plain SQL instead of JPA: we need an aggregate over a
 * range of accounts, not entities.
 */
@Repository
public class BalanceSnapshotRepository {

    /** Cached and derived balance of one account, read in the same statement. */
    public record BalanceSnapshot(long accountId, long cachedBalance, long derivedBalance) {

        public boolean matches() {
            return cachedBalance == derivedBalance;
        }
    }

    public record IdRange(long minId, long maxId) {
    }

    private final JdbcClient jdbc;

    public BalanceSnapshotRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Smallest and largest account id, or {@code null} when there are no accounts. */
    public IdRange accountIdRange() {
        return jdbc.sql("select min(id) as min_id, max(id) as max_id from accounts")
                .query((rs, n) -> rs.getObject("min_id") == null
                        ? null
                        : new IdRange(rs.getLong("min_id"), rs.getLong("max_id")))
                .single();
    }

    /**
     * One statement, so PostgreSQL gives it one consistent snapshot: a transfer that commits
     * meanwhile is either fully visible (balance and lines) or not at all. Two separate queries
     * could see the balance before a transfer and the lines after it, and report a false mismatch.
     */
    public List<BalanceSnapshot> snapshot(long fromId, long toId) {
        return jdbc.sql("""
                        select a.id, a.balance, coalesce(sum(l.amount), 0) as derived
                          from accounts a
                          left join ledger_lines l on l.account_id = a.id
                         where a.id between :fromId and :toId
                         group by a.id, a.balance
                        """)
                .param("fromId", fromId)
                .param("toId", toId)
                .query((rs, n) -> new BalanceSnapshot(rs.getLong("id"), rs.getLong("balance"), rs.getLong("derived")))
                .list();
    }
}
