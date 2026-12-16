package io.ledger.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;

import io.ledger.TestcontainersConfiguration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

/**
 * The Prometheus endpoint exposes HTTP latency histograms and the ledger's business metrics.
 * {@code @AutoConfigureObservability}: Spring Boot turns metric exporters off in tests by default.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureObservability
@Import(TestcontainersConfiguration.class)
class ObservabilityIT {

    @Autowired
    private TestRestTemplate rest;

    @Test
    void prometheusEndpointExposesHttpAndBusinessMetrics() {
        // Same request twice with one key -> one replay.
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Idempotency-Key", UUID.randomUUID().toString());
        Map<String, Object> body = Map.of("name", "Metrics", "type", "CUSTOMER", "currency", "IDR");
        rest.postForEntity("/accounts", new HttpEntity<>(body, headers), String.class);
        rest.postForEntity("/accounts", new HttpEntity<>(body, headers), String.class);

        ResponseEntity<String> response = rest.getForEntity("/actuator/prometheus", String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody())
                .contains("http_server_requests_seconds_bucket")          // latency histogram (p95/p99)
                .contains("le=\"0.3\"")                                    // exact bucket for the 300 ms SLO
                .contains("ledger_outbox_pending")
                .contains("ledger_idempotency_replays_total{application=\"payment-ledger-service\",endpoint=\"POST /accounts\"}");
    }
}
