package io.ledger.repository;

import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Remembers which Kafka events a consumer has already handled (ADR 0017). Plain SQL: we only ever
 * need "insert if absent", never an entity.
 */
@Repository
public class ProcessedEventRepository {

    private final JdbcClient jdbc;

    public ProcessedEventRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Claims an event for a consumer. Returns 1 the first time, 0 if it was already handled.
     *
     * <p>{@code MANDATORY}: the claim only means something if it commits or rolls back together
     * with the consumer's side effect. Same trick as {@code IdempotencyRecordRepository#insertIfAbsent}:
     * a concurrent duplicate waits on the primary key until the first transaction ends.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public int claim(String consumer, UUID eventId) {
        return jdbc.sql("""
                        INSERT INTO processed_events (consumer, event_id)
                        VALUES (:consumer, :eventId)
                        ON CONFLICT (consumer, event_id) DO NOTHING
                        """)
                .param("consumer", consumer)
                .param("eventId", eventId)
                .update();
    }
}
