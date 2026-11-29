package io.ledger.service;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;

import io.ledger.model.OutboxEvent;
import io.ledger.repository.OutboxEventRepository;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Polls the outbox and publishes to Kafka (ADR 0010). Delivery is at-least-once: if the app
 * dies after Kafka accepted a message but before the commit, the message is sent again later.
 * Consumers deduplicate on the {@code eventId} header.
 */
@Component
@ConditionalOnProperty(name = "ledger.outbox.publisher.enabled", havingValue = "true", matchIfMissing = true)
public class OutboxPublisher {

    public static final String EVENT_ID_HEADER = "eventId";
    public static final String EVENT_TYPE_HEADER = "eventType";

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);

    private final OutboxEventRepository repository;
    private final KafkaTemplate<String, String> kafka;
    private final String topic;
    private final int batchSize;
    private final Counter publishedCounter;
    private final Counter failureCounter;

    public OutboxPublisher(
            OutboxEventRepository repository,
            KafkaTemplate<String, String> kafka,
            MeterRegistry meterRegistry,
            @Value("${ledger.outbox.topic:ledger.events}") String topic,
            @Value("${ledger.outbox.batch-size:100}") int batchSize) {
        this.repository = repository;
        this.kafka = kafka;
        this.topic = topic;
        this.batchSize = batchSize;
        this.publishedCounter = meterRegistry.counter("ledger.outbox.published");
        this.failureCounter = meterRegistry.counter("ledger.outbox.publish.failures");
    }

    /**
     * Publishes one batch, oldest first. Stops at the first failure so later events are not
     * published ahead of an earlier one; events sent before the failure are still marked.
     *
     * @return number of events published
     */
    @Scheduled(fixedDelayString = "${ledger.outbox.poll-interval-ms:500}")
    @Transactional
    public int publishBatch() {
        List<OutboxEvent> batch = repository.lockNextUnpublished(batchSize);
        int published = 0;
        for (OutboxEvent event : batch) {
            try {
                send(event);
            } catch (Exception e) {
                log.warn("Outbox event {} not published, will retry: {}", event.getEventId(), e.toString());
                failureCounter.increment();
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                break;
            }
            event.markPublished(Instant.now());
            published++;
        }
        publishedCounter.increment(published);
        return published;
    }

    private void send(OutboxEvent event) throws Exception {
        ProducerRecord<String, String> record =
                new ProducerRecord<>(topic, event.getAggregateId(), event.getPayload());
        record.headers().add(EVENT_ID_HEADER, event.getEventId().toString().getBytes(StandardCharsets.UTF_8));
        record.headers().add(EVENT_TYPE_HEADER, event.getEventType().getBytes(StandardCharsets.UTF_8));
        // Wait for the broker's acknowledgement before marking the row as published.
        kafka.send(record).get(10, TimeUnit.SECONDS);
    }
}
