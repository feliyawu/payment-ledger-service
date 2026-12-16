package io.ledger.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;
import java.util.stream.Collectors;

import io.ledger.TestcontainersConfiguration;
import io.ledger.model.AccountType;
import io.ledger.service.AccountService;
import io.ledger.service.LedgerService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class TransferReversalIT {

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private AccountService accountService;

    @Autowired
    private LedgerService ledgerService;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private MeterRegistry meterRegistry;

    private TransferTestSupport support;

    @BeforeEach
    void setUp() {
        support = new TransferTestSupport(rest, accountService, ledgerService);
    }

    @Test
    void reversalRestoresBalancesAndKeepsTheOriginalEntry() {
        long feli = support.fundedCustomer(10_000);
        long giolie = support.createAccount(AccountType.CUSTOMER, "IDR");
        long entry = TransferTestSupport.journalEntryId(support.transfer(feli, giolie, 2_000));

        ResponseEntity<String> response = support.reverse(entry, UUID.randomUUID().toString());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody()).contains("\"reversesEntryId\":" + entry);
        assertThat(support.consistentBalance(feli)).isEqualTo(10_000);
        assertThat(support.consistentBalance(giolie)).isZero();

        // Append-only: the original is still there, the reversal is a separate entry.
        long reversal = TransferTestSupport.journalEntryId(response);
        assertThat(jdbc.queryForObject("select count(*) from journal_entries where id in (?, ?)",
                Integer.class, entry, reversal)).isEqualTo(2);
        assertThat(jdbc.queryForObject("select reverses_entry_id from journal_entries where id = ?",
                Long.class, reversal)).isEqualTo(entry);
    }

    @Test
    void reversalWritesOutboxEventKeyedByOriginalSource() {
        long feli = support.fundedCustomer(1_000);
        long giolie = support.createAccount(AccountType.CUSTOMER, "IDR");
        long entry = TransferTestSupport.journalEntryId(support.transfer(feli, giolie, 300));

        support.reverse(entry, UUID.randomUUID().toString());

        assertThat(jdbc.queryForObject(
                "select count(*) from outbox_events where event_type = 'TransferReversed' and aggregate_id = ?",
                Integer.class, String.valueOf(feli))).isEqualTo(1);
    }

    @Test
    void sameKeyReplaysWithoutMovingMoneyAgain() {
        long feli = support.fundedCustomer(1_000);
        long giolie = support.createAccount(AccountType.CUSTOMER, "IDR");
        long entry = TransferTestSupport.journalEntryId(support.transfer(feli, giolie, 400));
        String key = UUID.randomUUID().toString();

        ResponseEntity<String> first = support.reverse(entry, key);
        ResponseEntity<String> second = support.reverse(entry, key);

        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(second.getHeaders().getFirst("Idempotent-Replayed")).isEqualTo("true");
        assertThat(second.getBody()).isEqualTo(first.getBody());
        assertThat(support.consistentBalance(feli)).isEqualTo(1_000);
    }

    @Test
    void secondReversalWithADifferentKeyIs409() {
        long feli = support.fundedCustomer(1_000);
        long giolie = support.fundedCustomer(1_000);
        long entry = TransferTestSupport.journalEntryId(support.transfer(feli, giolie, 400));

        assertThat(support.reverse(entry, UUID.randomUUID().toString()).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        ResponseEntity<String> again = support.reverse(entry, UUID.randomUUID().toString());

        assertThat(again.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(again.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(support.consistentBalance(feli)).isEqualTo(1_000);
        assertThat(support.consistentBalance(giolie)).isEqualTo(1_000);
    }

    @Test
    void sameKeyOnADifferentTransferIs409() {
        long feli = support.fundedCustomer(1_000);
        long giolie = support.createAccount(AccountType.CUSTOMER, "IDR");
        long first = TransferTestSupport.journalEntryId(support.transfer(feli, giolie, 100));
        long second = TransferTestSupport.journalEntryId(support.transfer(feli, giolie, 100));
        String key = UUID.randomUUID().toString();

        assertThat(support.reverse(first, key).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        // The entry id is part of the fingerprint: this must not replay the reversal of "first".
        assertThat(support.reverse(second, key).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void replayMetricIsLabelledWithTheRouteTemplateNotTheEntryId() {
        long feli = support.fundedCustomer(1_000);
        long giolie = support.createAccount(AccountType.CUSTOMER, "IDR");
        long entry = TransferTestSupport.journalEntryId(support.transfer(feli, giolie, 100));
        String key = UUID.randomUUID().toString();

        support.reverse(entry, key);
        support.reverse(entry, key);   // replay

        assertThat(meterRegistry.find("ledger.idempotency.replays")
                .tag("endpoint", "POST /transfers/{entryId}/reversal").counter())
                .isNotNull()
                .extracting(Counter::count).isNotEqualTo(0.0);
        // One series per route, not per entry: no label may contain an id.
        assertThat(meterRegistry.find("ledger.idempotency.replays").counters())
                .allSatisfy(c -> assertThat(c.getId().getTag("endpoint")).doesNotContainPattern("\\d"));
    }

    @Test
    void reversingAReversalIs422() {
        long feli = support.fundedCustomer(1_000);
        long giolie = support.createAccount(AccountType.CUSTOMER, "IDR");
        long entry = TransferTestSupport.journalEntryId(support.transfer(feli, giolie, 100));
        long reversal = TransferTestSupport.journalEntryId(support.reverse(entry, UUID.randomUUID().toString()));

        ResponseEntity<String> response = support.reverse(reversal, UUID.randomUUID().toString());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(response.getBody()).contains("itself a reversal");
    }

    @Test
    void reversalIs422WhenReceiverAlreadySpentTheMoney() {
        long feli = support.fundedCustomer(1_000);
        long giolie = support.createAccount(AccountType.CUSTOMER, "IDR");
        long other = support.createAccount(AccountType.CUSTOMER, "IDR");
        long entry = TransferTestSupport.journalEntryId(support.transfer(feli, giolie, 500));
        support.transfer(giolie, other, 300);

        ResponseEntity<String> response = support.reverse(entry, UUID.randomUUID().toString());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(response.getBody()).contains("Insufficient funds");
        assertThat(support.consistentBalance(feli)).isEqualTo(500);
        assertThat(support.consistentBalance(giolie)).isEqualTo(200);
    }

    @Test
    void unknownEntryIs404() {
        assertThat(support.reverse(Long.MAX_VALUE, UUID.randomUUID().toString()).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void missingIdempotencyKeyIs400() {
        ResponseEntity<String> response = rest.postForEntity(
                "/transfers/{id}/reversal", new HttpEntity<>(new HttpHeaders()), String.class, 1L);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void databaseRejectsASecondReversalEvenIfJavaIsBypassed() {
        long feli = support.fundedCustomer(1_000);
        long giolie = support.createAccount(AccountType.CUSTOMER, "IDR");
        long entry = TransferTestSupport.journalEntryId(support.transfer(feli, giolie, 100));
        support.reverse(entry, UUID.randomUUID().toString());

        assertThatThrownBy(() -> jdbc.update(
                "insert into journal_entries (description, reverses_entry_id) values ('again', ?)", entry))
                .hasStackTraceContaining("journal_entries_reverses_entry_id_key");
    }

    @Test
    void parallelReversalsOfOneTransferSucceedExactlyOnce() throws Exception {
        long feli = support.fundedCustomer(10_000);
        long giolie = support.createAccount(AccountType.CUSTOMER, "IDR");
        long entry = TransferTestSupport.journalEntryId(support.transfer(feli, giolie, 2_000));

        // 20 different keys = 20 "different" requests that all want to refund the same transfer.
        int requests = 20;
        ExecutorService executor = Executors.newFixedThreadPool(requests);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<HttpStatusCode>> futures = new ArrayList<>();
            for (int i = 0; i < requests; i++) {
                futures.add(executor.submit(() -> {
                    start.await();
                    return support.reverse(entry, UUID.randomUUID().toString()).getStatusCode();
                }));
            }
            start.countDown();

            List<HttpStatusCode> results = new ArrayList<>();
            for (Future<HttpStatusCode> future : futures) {
                results.add(future.get());
            }
            Map<HttpStatusCode, Long> statuses =
                    results.stream().collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));

            // Exactly one refund; every other request is a clean 409 (not 422, not 5xx).
            assertThat(statuses).containsOnlyKeys(HttpStatus.CREATED, HttpStatus.CONFLICT);
            assertThat(statuses.get(HttpStatus.CREATED)).isEqualTo(1);
            assertThat(statuses.get(HttpStatus.CONFLICT)).isEqualTo(requests - 1);
        } finally {
            executor.shutdownNow();
        }

        assertThat(support.consistentBalance(feli)).isEqualTo(10_000);
        assertThat(support.consistentBalance(giolie)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from journal_entries where reverses_entry_id = ?",
                Integer.class, entry)).isEqualTo(1);
    }
}
