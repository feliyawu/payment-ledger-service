package io.ledger.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import io.ledger.TestcontainersConfiguration;
import io.ledger.security.ApiKeys;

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
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

/** Per-client rate limit against real Redis, with a small limit (ADR 0023). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "ledger.rate-limit.requests-per-minute=" + RateLimitIT.LIMIT)
@Import(TestcontainersConfiguration.class)
class RateLimitIT {

    static final int LIMIT = 5;
    private static final String ADMIN = TestcontainersConfiguration.TEST_ADMIN_KEY;

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbc;

    /**
     * Windows are whole clock minutes. A test that starts in the last seconds of one would spread
     * its requests over two windows and see a fresh limit halfway, so wait for the next minute.
     */
    @BeforeEach
    void startEarlyInAWindow() throws InterruptedException {
        long secondsLeft = 60 - Instant.now().getEpochSecond() % 60;
        if (secondsLeft < 15) {
            Thread.sleep(secondsLeft * 1000 + 200);
        }
    }

    @Test
    void clientSeesItsRemainingRequestsAndGets429OverTheLimit() throws Exception {
        String key = createClient();

        for (int i = 1; i <= LIMIT; i++) {
            ResponseEntity<String> response = get(key, "/accounts/999999999");
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);   // got through
            assertThat(response.getHeaders().getFirst("RateLimit-Limit")).isEqualTo(String.valueOf(LIMIT));
            assertThat(response.getHeaders().getFirst("RateLimit-Remaining")).isEqualTo(String.valueOf(LIMIT - i));
        }

        ResponseEntity<String> limited = get(key, "/accounts/999999999");
        assertThat(limited.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(Integer.parseInt(limited.getHeaders().getFirst(HttpHeaders.RETRY_AFTER))).isBetween(1, 60);
        assertThat(objectMapper.readTree(limited.getBody()).get("title").asText()).isEqualTo("Too many requests");
    }

    @Test
    void rejectedWriteChangesNothing() throws Exception {
        String key = createClient();
        long clientId = clientIdOf(key);
        for (int i = 0; i < LIMIT; i++) {
            get(key, "/accounts/999999999");
        }
        String idempotencyKey = UUID.randomUUID().toString();

        ResponseEntity<String> response = post(key, "/accounts",
                Map.of("name", "late", "type", "CUSTOMER", "currency", "IDR"), idempotencyKey);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(jdbc.queryForObject("select count(*) from accounts where owner_client_id = ?", Integer.class, clientId)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from idempotency_keys where client_id = ? and idempotency_key = ?",
                Integer.class, clientId, idempotencyKey)).isZero();
    }

    @Test
    void limitsArePerClient() throws Exception {
        String busy = createClient();
        String other = createClient();
        for (int i = 0; i <= LIMIT; i++) {
            get(busy, "/accounts/999999999");
        }

        assertThat(get(busy, "/accounts/999999999").getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(get(other, "/accounts/999999999").getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void adminKeysAreNotLimited() {
        for (int i = 0; i < LIMIT * 3; i++) {
            ResponseEntity<String> response = get(ADMIN, "/accounts/999999999");
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
            assertThat(response.getHeaders().containsKey("RateLimit-Limit")).isFalse();
        }
    }

    @Test
    void parallelRequestsNeverGetMoreThanTheLimitThrough() throws Exception {
        String key = createClient();
        int requests = 20;
        ExecutorService executor = Executors.newFixedThreadPool(requests);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<ResponseEntity<String>>> futures = new ArrayList<>();
            for (int i = 0; i < requests; i++) {
                futures.add(executor.submit(() -> {
                    start.await();
                    return get(key, "/accounts/999999999");
                }));
            }
            start.countDown();
            List<HttpStatus> statuses = new ArrayList<>();
            for (Future<ResponseEntity<String>> future : futures) {
                statuses.add(HttpStatus.valueOf(future.get().getStatusCode().value()));
            }

            // The counter is one atomic INCR in Redis: no two requests can take the same slot.
            assertThat(statuses).filteredOn(s -> s == HttpStatus.NOT_FOUND).hasSize(LIMIT);
            assertThat(statuses).filteredOn(s -> s == HttpStatus.TOO_MANY_REQUESTS).hasSize(requests - LIMIT);
        } finally {
            executor.shutdownNow();
        }
    }

    // --- helpers ---

    private String createClient() throws Exception {
        ResponseEntity<String> response = post(ADMIN, "/admin/clients",
                Map.of("name", "limited", "role", "CLIENT"), UUID.randomUUID().toString());
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode body = objectMapper.readTree(response.getBody());
        return body.get("apiKey").asText();
    }

    private long clientIdOf(String apiKey) {
        return jdbc.queryForObject("select id from api_clients where key_hash = ?", Long.class,
                ApiKeys.hash(apiKey));
    }

    private ResponseEntity<String> get(String apiKey, String path) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-API-Key", apiKey);
        return rest.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), String.class);
    }

    private ResponseEntity<String> post(String apiKey, String path, Object body, String idempotencyKey) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-API-Key", apiKey);
        headers.set("Idempotency-Key", idempotencyKey);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers), String.class);
    }
}
