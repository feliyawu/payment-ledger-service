package io.ledger.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;

import io.ledger.TestcontainersConfiguration;
import io.ledger.dto.AccountResponse;
import io.ledger.model.AccountType;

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

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class AccountApiIT {

    @Autowired
    private TestRestTemplate restTemplate;

    @Test
    void createThenGetAccount() {
        ResponseEntity<AccountResponse> created = post(
                Map.of("name", "Alice wallet", "type", "CUSTOMER", "currency", "IDR"), true, AccountResponse.class);

        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(created.getBody()).isNotNull();
        assertThat(created.getBody().id()).isNotNull();
        assertThat(created.getHeaders().getLocation()).isNotNull();

        ResponseEntity<AccountResponse> fetched =
                restTemplate.getForEntity(created.getHeaders().getLocation(), AccountResponse.class);

        assertThat(fetched.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(fetched.getBody()).isNotNull();
        assertThat(fetched.getBody().id()).isEqualTo(created.getBody().id());
        assertThat(fetched.getBody().name()).isEqualTo("Alice wallet");
        assertThat(fetched.getBody().type()).isEqualTo(AccountType.CUSTOMER);
        assertThat(fetched.getBody().currency()).isEqualTo("IDR");
    }

    @Test
    void unknownAccountReturns404Problem() {
        ResponseEntity<String> response = restTemplate.getForEntity("/accounts/999999", String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(response.getBody()).contains("Account 999999 not found");
    }

    @Test
    void missingIdempotencyKeyReturns400() {
        ResponseEntity<String> response = post(
                Map.of("name", "Alice wallet", "type", "CUSTOMER", "currency", "IDR"), false, String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
    }

    @Test
    void blankNameAndUnknownCurrencyReturn400WithFieldErrors() {
        ResponseEntity<String> response = post(
                Map.of("name", " ", "type", "CUSTOMER", "currency", "XYZ"), true, String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody()).contains("\"name\"").contains("\"currency\"");
    }

    @Test
    void blankIdempotencyKeyReturns400WithHeaderError() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Idempotency-Key", " ");
        Map<String, String> body = Map.of("name", "Alice wallet", "type", "CUSTOMER", "currency", "IDR");

        ResponseEntity<String> response =
                restTemplate.postForEntity("/accounts", new HttpEntity<>(body, headers), String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody()).contains("\"Idempotency-Key\"");
    }

    @Test
    void unknownAccountTypeReturns400() {
        ResponseEntity<String> response = post(
                Map.of("name", "Alice wallet", "type", "GOLD", "currency", "IDR"), true, String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    private <T> ResponseEntity<T> post(Map<String, String> body, boolean withKey, Class<T> responseType) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (withKey) {
            headers.set("Idempotency-Key", UUID.randomUUID().toString());
        }
        return restTemplate.postForEntity("/accounts", new HttpEntity<>(body, headers), responseType);
    }
}
