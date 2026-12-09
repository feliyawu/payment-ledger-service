package io.ledger.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.IntFunction;

import io.ledger.TestcontainersConfiguration;
import io.ledger.model.AccountType;
import io.ledger.service.AccountService;
import io.ledger.service.HoldExpiryJob;
import io.ledger.service.LedgerService;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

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

/** Holds through the HTTP API against real PostgreSQL (ADR 0019), including the concurrency cases. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class HoldIT {

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private AccountService accountService;

    @Autowired
    private LedgerService ledgerService;

    @Autowired
    private HoldExpiryJob expiryJob;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ObjectMapper objectMapper;

    private TransferTestSupport support;

    @BeforeEach
    void setUp() {
        support = new TransferTestSupport(rest, accountService, ledgerService);
    }

    @Test
    void authorizeThenPartialCaptureMovesMoneyThroughTheHoldAccount() throws Exception {
        long alice = support.fundedCustomer(1_500);
        long hotel = support.createAccount(AccountType.CUSTOMER, "IDR");

        JsonNode hold = json(authorize(alice, hotel, 1_000));
        long holdId = hold.get("id").asLong();
        long holdAccount = holdAccountOf(alice);
        assertThat(hold.get("status").asText()).isEqualTo("AUTHORIZED");
        assertThat(support.consistentBalance(alice)).isEqualTo(500);        // available
        assertThat(support.consistentBalance(holdAccount)).isEqualTo(1_000); // reserved

        ResponseEntity<String> captured = post("/holds/" + holdId + "/capture", Map.of("amount", 800));

        assertThat(captured.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(json(captured).get("status").asText()).isEqualTo("CAPTURED");
        assertThat(json(captured).get("capturedAmount").asLong()).isEqualTo(800);
        assertThat(support.consistentBalance(hotel)).isEqualTo(800);
        assertThat(support.consistentBalance(alice)).isEqualTo(700);        // 500 + 200 released
        assertThat(support.consistentBalance(holdAccount)).isZero();
    }

    @Test
    void voidReturnsEverythingAndSettledHoldsRejectFurtherChanges() throws Exception {
        long alice = support.fundedCustomer(1_000);
        long hotel = support.createAccount(AccountType.CUSTOMER, "IDR");
        long holdId = json(authorize(alice, hotel, 600)).get("id").asLong();

        ResponseEntity<String> voided = post("/holds/" + holdId + "/void", null);

        assertThat(voided.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(json(voided).get("status").asText()).isEqualTo("VOIDED");
        assertThat(support.consistentBalance(alice)).isEqualTo(1_000);
        assertThat(post("/holds/" + holdId + "/capture", null).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(post("/holds/" + holdId + "/void", null).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(support.consistentBalance(hotel)).isZero();
    }

    @Test
    void rejectsHoldsThatCannotBePaidOrCaptured() throws Exception {
        long alice = support.fundedCustomer(100);
        long hotel = support.createAccount(AccountType.CUSTOMER, "IDR");
        long usd = support.createAccount(AccountType.CUSTOMER, "USD");

        assertThat(authorize(alice, hotel, 101).getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(authorize(alice, usd, 50).getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        long holdId = holdId(authorize(alice, hotel, 100));
        assertThat(post("/holds/" + holdId + "/capture", Map.of("amount", 101)).getStatusCode())
                .isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(support.consistentBalance(alice)).isZero();
    }

    @Test
    void expiryJobReleasesHoldsPastTheirDeadline() throws Exception {
        long alice = support.fundedCustomer(1_000);
        long hotel = support.createAccount(AccountType.CUSTOMER, "IDR");
        long due = holdId(authorize(alice, hotel, 300));
        long notDue = holdId(authorize(alice, hotel, 200));
        jdbc.update("update holds set expires_at = now() - interval '1 minute' where id = ?", due);

        expiryJob.expireDue(Instant.now());

        assertThat(status(due)).isEqualTo("EXPIRED");
        assertThat(status(notDue)).isEqualTo("AUTHORIZED");
        assertThat(support.consistentBalance(alice)).isEqualTo(800);    // 1000 - 200 still held
        assertThat(post("/holds/" + due + "/capture", null).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void hundredParallelHoldsNeverOverspendAndCreateOneHoldAccount() throws Exception {
        long alice = support.fundedCustomer(500);
        long hotel = support.createAccount(AccountType.CUSTOMER, "IDR");

        List<ResponseEntity<String>> responses = inParallel(100, i -> () -> authorize(alice, hotel, 10));

        assertThat(responses).filteredOn(r -> r.getStatusCode() == HttpStatus.CREATED).hasSize(50);
        assertThat(responses).filteredOn(r -> r.getStatusCode() == HttpStatus.UNPROCESSABLE_ENTITY).hasSize(50);
        assertThat(support.consistentBalance(alice)).isZero();
        assertThat(support.consistentBalance(holdAccountOf(alice))).isEqualTo(500);
        assertThat(jdbc.queryForObject("select count(*) from hold_accounts where account_id = ?", Integer.class, alice))
                .isEqualTo(1);
    }

    @Test
    void parallelCapturesAndVoidsSettleTheHoldExactlyOnce() throws Exception {
        long alice = support.fundedCustomer(1_000);
        long hotel = support.createAccount(AccountType.CUSTOMER, "IDR");
        long holdId = holdId(authorize(alice, hotel, 1_000));

        // 20 different requests (own idempotency keys): even = capture, odd = void.
        List<ResponseEntity<String>> responses = inParallel(20,
                i -> () -> post("/holds/" + holdId + (i % 2 == 0 ? "/capture" : "/void"), null));

        assertThat(responses).filteredOn(r -> r.getStatusCode() == HttpStatus.OK).hasSize(1);
        assertThat(responses).filteredOn(r -> r.getStatusCode() == HttpStatus.CONFLICT).hasSize(19);
        boolean captured = status(holdId).equals("CAPTURED");
        assertThat(support.consistentBalance(hotel)).isEqualTo(captured ? 1_000 : 0);
        assertThat(support.consistentBalance(alice)).isEqualTo(captured ? 0 : 1_000);
        assertThat(support.consistentBalance(holdAccountOf(alice))).isZero();
    }

    @Test
    void holdAccountsCannotBeUsedOutsideTheHoldsApi() throws Exception {
        long alice = support.fundedCustomer(1_000);
        long hotel = support.createAccount(AccountType.CUSTOMER, "IDR");
        long holdId = holdId(authorize(alice, hotel, 400));
        long holdAccount = holdAccountOf(alice);

        // No direct transfer out of (or into) a HOLD account.
        assertThat(support.transfer(holdAccount, alice, 400).getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(support.transfer(alice, holdAccount, 1).getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        // No reversal of a hold's entries.
        long captureEntry = json(post("/holds/" + holdId + "/capture", null)).get("settleEntryId").asLong();
        assertThat(support.reverse(captureEntry, UUID.randomUUID().toString()).getStatusCode())
                .isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        // No creating HOLD accounts over the API.
        ResponseEntity<String> created = post("/accounts", Map.of("name", "x", "type", "HOLD", "currency", "IDR"));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void captureRetryWithSameKeyReplaysInsteadOfFailing() throws Exception {
        long alice = support.fundedCustomer(1_000);
        long hotel = support.createAccount(AccountType.CUSTOMER, "IDR");
        long holdId = holdId(authorize(alice, hotel, 300));
        String key = UUID.randomUUID().toString();

        ResponseEntity<String> first = post("/holds/" + holdId + "/capture", null, key);
        ResponseEntity<String> retry = post("/holds/" + holdId + "/capture", null, key);

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(retry.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(retry.getHeaders().getFirst("Idempotent-Replayed")).isEqualTo("true");
        assertThat(support.consistentBalance(hotel)).isEqualTo(300);
    }

    // --- helpers ---

    private ResponseEntity<String> authorize(long from, long to, long amount) {
        return post("/holds", Map.of("fromAccountId", from, "toAccountId", to, "amount", amount));
    }

    private ResponseEntity<String> post(String path, Object body) {
        return post(path, body, UUID.randomUUID().toString());
    }

    private ResponseEntity<String> post(String path, Object body, String key) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Idempotency-Key", key);
        return rest.postForEntity(path, new HttpEntity<>(body, headers), String.class);
    }

    private long holdId(ResponseEntity<String> response) throws Exception {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return json(response).get("id").asLong();
    }

    private String status(long holdId) throws Exception {
        return objectMapper.readTree(rest.getForObject("/holds/{id}", String.class, holdId)).get("status").asText();
    }

    private long holdAccountOf(long accountId) {
        return jdbc.queryForObject("select hold_account_id from hold_accounts where account_id = ?", Long.class, accountId);
    }

    private JsonNode json(ResponseEntity<String> response) throws Exception {
        return objectMapper.readTree(response.getBody());
    }

    private static List<ResponseEntity<String>> inParallel(
            int count, IntFunction<Callable<ResponseEntity<String>>> task) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(Math.min(count, 32));
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<ResponseEntity<String>>> futures = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                Callable<ResponseEntity<String>> call = task.apply(i);
                futures.add(executor.submit(() -> {
                    start.await();
                    return call.call();
                }));
            }
            start.countDown();
            List<ResponseEntity<String>> responses = new ArrayList<>();
            for (Future<ResponseEntity<String>> future : futures) {
                responses.add(future.get());
            }
            return responses;
        } finally {
            executor.shutdownNow();
        }
    }
}
