package io.ledger.integration;

import static org.assertj.core.api.Assertions.assertThat;

import io.ledger.TestcontainersConfiguration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/** The Maven build puts the Vite output in static resources; Spring Boot serves it at "/". */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class LedgerExplorerUiIT {

    @Autowired
    private TestRestTemplate rest;

    @Test
    void rootServesTheLedgerExplorer() {
        ResponseEntity<String> page = rest.getForEntity("/", String.class);

        assertThat(page.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(page.getBody()).contains("<title>Ledger Explorer</title>").contains("/assets/");
    }
}
