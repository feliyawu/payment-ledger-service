package io.ledger.messaging;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import io.ledger.exception.InvalidEventException;
import io.ledger.service.NotificationService;
import io.ledger.service.OutboxPublisher;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Kafka entry point for notifications (ADR 0017). Like a REST controller it stays thin: read the
 * headers, hand over to {@link NotificationService}.
 *
 * <p>Spring commits the Kafka offset only after this method returns (ack-mode RECORD), which is
 * after the service's DB transaction committed. A crash in between means a redelivery, which the
 * service recognises as a duplicate.
 */
@Component
@ConditionalOnProperty(name = "ledger.notifications.consumer.enabled", havingValue = "true", matchIfMissing = true)
public class TransferNotificationConsumer {

    private final NotificationService notificationService;

    public TransferNotificationConsumer(NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    @KafkaListener(
            topics = "${ledger.outbox.topic:ledger.events}",
            groupId = "${ledger.notifications.consumer-group:ledger-notifications}")
    public void onEvent(ConsumerRecord<String, String> record) {
        UUID eventId = parseEventId(header(record, OutboxPublisher.EVENT_ID_HEADER));
        String eventType = header(record, OutboxPublisher.EVENT_TYPE_HEADER);
        notificationService.handle(eventId, eventType, record.value());
    }

    static String header(ConsumerRecord<String, String> record, String name) {
        Header header = record.headers().lastHeader(name);
        if (header == null || header.value() == null) {
            throw new InvalidEventException("Message at " + record.topic() + "-" + record.partition() + "@"
                    + record.offset() + " has no " + name + " header");
        }
        return new String(header.value(), StandardCharsets.UTF_8);
    }

    static UUID parseEventId(String value) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            throw new InvalidEventException("eventId header is not a UUID: " + value, e);
        }
    }
}
