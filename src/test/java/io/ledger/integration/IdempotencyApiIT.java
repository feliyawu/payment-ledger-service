package io.ledger.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import io.ledger.TestcontainersConfiguration;
import io.ledger.exception.IdempotencyRequestInProgressException;
import io.ledger.model.AccountType;
import io.ledger.service.AccountService;
import io.ledger.service.LedgerService;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;

/**
 * Idempotency through the real HTTP API and PostgreSQL. The concurrency tests only mean
 * something against a real database: the in-flight check is a PostgreSQL advisory lock (ADR 0021).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class IdempotencyApiIT {

    private static final String REPLAYED = "Idempotent-Replayed";

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private AccountService accountService;

    @Autowired
    private LedgerService ledgerService;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private JdbcTemplate jdbc;

    private TransferTestSupport support;

    @BeforeEach
    void setUp() {
        support = new TransferTestSupport(rest, accountService, ledgerService);
    }

    @Test
    void retryWithSameKeyAndPayloadReplaysAndMovesMoneyOnce() {
        long alice = support.fundedCustomer(1_000);
        long bob = support.createAccount(AccountType.CUSTOMER, "IDR");
        String key = newKey();

        ResponseEntity<String> first = transfer(key, alice, bob, 300);
        ResponseEntity<String> retry = transfer(key, alice, bob, 300);

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(first.getHeaders().containsKey(REPLAYED)).isFalse();
        assertThat(retry.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(retry.getHeaders().getFirst(REPLAYED)).isEqualTo("true");
        assertThat(retry.getBody()).isEqualTo(first.getBody());
        assertThat(support.consistentBalance(alice)).isEqualTo(700);
        assertThat(support.consistentBalance(bob)).isEqualTo(300);
    }

    @Test
    void sameKeyWithDifferentPayloadReturns409AndMovesNothing() {
        long alice = support.fundedCustomer(1_000);
        long bob = support.createAccount(AccountType.CUSTOMER, "IDR");
        String key = newKey();
        transfer(key, alice, bob, 300);

        ResponseEntity<String> reused = transfer(key, alice, bob, 999);

        assertThat(reused.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(reused.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(support.consistentBalance(alice)).isEqualTo(700);
    }

    @Test
    void sameKeyOnAnotherEndpointReturns409() {
        long alice = support.fundedCustomer(1_000);
        long bob = support.createAccount(AccountType.CUSTOMER, "IDR");
        String key = newKey();
        transfer(key, alice, bob, 300);

        ResponseEntity<String> account = createAccount(key);

        assertThat(account.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void failedRequestDoesNotBurnTheKey() {
        long funding = support.createAccount(AccountType.SYSTEM, "IDR");
        long alice = support.createAccount(AccountType.CUSTOMER, "IDR");
        long bob = support.createAccount(AccountType.CUSTOMER, "IDR");
        String key = newKey();

        ResponseEntity<String> broke = transfer(key, alice, bob, 500);
        assertThat(broke.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);

        support.transfer(funding, alice, 500);
        ResponseEntity<String> retry = transfer(key, alice, bob, 500);

        assertThat(retry.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(retry.getHeaders().containsKey(REPLAYED)).isFalse();
        assertThat(support.consistentBalance(bob)).isEqualTo(500);
    }

    @Test
    void accountCreationReplaysSameAccountAndLocation() {
        String key = newKey();

        ResponseEntity<String> first = createAccount(key);
        ResponseEntity<String> retry = createAccount(key);

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(retry.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(retry.getBody()).isEqualTo(first.getBody());
        assertThat(retry.getHeaders().getLocation()).isEqualTo(first.getHeaders().getLocation());
    }

    @Test
    void parallelDuplicatesTransferExactlyOnceAndNeverWait() throws Exception {
        long alice = support.fundedCustomer(1_000);
        long bob = support.createAccount(AccountType.CUSTOMER, "IDR");
        String key = newKey();
        int threads = 20;

        ExecutorService executor = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<ResponseEntity<String>>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(executor.submit(() -> {
                    start.await();
                    return transfer(key, alice, bob, 100);
                }));
            }
            start.countDown();

            List<ResponseEntity<String>> responses = new ArrayList<>();
            for (Future<ResponseEntity<String>> future : futures) {
                responses.add(future.get());
            }

            // Each copy either ran, was replayed after the original committed, or was told the
            // original is still running. Exactly one copy moved money.
            assertThat(responses).allSatisfy(r -> assertThat(r.getStatusCode()).isIn(HttpStatus.CREATED, HttpStatus.CONFLICT));
            assertThat(responses).filteredOn(r -> r.getStatusCode() == HttpStatus.CONFLICT)
                    .allSatisfy(r -> assertThat(r.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("1"));
            List<ResponseEntity<String>> created = responses.stream()
                    .filter(r -> r.getStatusCode() == HttpStatus.CREATED).toList();
            assertThat(created).extracting(ResponseEntity::getBody).containsOnly(created.get(0).getBody());
            assertThat(created).filteredOn(r -> !r.getHeaders().containsKey(REPLAYED)).hasSize(1);
            assertThat(support.consistentBalance(alice)).isEqualTo(900);
            assertThat(support.consistentBalance(bob)).isEqualTo(100);

            // A client that honours Retry-After gets the original result.
            ResponseEntity<String> retry = transfer(key, alice, bob, 100);
            assertThat(retry.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            assertThat(retry.getHeaders().getFirst(REPLAYED)).isEqualTo("true");
            assertThat(retry.getBody()).isEqualTo(created.get(0).getBody());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void duplicateOfARequestStillRunningGets409RetryAfterAtOnce() throws Exception {
        long alice = support.fundedCustomer(1_000);
        long bob = support.createAccount(AccountType.CUSTOMER, "IDR");
        String key = newKey();
        long adminClientId = jdbc.queryForObject(
                "select id from api_clients where key_hash = encode(sha256(convert_to(?, 'UTF8')), 'hex')",
                Long.class, TestcontainersConfiguration.TEST_ADMIN_KEY);

        // Play "the original request": a transaction that holds this key's lock and has not ended.
        try (Connection original = dataSource.getConnection()) {
            original.setAutoCommit(false);
            try (PreparedStatement lock = original.prepareStatement(
                    "select pg_advisory_xact_lock(hashtextextended(cast(? as text) || ':' || ?, 0))")) {
                lock.setLong(1, adminClientId);
                lock.setString(2, key);
                lock.execute();
            }

            long startedAt = System.nanoTime();
            ResponseEntity<String> duplicate = transfer(key, alice, bob, 100);
            Duration took = Duration.ofNanos(System.nanoTime() - startedAt);

            assertThat(duplicate.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(duplicate.getHeaders().getFirst(HttpHeaders.RETRY_AFTER))
                    .isEqualTo(String.valueOf(IdempotencyRequestInProgressException.RETRY_AFTER_SECONDS));
            assertThat(duplicate.getBody()).contains("Idempotent request in progress");
            assertThat(took).isLessThan(Duration.ofSeconds(2));   // answered, not queued behind the lock
            assertThat(support.consistentBalance(alice)).isEqualTo(1_000);
            original.rollback();   // "the original" ends; its lock is released
        }

        // Nothing was stored for the key, so the retry runs as a new request.
        ResponseEntity<String> retry = transfer(key, alice, bob, 100);
        assertThat(retry.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(retry.getHeaders().containsKey(REPLAYED)).isFalse();
        assertThat(support.consistentBalance(alice)).isEqualTo(900);
    }

    private ResponseEntity<String> transfer(String key, long from, long to, long amount) {
        Map<String, Object> body = Map.of("fromAccountId", from, "toAccountId", to, "amount", amount);
        return rest.postForEntity("/transfers", new HttpEntity<>(body, headers(key)), String.class);
    }

    private ResponseEntity<String> createAccount(String key) {
        Map<String, Object> body = Map.of("name", "Idem", "type", "CUSTOMER", "currency", "IDR");
        return rest.postForEntity("/accounts", new HttpEntity<>(body, headers(key)), String.class);
    }

    private static HttpHeaders headers(String key) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Idempotency-Key", key);
        return headers;
    }

    private static String newKey() {
        return UUID.randomUUID().toString();
    }
}
