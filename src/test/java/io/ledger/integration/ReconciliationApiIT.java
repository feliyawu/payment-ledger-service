package io.ledger.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import io.ledger.TestcontainersConfiguration;
import io.ledger.dto.ReconciliationResponse;
import io.ledger.model.AccountType;
import io.ledger.service.AccountService;
import io.ledger.service.LedgerService;
import io.ledger.service.ReconciliationService;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class ReconciliationApiIT {

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private AccountService accountService;

    @Autowired
    private LedgerService ledgerService;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private TransactionTemplate transactions;

    private TransferTestSupport support;

    @BeforeEach
    void setUp() {
        support = new TransferTestSupport(rest, accountService, ledgerService);
    }

    @Test
    void reportsExactlyTheAccountWhoseCachedBalanceWasTamperedWith() {
        long alice = support.fundedCustomer(1_000);
        long bob = support.createAccount(AccountType.CUSTOMER, "IDR");
        support.transfer(alice, bob, 250);

        // Simulate a bug: change the cache without a ledger line. (Ledger lines themselves are
        // append-only, so the cache is the only thing that can drift.)
        jdbc.update("update accounts set balance = balance + 7 where id = ?", bob);
        try {
            ResponseEntity<ReconciliationResponse> response = runReconciliation();

            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            ReconciliationResponse run = response.getBody();
            assertThat(run.accountsChecked()).isGreaterThanOrEqualTo(3);
            assertThat(run.mismatches()).containsExactly(new ReconciliationResponse.Mismatch(bob, 257, 250));

            ReconciliationResponse fetched =
                    rest.getForObject(response.getHeaders().getLocation(), ReconciliationResponse.class);
            assertThat(fetched).isEqualTo(run);
        } finally {
            jdbc.update("update accounts set balance = balance - 7 where id = ?", bob);
        }
    }

    @Test
    void consistentLedgerHasNoMismatches() {
        support.fundedCustomer(500);

        ResponseEntity<ReconciliationResponse> response = runReconciliation();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody().mismatches()).isEmpty();
    }

    @Test
    void secondRunWhileOneIsInProgressReturns409() {
        // Hold the same advisory lock a running reconciliation would hold.
        ResponseEntity<String> response = transactions.execute(status -> {
            jdbc.queryForObject("select pg_advisory_xact_lock(?)", Object.class,
                    ReconciliationService.RECONCILIATION_LOCK_ID);
            return rest.postForEntity("/reconciliations", new HttpEntity<>(headers()), String.class);
        });

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void unknownRunReturns404() {
        ResponseEntity<String> response = rest.getForEntity("/reconciliations/{id}", String.class, Long.MAX_VALUE);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    private ResponseEntity<ReconciliationResponse> runReconciliation() {
        return rest.postForEntity("/reconciliations", new HttpEntity<>(headers()), ReconciliationResponse.class);
    }

    private static HttpHeaders headers() {
        HttpHeaders headers = new HttpHeaders();
        headers.set("Idempotency-Key", UUID.randomUUID().toString());
        return headers;
    }
}
