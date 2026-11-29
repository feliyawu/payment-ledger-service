package io.ledger.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import io.ledger.model.OutboxEvent;
import io.ledger.repository.OutboxEventRepository;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

@ExtendWith(MockitoExtension.class)
class OutboxPublisherTest {

    @Mock
    private OutboxEventRepository repository;

    @Mock
    private KafkaTemplate<String, String> kafka;

    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();

    private OutboxPublisher publisher;

    @BeforeEach
    void setUp() {
        publisher = new OutboxPublisher(repository, kafka, meterRegistry, "ledger.events", 10);
    }

    @Test
    @SuppressWarnings("unchecked")
    void sendsEachEventWithKeyAndHeadersThenMarksItPublished() {
        OutboxEvent first = event("1");
        OutboxEvent second = event("2");
        when(repository.lockNextUnpublished(10)).thenReturn(List.of(first, second));
        when(kafka.send(any(ProducerRecord.class))).thenReturn(CompletableFuture.completedFuture(null));

        int published = publisher.publishBatch();

        assertThat(published).isEqualTo(2);
        assertThat(first.getPublishedAt()).isNotNull();
        assertThat(second.getPublishedAt()).isNotNull();

        ArgumentCaptor<ProducerRecord<String, String>> sent = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafka, times(2)).send(sent.capture());
        ProducerRecord<String, String> record = sent.getAllValues().get(0);
        assertThat(record.topic()).isEqualTo("ledger.events");
        assertThat(record.key()).isEqualTo("1");
        assertThat(new String(record.headers().lastHeader(OutboxPublisher.EVENT_ID_HEADER).value(), StandardCharsets.UTF_8))
                .isEqualTo(first.getEventId().toString());
    }

    @Test
    @SuppressWarnings("unchecked")
    void stopsAtFirstFailureSoLaterEventsAreNotPublishedOutOfOrder() {
        OutboxEvent ok = event("1");
        OutboxEvent failing = event("2");
        OutboxEvent later = event("3");
        when(repository.lockNextUnpublished(10)).thenReturn(List.of(ok, failing, later));
        CompletableFuture<SendResult<String, String>> broken = CompletableFuture.failedFuture(new RuntimeException("broker down"));
        when(kafka.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.completedFuture(null))
                .thenReturn(broken);

        int published = publisher.publishBatch();

        assertThat(published).isEqualTo(1);
        assertThat(ok.getPublishedAt()).isNotNull();
        assertThat(failing.getPublishedAt()).isNull();
        assertThat(later.getPublishedAt()).isNull();
        verify(kafka, times(2)).send(any(ProducerRecord.class));
        assertThat(meterRegistry.get("ledger.outbox.publish.failures").counter().count()).isEqualTo(1);
        assertThat(meterRegistry.get("ledger.outbox.published").counter().count()).isEqualTo(1);
    }

    private static OutboxEvent event(String aggregateId) {
        return new OutboxEvent(UUID.randomUUID(), "TransferCompleted", aggregateId, "{}");
    }
}
