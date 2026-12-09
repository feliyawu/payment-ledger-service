package io.ledger.service;

import static io.ledger.TestCallers.ADMIN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import io.ledger.dto.LineResponse;
import io.ledger.dto.TransferCompletedEvent;
import io.ledger.dto.TransferReversedEvent;
import io.ledger.exception.InvalidEventException;
import io.ledger.exception.NotFoundException;
import io.ledger.model.AccountNotification;
import io.ledger.repository.AccountNotificationRepository;
import io.ledger.repository.AccountRepository;
import io.ledger.repository.ProcessedEventRepository;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class NotificationServiceTest {

    private static final UUID EVENT_ID = UUID.fromString("00000000-0000-0000-0000-000000000042");
    private static final Instant NOW = Instant.parse("2026-12-09T03:00:00Z");

    @Mock
    private ProcessedEventRepository processedEvents;

    @Mock
    private AccountNotificationRepository notifications;

    @Mock
    private AccountRepository accounts;

    @Mock
    private AccessPolicy accessPolicy;

    private final ObjectMapper json = JsonMapper.builder().findAndAddModules().build();
    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private NotificationService service;

    @BeforeEach
    void setUp() {
        service = new NotificationService(processedEvents, notifications, accounts, json, accessPolicy, meterRegistry);
    }

    @Test
    void transferCompletedNotifiesSenderAndReceiver() throws Exception {
        when(processedEvents.claim(NotificationService.CONSUMER, EVENT_ID)).thenReturn(1);
        String payload = json.writeValueAsString(new TransferCompletedEvent(42L, 3, 7, 5_000, NOW));

        boolean handled = service.handle(EVENT_ID, TransferCompletedEvent.TYPE, payload);

        assertThat(handled).isTrue();
        assertThat(saved())
                .extracting(AccountNotification::getAccountId, AccountNotification::getAmount,
                        AccountNotification::getMessage, AccountNotification::getJournalEntryId)
                .containsExactly(
                        tuple(3L, -5_000L, "Sent 5000 to account 7", 42L),
                        tuple(7L, 5_000L, "Received 5000 from account 3", 42L));
        assertThat(count("processed")).isEqualTo(1.0);
    }

    @Test
    void transferReversedNotifiesEveryLine() throws Exception {
        when(processedEvents.claim(NotificationService.CONSUMER, EVENT_ID)).thenReturn(1);
        TransferReversedEvent event = new TransferReversedEvent(57L, 42L,
                List.of(new LineResponse(3, 5_000), new LineResponse(7, -5_000)), NOW);

        service.handle(EVENT_ID, TransferReversedEvent.TYPE, json.writeValueAsString(event));

        assertThat(saved())
                .extracting(AccountNotification::getAccountId, AccountNotification::getAmount,
                        AccountNotification::getMessage)
                .containsExactly(
                        tuple(3L, 5_000L, "Refund of transfer 42: received 5000"),
                        tuple(7L, -5_000L, "Refund of transfer 42: returned 5000"));
    }

    @Test
    void duplicateEventWritesNothing() throws Exception {
        when(processedEvents.claim(NotificationService.CONSUMER, EVENT_ID)).thenReturn(0);
        String payload = json.writeValueAsString(new TransferCompletedEvent(42L, 3, 7, 5_000, NOW));

        boolean handled = service.handle(EVENT_ID, TransferCompletedEvent.TYPE, payload);

        assertThat(handled).isFalse();
        verify(notifications, never()).saveAll(any());
        assertThat(count("duplicate")).isEqualTo(1.0);
    }

    @Test
    void unknownEventTypeIsClaimedButCreatesNoNotifications() {
        when(processedEvents.claim(NotificationService.CONSUMER, EVENT_ID)).thenReturn(1);

        boolean handled = service.handle(EVENT_ID, "AccountFrozen", "{}");

        assertThat(handled).isTrue();
        assertThat(saved()).isEmpty();
        assertThat(count("skipped")).isEqualTo(1.0);
    }

    @Test
    void malformedPayloadIsInvalidEvent() {
        when(processedEvents.claim(NotificationService.CONSUMER, EVENT_ID)).thenReturn(1);

        assertThatThrownBy(() -> service.handle(EVENT_ID, TransferCompletedEvent.TYPE, "not json"))
                .isInstanceOf(InvalidEventException.class);
        verify(notifications, never()).saveAll(any());
    }

    @Test
    void payloadWithoutJournalEntryIdIsInvalidEvent() {
        when(processedEvents.claim(NotificationService.CONSUMER, EVENT_ID)).thenReturn(1);

        assertThatThrownBy(() -> service.handle(EVENT_ID, TransferCompletedEvent.TYPE, "{\"amount\":5}"))
                .isInstanceOf(InvalidEventException.class);
    }

    @Test
    void listingNotificationsOfUnknownAccountIs404() {
        when(accounts.existsById(99L)).thenReturn(false);

        assertThatThrownBy(() -> service.forAccount(ADMIN, 99L, 50)).isInstanceOf(NotFoundException.class);
    }

    @SuppressWarnings("unchecked")
    private List<AccountNotification> saved() {
        ArgumentCaptor<List<AccountNotification>> captor = ArgumentCaptor.forClass(List.class);
        verify(notifications).saveAll(captor.capture());
        return captor.getValue();
    }

    private double count(String result) {
        return meterRegistry.counter("ledger.notifications.events", "result", result).count();
    }
}
