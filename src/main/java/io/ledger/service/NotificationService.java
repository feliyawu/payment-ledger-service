package io.ledger.service;

import java.util.List;
import java.util.UUID;

import io.ledger.dto.LineResponse;
import io.ledger.dto.NotificationResponse;
import io.ledger.dto.TransferCompletedEvent;
import io.ledger.dto.TransferReversedEvent;
import io.ledger.exception.InvalidEventException;
import io.ledger.exception.NotFoundException;
import io.ledger.model.AccountNotification;
import io.ledger.model.Caller;
import io.ledger.repository.AccountNotificationRepository;
import io.ledger.repository.AccountRepository;
import io.ledger.repository.ProcessedEventRepository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Turns ledger events from Kafka into per-account notifications, exactly once per event even
 * though Kafka delivers at least once (ADR 0017). Notifications are a read model: they never
 * touch balances or ledger lines.
 */
@Service
public class NotificationService {

    /** Name under which this consumer records handled events in {@code processed_events}. */
    static final String CONSUMER = "notifications";

    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);

    private final ProcessedEventRepository processedEvents;
    private final AccountNotificationRepository notifications;
    private final AccountRepository accounts;
    private final ObjectMapper objectMapper;
    private final AccessPolicy accessPolicy;
    private final Counter processedCounter;
    private final Counter duplicateCounter;
    private final Counter skippedCounter;

    public NotificationService(
            ProcessedEventRepository processedEvents,
            AccountNotificationRepository notifications,
            AccountRepository accounts,
            ObjectMapper objectMapper,
            AccessPolicy accessPolicy,
            MeterRegistry meterRegistry) {
        this.processedEvents = processedEvents;
        this.notifications = notifications;
        this.accounts = accounts;
        this.objectMapper = objectMapper;
        this.accessPolicy = accessPolicy;
        this.processedCounter = eventCounter(meterRegistry, "processed");
        this.duplicateCounter = eventCounter(meterRegistry, "duplicate");
        this.skippedCounter = eventCounter(meterRegistry, "skipped");
    }

    /**
     * Handles one event. Claim and notifications are ONE transaction:
     * <ul>
     *   <li>both commit: the event is done; a redelivery hits the claim and is skipped</li>
     *   <li>anything throws: both roll back; the redelivery runs everything again</li>
     * </ul>
     *
     * @return {@code true} if the event was handled now, {@code false} if it was a duplicate
     */
    @Transactional
    public boolean handle(UUID eventId, String eventType, String payload) {
        // 1. Claim first. A duplicate stops here and writes nothing.
        if (processedEvents.claim(CONSUMER, eventId) == 0) {
            log.info("Event {} already handled, skipping duplicate", eventId);
            duplicateCounter.increment();
            return false;
        }

        // 2. Build the notifications for this event type.
        List<AccountNotification> created = switch (eventType) {
            case TransferCompletedEvent.TYPE -> forCompleted(eventId, read(payload, TransferCompletedEvent.class));
            case TransferReversedEvent.TYPE -> forReversed(eventId, read(payload, TransferReversedEvent.class));
            default -> {
                // A newer producer may add event types. Skip them instead of failing, but keep
                // the claim so a redelivery is skipped too.
                log.info("Event {} has type {} which this consumer ignores", eventId, eventType);
                skippedCounter.increment();
                yield List.of();
            }
        };

        // 3. Save. Commits together with the claim from step 1.
        notifications.saveAll(created);
        processedCounter.increment();
        return true;
    }

    @Transactional(readOnly = true)
    public List<NotificationResponse> forAccount(Caller caller, long accountId, int limit) {
        accessPolicy.requireCanRead(caller, accountId);
        if (!accounts.existsById(accountId)) {
            throw new NotFoundException("Account", accountId);
        }
        return notifications.findByAccountIdOrderByIdDesc(accountId, PageRequest.of(0, limit)).stream()
                .map(n -> new NotificationResponse(n.getId(), n.getAccountId(), n.getJournalEntryId(),
                        n.getAmount(), n.getMessage(), n.getCreatedAt()))
                .toList();
    }

    private static List<AccountNotification> forCompleted(UUID eventId, TransferCompletedEvent event) {
        if (event.journalEntryId() == null || event.amount() <= 0) {
            throw new InvalidEventException("TransferCompleted " + eventId + " is missing journalEntryId or amount");
        }
        long entry = event.journalEntryId();
        long amount = event.amount();
        return List.of(
                new AccountNotification(event.fromAccountId(), eventId, entry, -amount,
                        "Sent " + amount + " to account " + event.toAccountId()),
                new AccountNotification(event.toAccountId(), eventId, entry, amount,
                        "Received " + amount + " from account " + event.fromAccountId()));
    }

    private static List<AccountNotification> forReversed(UUID eventId, TransferReversedEvent event) {
        if (event.journalEntryId() == null || event.lines() == null || event.lines().isEmpty()) {
            throw new InvalidEventException("TransferReversed " + eventId + " is missing journalEntryId or lines");
        }
        long entry = event.journalEntryId();
        long original = event.reversesEntryId();
        return event.lines().stream()
                .map(line -> new AccountNotification(line.accountId(), eventId, entry, line.amount(),
                        reversalMessage(line, original)))
                .toList();
    }

    private static String reversalMessage(LineResponse line, long originalEntryId) {
        String verb = line.amount() > 0 ? "received" : "returned";
        return "Refund of transfer " + originalEntryId + ": " + verb + " " + Math.abs(line.amount());
    }

    private <T> T read(String payload, Class<T> type) {
        try {
            return objectMapper.readValue(payload, type);
        } catch (JsonProcessingException e) {
            throw new InvalidEventException("Payload is not a valid " + type.getSimpleName(), e);
        }
    }

    private static Counter eventCounter(MeterRegistry registry, String result) {
        return Counter.builder("ledger.notifications.events")
                .description("Kafka events seen by the notification consumer, by result")
                .tag("result", result)
                .register(registry);
    }
}
