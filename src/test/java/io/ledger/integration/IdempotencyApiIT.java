package io.ledger.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import io.ledger.TestcontainersConfiguration;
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

/**
 * Idempotency through the real HTTP API and PostgreSQL. The concurrency test only means
 * something against a real database: the waiting happens on PostgreSQL's unique index.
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
    void parallelDuplicatesTransferExactlyOnce() throws Exception {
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

            assertThat(responses).allSatisfy(r -> assertThat(r.getStatusCode()).isEqualTo(HttpStatus.CREATED));
            assertThat(responses).extracting(ResponseEntity::getBody).containsOnly(responses.get(0).getBody());
            assertThat(responses).filteredOn(r -> !r.getHeaders().containsKey(REPLAYED)).hasSize(1);
            assertThat(support.consistentBalance(alice)).isEqualTo(900);
            assertThat(support.consistentBalance(bob)).isEqualTo(100);
        } finally {
            executor.shutdownNow();
        }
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
