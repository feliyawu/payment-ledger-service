package io.ledger.messaging;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import io.ledger.exception.InvalidEventException;
import io.ledger.service.NotificationService;
import io.ledger.service.OutboxPublisher;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;

class TransferNotificationConsumerTest {

    private final NotificationService service = mock(NotificationService.class);
    private final TransferNotificationConsumer consumer = new TransferNotificationConsumer(service);

    @Test
    void passesHeadersAndPayloadToTheService() {
        UUID eventId = UUID.randomUUID();
        ConsumerRecord<String, String> record = record("{\"x\":1}");
        header(record, OutboxPublisher.EVENT_ID_HEADER, eventId.toString());
        header(record, OutboxPublisher.EVENT_TYPE_HEADER, "TransferCompleted");

        consumer.onEvent(record);

        verify(service).handle(eventId, "TransferCompleted", "{\"x\":1}");
    }

    @Test
    void missingEventIdHeaderIsInvalidEvent() {
        ConsumerRecord<String, String> record = record("{}");
        header(record, OutboxPublisher.EVENT_TYPE_HEADER, "TransferCompleted");

        assertThatThrownBy(() -> consumer.onEvent(record)).isInstanceOf(InvalidEventException.class);
        verify(service, never()).handle(any(), anyString(), anyString());
    }

    @Test
    void eventIdThatIsNotAUuidIsInvalidEvent() {
        ConsumerRecord<String, String> record = record("{}");
        header(record, OutboxPublisher.EVENT_ID_HEADER, "abc");
        header(record, OutboxPublisher.EVENT_TYPE_HEADER, "TransferCompleted");

        assertThatThrownBy(() -> consumer.onEvent(record)).isInstanceOf(InvalidEventException.class);
    }

    private static ConsumerRecord<String, String> record(String value) {
        return new ConsumerRecord<>("ledger.events", 0, 0L, "3", value);
    }

    private static void header(ConsumerRecord<String, String> record, String name, String value) {
        record.headers().add(name, value.getBytes(StandardCharsets.UTF_8));
    }
}
