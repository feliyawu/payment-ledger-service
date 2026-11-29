package io.ledger.repository;

import java.util.List;

import io.ledger.model.OutboxEvent;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OutboxEventRepository extends JpaRepository<OutboxEvent, Long> {

    /**
     * Oldest unpublished events, locked for this transaction. {@code SKIP LOCKED} lets several
     * app instances poll at once: each takes rows nobody else holds instead of waiting.
     */
    @Query(value = """
            select * from outbox_events
             where published_at is null
             order by id
             limit :limit
             for update skip locked
            """, nativeQuery = true)
    List<OutboxEvent> lockNextUnpublished(@Param("limit") int limit);

    long countByPublishedAtIsNull();
}
