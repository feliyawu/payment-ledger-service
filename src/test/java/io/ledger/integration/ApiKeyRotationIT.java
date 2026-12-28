package io.ledger.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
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
import io.ledger.repository.ApiClientRepository;
import io.ledger.security.ApiKeys;
import io.ledger.security.BootstrapAdminClient;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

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

/** Key rotation with a grace period, deactivation, and the rules that keep an admin around (ADR 0022). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class ApiKeyRotationIT {

    private static final String ADMIN = TestcontainersConfiguration.TEST_ADMIN_KEY;

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ApiClientRepository clientRepository;

    @Test
    void oldKeyKeepsWorkingDuringTheGracePeriodNextToTheNewOne() throws Exception {
        JsonNode client = createClient("shop", "CLIENT");
        String oldKey = client.get("apiKey").asText();

        JsonNode rotated = json(rotate(ADMIN, client.get("id").asLong(), Map.of("previousKeyValidFor", "PT1H"), newKey()));
        String newKey = rotated.get("apiKey").asText();

        assertThat(newKey).startsWith("lk_").isNotEqualTo(oldKey);
        assertThat(Instant.parse(rotated.get("previousKeyValidUntil").asText()))
                .isBetween(Instant.now().plus(Duration.ofMinutes(59)), Instant.now().plus(Duration.ofMinutes(61)));
        assertThat(authenticates(oldKey)).isTrue();
        assertThat(authenticates(newKey)).isTrue();
    }

    @Test
    void zeroGraceRevokesTheOldKeyAtOnce() throws Exception {
        JsonNode client = createClient("shop", "CLIENT");
        String oldKey = client.get("apiKey").asText();

        JsonNode rotated = json(rotate(ADMIN, client.get("id").asLong(), Map.of("previousKeyValidFor", "PT0S"), newKey()));

        assertThat(rotated.get("previousKeyValidUntil").isNull()).isTrue();
        assertThat(authenticates(oldKey)).isFalse();
        assertThat(authenticates(rotated.get("apiKey").asText())).isTrue();
    }

    @Test
    void previousKeyStopsWorkingWhenItsGracePeriodEnds() throws Exception {
        JsonNode client = createClient("shop", "CLIENT");
        long id = client.get("id").asLong();
        String oldKey = client.get("apiKey").asText();
        rotate(ADMIN, id, Map.of("previousKeyValidFor", "PT1H"), newKey());

        // Fast-forward: the hour is over.
        jdbc.update("update api_clients set previous_key_expires_at = now() - interval '1 second' where id = ?", id);

        assertThat(authenticates(oldKey)).isFalse();
    }

    @Test
    void replayedRotationReturnsNoKeyAndDoesNotRotateAgain() throws Exception {
        JsonNode client = createClient("shop", "CLIENT");
        long id = client.get("id").asLong();
        String idempotencyKey = newKey();

        JsonNode first = json(rotate(ADMIN, id, null, idempotencyKey));
        ResponseEntity<String> replay = rotate(ADMIN, id, null, idempotencyKey);
        String newKey = first.get("apiKey").asText();

        assertThat(replay.getHeaders().getFirst("Idempotent-Replayed")).isEqualTo("true");
        assertThat(json(replay).get("apiKey").isNull()).isTrue();
        assertThat(jdbc.queryForObject("select key_hash from api_clients where id = ?", String.class, id))
                .isEqualTo(ApiKeys.hash(newKey));
        assertThat(jdbc.queryForObject("select count(*) from idempotency_keys where response_body like ?",
                Integer.class, "%" + newKey + "%")).isZero();
        // The default grace period is 24 hours.
        assertThat(Instant.parse(first.get("previousKeyValidUntil").asText()))
                .isAfter(Instant.now().plus(Duration.ofHours(23)));
    }

    @Test
    void gracePeriodMustBeBetweenZeroAndSevenDays() throws Exception {
        long id = createClient("shop", "CLIENT").get("id").asLong();

        for (String grace : List.of("P8D", "-PT1S")) {
            ResponseEntity<String> response = rotate(ADMIN, id, Map.of("previousKeyValidFor", grace), newKey());
            assertThat(response.getStatusCode()).as(grace).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(json(response).get("title").asText()).isEqualTo("Invalid request");
        }
    }

    @Test
    void deactivatedClientIsLockedOutUntilActivatedAgain() throws Exception {
        JsonNode client = createClient("shop", "CLIENT");
        long id = client.get("id").asLong();
        String key = client.get("apiKey").asText();

        JsonNode deactivated = json(post(ADMIN, "/admin/clients/" + id + "/deactivation", null, newKey()));
        assertThat(deactivated.get("active").asBoolean()).isFalse();
        assertThat(authenticates(key)).isFalse();

        post(ADMIN, "/admin/clients/" + id + "/activation", null, newKey());
        assertThat(authenticates(key)).isTrue();
    }

    @Test
    void anAdminCannotDeactivateTheClientItIsUsing() throws Exception {
        long adminId = jdbc.queryForObject("select id from api_clients where key_hash = ?", Long.class, ApiKeys.hash(ADMIN));

        ResponseEntity<String> response = post(ADMIN, "/admin/clients/" + adminId + "/deactivation", null, newKey());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(authenticates(ADMIN)).isTrue();
    }

    @Test
    void twoAdminsDeactivatingEachOtherAtOnceLeaveOneActiveAdmin() throws Exception {
        JsonNode x = createClient("admin-x", "ADMIN");
        JsonNode y = createClient("admin-y", "ADMIN");
        String bootstrapHash = ApiKeys.hash(ADMIN);
        long bootstrapId = jdbc.queryForObject("select id from api_clients where key_hash = ?", Long.class, bootstrapHash);
        // Every other admin must be inactive, so X and Y are the last two.
        List<Long> otherAdmins = jdbc.queryForList("select id from api_clients where role = 'ADMIN' and active and id not in (?, ?)",
                Long.class, x.get("id").asLong(), y.get("id").asLong());
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            jdbc.update("update api_clients set active = false where id in (" + join(otherAdmins) + ")");

            CountDownLatch start = new CountDownLatch(1);
            Future<ResponseEntity<String>> xDeactivatesY = executor.submit(() -> {
                start.await();
                return post(x.get("apiKey").asText(), "/admin/clients/" + y.get("id").asLong() + "/deactivation", null, newKey());
            });
            Future<ResponseEntity<String>> yDeactivatesX = executor.submit(() -> {
                start.await();
                return post(y.get("apiKey").asText(), "/admin/clients/" + x.get("id").asLong() + "/deactivation", null, newKey());
            });
            start.countDown();
            List<HttpStatus> statuses = new ArrayList<>();
            for (Future<ResponseEntity<String>> f : List.of(xDeactivatesY, yDeactivatesX)) {
                statuses.add(HttpStatus.valueOf(f.get().getStatusCode().value()));
            }

            // One wins. The other is refused as the last admin (422), or is already locked out (401).
            assertThat(statuses).containsOnlyOnce(HttpStatus.OK);
            assertThat(statuses).anyMatch(s -> s == HttpStatus.UNPROCESSABLE_ENTITY || s == HttpStatus.UNAUTHORIZED);
            assertThat(jdbc.queryForObject("select count(*) from api_clients where role = 'ADMIN' and active",
                    Integer.class)).isEqualTo(1);
        } finally {
            executor.shutdownNow();
            // Other tests in this context use the bootstrap admin.
            jdbc.update("update api_clients set active = true where id in (" + join(otherAdmins) + ")");
            jdbc.update("update api_clients set active = true where id = ?", bootstrapId);
        }
    }

    @Test
    void bootstrapKeyCreatesAnAdminOnlyWhenNoActiveAdminExists() {
        String envKey = "lk_another-bootstrap-key-for-this-test-only-000";
        String envHash = ApiKeys.hash(envKey);

        // An admin exists: the variable is ignored, so a rotated bootstrap key would not come back.
        new BootstrapAdminClient(clientRepository, envKey).run(null);
        assertThat(jdbc.queryForObject("select count(*) from api_clients where key_hash = ?", Integer.class, envHash)).isZero();

        // Break-glass: with every admin deactivated, the next start creates one from the variable.
        List<Long> admins = jdbc.queryForList("select id from api_clients where role = 'ADMIN' and active", Long.class);
        try {
            jdbc.update("update api_clients set active = false where id in (" + join(admins) + ")");
            new BootstrapAdminClient(clientRepository, envKey).run(null);
            assertThat(jdbc.queryForObject("select count(*) from api_clients where key_hash = ? and role = 'ADMIN' and active",
                    Integer.class, envHash)).isEqualTo(1);
        } finally {
            jdbc.update("delete from api_clients where key_hash = ?", envHash);
            jdbc.update("update api_clients set active = true where id in (" + join(admins) + ")");
        }
    }

    // --- helpers ---

    private JsonNode createClient(String name, String role) throws Exception {
        ResponseEntity<String> response = post(ADMIN, "/admin/clients", Map.of("name", name, "role", role), newKey());
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return json(response);
    }

    private ResponseEntity<String> rotate(String apiKey, long id, Object body, String idempotencyKey) {
        return post(apiKey, "/admin/clients/" + id + "/key-rotation", body, idempotencyKey);
    }

    private ResponseEntity<String> post(String apiKey, String path, Object body, String idempotencyKey) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-API-Key", apiKey);
        headers.set("Idempotency-Key", idempotencyKey);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers), String.class);
    }

    /** A key authenticates if a protected GET gets past the filter: 404 for a missing account, not 401. */
    private boolean authenticates(String apiKey) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-API-Key", apiKey);
        ResponseEntity<String> response = rest.exchange("/accounts/999999999", HttpMethod.GET, new HttpEntity<>(headers), String.class);
        assertThat(response.getStatusCode()).isIn(HttpStatus.NOT_FOUND, HttpStatus.FORBIDDEN, HttpStatus.UNAUTHORIZED);
        return response.getStatusCode() != HttpStatus.UNAUTHORIZED;
    }

    private JsonNode json(ResponseEntity<String> response) throws Exception {
        return objectMapper.readTree(response.getBody());
    }

    private static String newKey() {
        return UUID.randomUUID().toString();
    }

    private static String join(List<Long> ids) {
        return ids.isEmpty() ? "-1" : String.join(",", ids.stream().map(String::valueOf).toList());
    }
}
