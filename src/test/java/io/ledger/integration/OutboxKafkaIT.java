package io.ledger.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;

import io.ledger.TestcontainersConfiguration;
import io.ledger.dto.TransferCompletedEvent;
import io.ledger.model.AccountType;
import io.ledger.service.AccountService;
import io.ledger.service.LedgerService;
import io.ledger.service.OutboxPublisher;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.ConsumerFactory;

/** End to end: transfer over HTTP -> outbox row -> poller -> real Kafka broker -> test consumer. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class OutboxKafkaIT {

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private AccountService accountService;

    @Autowired
    private LedgerService ledgerService;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ConsumerFactory<String, String> consumerFactory;

    @Autowired
    private ObjectMapper objectMapper;

    @Value("${ledger.outbox.topic}")
    private String topic;

    private TransferTestSupport support;
    private Consumer<String, String> consumer;

    @BeforeEach
    void setUp() {
        support = new TransferTestSupport(rest, accountService, ledgerService);
        Properties overrides = new Properties();
        overrides.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        consumer = consumerFactory.createConsumer("outbox-it-" + UUID.randomUUID(), null, null, overrides);
        consumer.subscribe(List.of(topic));
    }

    @AfterEach
    void tearDown() {
        consumer.close();
    }

    @Test
    void committedTransferIsPublishedToKafkaWithEventIdHeader() throws Exception {
        long alice = support.fundedCustomer(1_000);
        long bob = support.createAccount(AccountType.CUSTOMER, "IDR");

        ResponseEntity<String> response = support.transfer(alice, bob, 300);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long journalEntryId = objectMapper.readTree(response.getBody()).get("journalEntryId").asLong();

        ConsumerRecord<String, String> record = awaitEventFor(journalEntryId);

        assertThat(record.key()).isEqualTo(String.valueOf(alice));
        assertThat(header(record, OutboxPublisher.EVENT_TYPE_HEADER)).isEqualTo(TransferCompletedEvent.TYPE);
        TransferCompletedEvent event = objectMapper.readValue(record.value(), TransferCompletedEvent.class);
        assertThat(event).extracting(TransferCompletedEvent::fromAccountId, TransferCompletedEvent::toAccountId,
                        TransferCompletedEvent::amount)
                .containsExactly(alice, bob, 300L);

        // Kafka acknowledges before the publisher commits published_at, so wait for the commit.
        String eventId = header(record, OutboxPublisher.EVENT_ID_HEADER);
        await().atMost(Duration.ofSeconds(10)).until(() -> jdbc.queryForObject(
                "select published_at is not null from outbox_events where event_id = ?::uuid",
                Boolean.class, eventId));
    }

    @Test
    void rejectedTransferWritesNoEvent() {
        long alice = support.createAccount(AccountType.CUSTOMER, "IDR");   // balance 0
        long bob = support.createAccount(AccountType.CUSTOMER, "IDR");

        ResponseEntity<String> response = support.transfer(alice, bob, 300);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        Integer events = jdbc.queryForObject(
                "select count(*) from outbox_events where aggregate_id = ?", Integer.class, String.valueOf(alice));
        assertThat(events).isZero();
    }

    private ConsumerRecord<String, String> awaitEventFor(long journalEntryId) {
        List<ConsumerRecord<String, String>> matches = new ArrayList<>();
        await().atMost(Duration.ofSeconds(30)).until(() -> {
            for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(500))) {
                if (journalEntryIdOf(record) == journalEntryId) {
                    matches.add(record);
                }
            }
            return !matches.isEmpty();
        });
        return matches.get(0);
    }

    /**
     * The topic is shared with other tests in the same Kafka container, and NotificationConsumerIT
     * deliberately sends broken messages to it. Treat anything that is not a transfer event as "not ours"
     * instead of failing, so the result does not depend on test order.
     */
    private long journalEntryIdOf(ConsumerRecord<String, String> record) {
        try {
            JsonNode id = objectMapper.readTree(record.value()).get("journalEntryId");
            return id != null && id.canConvertToLong() ? id.asLong() : -1;
        } catch (JsonProcessingException notJson) {
            return -1;
        }
    }

    private static String header(ConsumerRecord<String, String> record, String name) {
        return new String(record.headers().lastHeader(name).value(), StandardCharsets.UTF_8);
    }
}
