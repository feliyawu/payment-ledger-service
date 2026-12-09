package io.ledger.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.ledger.TestcontainersConfiguration;
import io.ledger.model.AccountType;
import io.ledger.repository.IdempotencyRecordRepository;
import io.ledger.service.AccountService;
import io.ledger.service.IdempotencyCleanupJob;
import io.ledger.service.LedgerService;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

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

/** Key expiry against real PostgreSQL (ADR 0016): which rows go, which stay, and what a late retry does. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class IdempotencyCleanupIT {

    private static final String REPLAYED = "Idempotent-Replayed";
    private static final Duration RETENTION = Duration.ofHours(24);

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private AccountService accountService;

    @Autowired
    private LedgerService ledgerService;

    @Autowired
    private IdempotencyRecordRepository repository;

    @Autowired
    private IdempotencyCleanupJob cleanupJob;

    @Autowired
    private JdbcTemplate jdbc;

    private TransferTestSupport support;

    @BeforeEach
    void setUp() {
        support = new TransferTestSupport(rest, accountService, ledgerService);
    }

    @Test
    void deletesOnlyKeysOlderThanRetentionInSeveralBatches() {
        List<String> expired = List.of(newKey(), newKey(), newKey(), newKey(), newKey());
        String almostExpired = newKey();
        String fresh = newKey();
        expired.forEach(key -> insertKey(key, Duration.ofHours(25)));
        insertKey(almostExpired, Duration.ofHours(23));
        insertKey(fresh, Duration.ZERO);

        // Batch size 2 forces three DELETE batches (2 + 2 + 1) for the five expired keys.
        IdempotencyCleanupJob smallBatches =
                new IdempotencyCleanupJob(repository, new SimpleMeterRegistry(), RETENTION, 2);
        smallBatches.deleteCreatedBefore(Instant.now().minus(RETENTION));

        expired.forEach(key -> assertThat(keyExists(key)).as(key).isFalse());
        assertThat(keyExists(almostExpired)).isTrue();
        assertThat(keyExists(fresh)).isTrue();
    }

    @Test
    void retryWithinRetentionReplaysButRetryAfterExpiryMovesMoneyAgain() {
        long alice = support.fundedCustomer(1_000);
        long bob = support.createAccount(AccountType.CUSTOMER, "IDR");
        String key = newKey();
        assertThat(transfer(key, alice, bob, 100).getStatusCode()).isEqualTo(HttpStatus.CREATED);

        // Within retention: the job keeps the key and a retry is a replay.
        cleanupJob.run();
        assertThat(transfer(key, alice, bob, 100).getHeaders().getFirst(REPLAYED)).isEqualTo("true");
        assertThat(support.consistentBalance(bob)).isEqualTo(100);

        // Pretend a day has passed, then let the job expire the key.
        jdbc.update("update idempotency_keys set created_at = now() - interval '25 hours' where idempotency_key = ?", key);
        cleanupJob.run();
        assertThat(keyExists(key)).isFalse();

        // The server has forgotten the key: this late retry is a NEW transfer. This is the risk
        // the retention window must cover (ADR 0016).
        ResponseEntity<String> lateRetry = transfer(key, alice, bob, 100);
        assertThat(lateRetry.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(lateRetry.getHeaders().containsKey(REPLAYED)).isFalse();
        assertThat(support.consistentBalance(alice)).isEqualTo(800);
        assertThat(support.consistentBalance(bob)).isEqualTo(200);
    }

    private boolean keyExists(String key) {
        return jdbc.queryForObject("select count(*) from idempotency_keys where idempotency_key = ?",
                Integer.class, key) > 0;
    }

    private void insertKey(String key, Duration age) {
        jdbc.update("""
                insert into idempotency_keys (idempotency_key, request_hash, response_status, response_body, created_at)
                values (?, ?, 201, '{}', now() - make_interval(secs => ?))
                """, key, "a".repeat(64), age.toSeconds());
    }

    private ResponseEntity<String> transfer(String key, long from, long to, long amount) {
        Map<String, Object> body = Map.of("fromAccountId", from, "toAccountId", to, "amount", amount);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Idempotency-Key", key);
        return rest.postForEntity("/transfers", new HttpEntity<>(body, headers), String.class);
    }

    private static String newKey() {
        return UUID.randomUUID().toString();
    }
}
