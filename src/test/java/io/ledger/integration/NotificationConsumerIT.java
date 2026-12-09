package io.ledger.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;

import io.ledger.TestcontainersConfiguration;
import io.ledger.config.KafkaConsumerConfig;
import io.ledger.dto.NotificationResponse;
import io.ledger.dto.TransferCompletedEvent;
import io.ledger.model.AccountType;
import io.ledger.service.AccountService;
import io.ledger.service.LedgerService;
import io.ledger.service.OutboxPublisher;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;

/**
 * The notification consumer against a real Kafka broker and PostgreSQL (ADR 0017): the happy path
 * through the outbox, a duplicate delivery, a refund, and broken messages ending in the DLT.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class NotificationConsumerIT {

    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private AccountService accountService;

    @Autowired
    private LedgerService ledgerService;

    @Autowired
    private KafkaTemplate<String, String> kafka;

    @Autowired
    private ConsumerFactory<String, String> consumerFactory;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbc;

    @Value("${ledger.outbox.topic}")
    private String topic;

    private TransferTestSupport support;

    @BeforeEach
    void setUp() {
        support = new TransferTestSupport(rest, accountService, ledgerService);
    }

    @Test
    void transferThroughTheOutboxNotifiesBothAccounts() {
        long alice = support.fundedCustomer(1_000);
        long bob = support.createAccount(AccountType.CUSTOMER, "IDR");

        support.transfer(alice, bob, 300);

        // Asynchronous: HTTP -> outbox -> publisher -> Kafka -> consumer -> table.
        await().atMost(TIMEOUT).untilAsserted(() -> {
            assertThat(notifications(bob)).extracting(NotificationResponse::amount, NotificationResponse::message)
                    .containsExactly(tuple(300L, "Received 300 from account " + alice));
            assertThat(notifications(alice)).first()
                    .extracting(NotificationResponse::amount, NotificationResponse::message)
                    .containsExactly(-300L, "Sent 300 to account " + bob);
        });
    }

    @Test
    void sameEventDeliveredTwiceCreatesNotificationsOnce() throws Exception {
        long alice = support.createAccount(AccountType.CUSTOMER, "IDR");
        long bob = support.createAccount(AccountType.CUSTOMER, "IDR");
        UUID duplicated = UUID.randomUUID();
        UUID marker = UUID.randomUUID();
        String payload = completed(alice, bob, 100);

        // Simulate at-least-once delivery: the publisher sent the same event twice.
        send(String.valueOf(alice), duplicated, TransferCompletedEvent.TYPE, payload);
        send(String.valueOf(alice), duplicated, TransferCompletedEvent.TYPE, payload);
        // Same key = same partition = processed after both copies. Once it is in, both are done.
        send(String.valueOf(alice), marker, TransferCompletedEvent.TYPE, completed(alice, bob, 1));
        await().atMost(TIMEOUT).until(() -> rowsFor(marker) == 2);

        assertThat(rowsFor(duplicated)).as("one row for alice, one for bob, despite two deliveries").isEqualTo(2);
        assertThat(notifications(bob)).extracting(NotificationResponse::amount).containsExactly(1L, 100L);
    }

    @Test
    void reversalNotifiesBothAccountsOfTheRefund() {
        long alice = support.fundedCustomer(1_000);
        long bob = support.createAccount(AccountType.CUSTOMER, "IDR");
        long entryId = TransferTestSupport.journalEntryId(support.transfer(alice, bob, 400));

        assertThat(support.reverse(entryId, UUID.randomUUID().toString()).getStatusCode())
                .isEqualTo(HttpStatus.CREATED);

        await().atMost(TIMEOUT).untilAsserted(() -> {
            assertThat(notifications(bob)).extracting(NotificationResponse::message)
                    .contains("Refund of transfer " + entryId + ": returned 400");
            assertThat(notifications(alice)).extracting(NotificationResponse::message)
                    .contains("Refund of transfer " + entryId + ": received 400");
        });
    }

    @Test
    void brokenMessagesGoToTheDeadLetterTopicAndDoNotBlockLaterOnes() throws Exception {
        long alice = support.createAccount(AccountType.CUSTOMER, "IDR");
        long bob = support.createAccount(AccountType.CUSTOMER, "IDR");
        String key = String.valueOf(alice);
        UUID brokenJson = UUID.randomUUID();
        UUID after = UUID.randomUUID();

        send(key, brokenJson, TransferCompletedEvent.TYPE, "this is not json");
        kafka.send(new ProducerRecord<>(topic, key, "{\"no\":\"headers\"}")).get();
        send(key, after, TransferCompletedEvent.TYPE, completed(alice, bob, 5));

        // The good message behind the broken ones on the same partition is still processed.
        await().atMost(TIMEOUT).until(() -> rowsFor(after) == 2);

        // Both broken messages are parked in the DLT with their original key and headers.
        List<ConsumerRecord<String, String>> dead = deadLettersWithKey(key, 2);
        assertThat(dead).extracting(ConsumerRecord::value)
                .containsExactly("this is not json", "{\"no\":\"headers\"}");
        assertThat(header(dead.get(0), OutboxPublisher.EVENT_ID_HEADER)).isEqualTo(brokenJson.toString());
        // The failed attempt rolled back its claim: nothing is recorded as processed.
        assertThat(jdbc.queryForObject("select count(*) from processed_events where event_id = ?",
                Integer.class, brokenJson)).isZero();
    }

    private List<NotificationResponse> notifications(long accountId) {
        ResponseEntity<List<NotificationResponse>> response = rest.exchange("/accounts/{id}/notifications",
                HttpMethod.GET, null, new ParameterizedTypeReference<>() {}, accountId);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return response.getBody();
    }

    private int rowsFor(UUID eventId) {
        return jdbc.queryForObject("select count(*) from account_notifications where event_id = ?",
                Integer.class, eventId);
    }

    private String completed(long from, long to, long amount) throws Exception {
        return objectMapper.writeValueAsString(
                new TransferCompletedEvent(System.nanoTime(), from, to, amount, Instant.now()));
    }

    private void send(String key, UUID eventId, String type, String payload) throws Exception {
        ProducerRecord<String, String> record = new ProducerRecord<>(topic, key, payload);
        record.headers().add(OutboxPublisher.EVENT_ID_HEADER, eventId.toString().getBytes(StandardCharsets.UTF_8));
        record.headers().add(OutboxPublisher.EVENT_TYPE_HEADER, type.getBytes(StandardCharsets.UTF_8));
        kafka.send(record).get();
    }

    private List<ConsumerRecord<String, String>> deadLettersWithKey(String key, int expected) {
        Properties overrides = new Properties();
        overrides.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        List<ConsumerRecord<String, String>> found = new ArrayList<>();
        try (Consumer<String, String> consumer =
                     consumerFactory.createConsumer("dlt-it-" + UUID.randomUUID(), null, null, overrides)) {
            consumer.subscribe(List.of(topic + KafkaConsumerConfig.DLT_SUFFIX));
            await().atMost(TIMEOUT).until(() -> {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(500))) {
                    if (key.equals(record.key())) {
                        found.add(record);
                    }
                }
                return found.size() >= expected;
            });
        }
        return found;
    }

    private static String header(ConsumerRecord<String, String> record, String name) {
        return new String(record.headers().lastHeader(name).value(), StandardCharsets.UTF_8);
    }
}
