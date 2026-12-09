package io.ledger.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;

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

/**
 * Authentication and per-account authorization through the real filter chain (ADR 0020).
 * Two CLIENTs, "shop" and "bob", each with their own accounts; the admin is the test default.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class SecurityIT {

    private static final String ADMIN = TestcontainersConfiguration.TEST_ADMIN_KEY;

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbc;

    private String shopKey;
    private String bobKey;
    private long shopAccount;
    private long bobAccount;

    @BeforeEach
    void setUp() throws Exception {
        shopKey = createClient("shop", "CLIENT");
        bobKey = createClient("bob", "CLIENT");
        shopAccount = createAccount(shopKey);
        bobAccount = createAccount(bobKey);
        // Fund bob from a SYSTEM account the admin owns.
        long funding = id(post(ADMIN, "/accounts", Map.of("name", "funding", "type", "SYSTEM", "currency", "IDR")));
        assertThat(transfer(ADMIN, funding, bobAccount, 1_000).getStatusCode()).isEqualTo(HttpStatus.CREATED);
    }

    @Test
    void missingOrWrongKeyIs401ButPublicPathsStayOpen() {
        assertThat(get("", "/accounts/" + bobAccount).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        ResponseEntity<String> wrong = get("lk_not-a-real-key", "/accounts/" + bobAccount);
        assertThat(wrong.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(wrong.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);

        assertThat(get("", "/actuator/health").getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(get("", "/v3/api-docs").getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(get("", "/").getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void clientsSeeAndSpendOnlyTheirOwnAccounts() {
        assertThat(get(bobKey, "/accounts/" + bobAccount).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(get(shopKey, "/accounts/" + bobAccount).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(get(shopKey, "/accounts/" + bobAccount + "/balance").getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(get(shopKey, "/accounts/" + bobAccount + "/statement").getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(get(shopKey, "/accounts/" + bobAccount + "/notifications").getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        // The shop cannot take bob's money; bob can pay the shop.
        assertThat(transfer(shopKey, bobAccount, shopAccount, 100).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(transfer(bobKey, bobAccount, shopAccount, 100).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(get(ADMIN, "/accounts/" + bobAccount + "/balance").getBody()).contains("\"balance\":900");
    }

    @Test
    void onlyAdminMayCreateSystemAccountsReconcileOrCreateClients() {
        assertThat(post(bobKey, "/accounts", Map.of("name", "mint", "type", "SYSTEM", "currency", "IDR"))
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(post(bobKey, "/reconciliations", Map.of()).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(post(bobKey, "/admin/clients", Map.of("name", "evil", "role", "ADMIN")).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void refundIsForTheReceiverToGiveNotTheSenderToTake() throws Exception {
        long entry = TransferTestSupport.journalEntryId(transfer(bobKey, bobAccount, shopAccount, 300));

        // Bob (the sender) cannot pull the money back out of the shop's account...
        assertThat(post(bobKey, "/transfers/" + entry + "/reversal", null).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        // ...the shop (the receiver) can refund it.
        assertThat(post(shopKey, "/transfers/" + entry + "/reversal", null).getStatusCode()).isEqualTo(HttpStatus.CREATED);
    }

    @Test
    void payerAuthorizesTheShopCapturesStrangersDoNeither() throws Exception {
        String strangerKey = createClient("stranger", "CLIENT");
        Map<String, Object> hold = Map.of("fromAccountId", bobAccount, "toAccountId", shopAccount, "amount", 400);

        assertThat(post(shopKey, "/holds", hold).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        long holdId = id(post(bobKey, "/holds", hold));
        assertThat(get(strangerKey, "/holds/" + holdId).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(post(strangerKey, "/holds/" + holdId + "/capture", null).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(post(shopKey, "/holds/" + holdId + "/capture", null).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void idempotencyKeysAreScopedPerClient() {
        String sharedKey = UUID.randomUUID().toString();

        // Same Idempotency-Key, different clients, different payloads: two independent requests.
        ResponseEntity<String> bobs = post(bobKey, "/accounts", Map.of("name", "b", "type", "CUSTOMER", "currency", "IDR"), sharedKey);
        ResponseEntity<String> shops = post(shopKey, "/accounts", Map.of("name", "s", "type", "CUSTOMER", "currency", "IDR"), sharedKey);

        assertThat(bobs.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(shops.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(shops.getHeaders().containsKey("Idempotent-Replayed")).isFalse();
    }

    @Test
    void newApiKeyIsShownOnceAndNeverStored() throws Exception {
        String idempotencyKey = UUID.randomUUID().toString();
        Map<String, Object> body = Map.of("name", "partner", "role", "CLIENT");

        JsonNode first = json(post(ADMIN, "/admin/clients", body, idempotencyKey));
        ResponseEntity<String> replay = post(ADMIN, "/admin/clients", body, idempotencyKey);
        String apiKey = first.get("apiKey").asText();

        assertThat(apiKey).startsWith("lk_");
        assertThat(replay.getHeaders().getFirst("Idempotent-Replayed")).isEqualTo("true");
        assertThat(json(replay).get("apiKey").isNull()).isTrue();
        assertThat(json(replay).get("id").asLong()).isEqualTo(first.get("id").asLong());
        // Neither the clients table nor the idempotency store holds the plain key.
        assertThat(jdbc.queryForObject("select key_hash from api_clients where id = ?", String.class,
                first.get("id").asLong())).isEqualTo(ApiKeys.hash(apiKey));
        assertThat(jdbc.queryForObject("select count(*) from idempotency_keys where response_body like ?",
                Integer.class, "%" + apiKey + "%")).isZero();
        // And the key works.
        assertThat(post(apiKey, "/accounts", Map.of("name", "p", "type", "CUSTOMER", "currency", "IDR"))
                .getStatusCode()).isEqualTo(HttpStatus.CREATED);
    }

    // --- helpers ---

    private String createClient(String name, String role) throws Exception {
        return json(post(ADMIN, "/admin/clients", Map.of("name", name, "role", role))).get("apiKey").asText();
    }

    private long createAccount(String key) throws Exception {
        return id(post(key, "/accounts", Map.of("name", "acc", "type", "CUSTOMER", "currency", "IDR")));
    }

    private ResponseEntity<String> transfer(String key, long from, long to, long amount) {
        return post(key, "/transfers", Map.of("fromAccountId", from, "toAccountId", to, "amount", amount));
    }

    private ResponseEntity<String> get(String apiKey, String path) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-API-Key", apiKey);   // "" = no key (the test default only applies when absent)
        return rest.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), String.class);
    }

    private ResponseEntity<String> post(String apiKey, String path, Object body) {
        return post(apiKey, path, body, UUID.randomUUID().toString());
    }

    private ResponseEntity<String> post(String apiKey, String path, Object body, String idempotencyKey) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-API-Key", apiKey);
        headers.set("Idempotency-Key", idempotencyKey);
        return rest.postForEntity(path, new HttpEntity<>(body, headers), String.class);
    }

    private long id(ResponseEntity<String> response) throws Exception {
        assertThat(response.getStatusCode()).as(response.getBody()).isEqualTo(HttpStatus.CREATED);
        return json(response).get("id").asLong();
    }

    private JsonNode json(ResponseEntity<String> response) throws Exception {
        return objectMapper.readTree(response.getBody());
    }
}
