package io.ledger.integration;

import io.ledger.TestcontainersConfiguration;
import io.ledger.model.AccountType;
import io.ledger.service.AccountService;
import io.ledger.service.LedgerService;

import static org.assertj.core.api.Assertions.assertThat;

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

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class TransferApiIT {

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private AccountService accountService;

    @Autowired
    private LedgerService ledgerService;

    @Autowired
    private JdbcTemplate jdbc;

    private TransferTestSupport support;

    @BeforeEach
    void setUp() {
        support = new TransferTestSupport(rest, accountService, ledgerService);
    }

    @Test
    void transferMovesMoneyAndKeepsCacheConsistent() {
        long alice = support.fundedCustomer(10_000);
        long bob = support.createAccount(AccountType.CUSTOMER, "IDR");

        ResponseEntity<String> response = support.transfer(alice, bob, 2_500);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody()).contains("\"journalEntryId\"").contains("\"amount\":2500");
        assertThat(support.consistentBalance(alice)).isEqualTo(7_500);
        assertThat(support.consistentBalance(bob)).isEqualTo(2_500);
    }

    @Test
    void insufficientFundsReturns422AndChangesNothing() {
        long alice = support.fundedCustomer(1_000);
        long bob = support.createAccount(AccountType.CUSTOMER, "IDR");

        ResponseEntity<String> response = support.transfer(alice, bob, 1_001);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(response.getBody()).contains("Insufficient funds");
        assertThat(support.consistentBalance(alice)).isEqualTo(1_000);
        assertThat(support.consistentBalance(bob)).isZero();
    }

    @Test
    void sameAccountReturns422() {
        long alice = support.fundedCustomer(1_000);

        assertThat(support.transfer(alice, alice, 100).getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
    }

    @Test
    void currencyMismatchReturns422() {
        long alice = support.fundedCustomer(1_000);
        long usd = support.createAccount(AccountType.CUSTOMER, "USD");

        assertThat(support.transfer(alice, usd, 100).getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
    }

    @Test
    void unknownAccountReturns404() {
        long alice = support.fundedCustomer(1_000);

        assertThat(support.transfer(alice, 999_999, 100).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void nonPositiveAmountReturns400() {
        long alice = support.fundedCustomer(1_000);
        long bob = support.createAccount(AccountType.CUSTOMER, "IDR");

        assertThat(support.transfer(alice, bob, 0).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(support.transfer(alice, bob, -5).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void missingIdempotencyKeyReturns400() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        String body = "{\"fromAccountId\":1,\"toAccountId\":2,\"amount\":100}";

        ResponseEntity<String> response = rest.postForEntity("/transfers", new HttpEntity<>(body, headers), String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void databaseRejectsNegativeCustomerBalanceEvenIfJavaIsBypassed() {
        long alice = support.fundedCustomer(1_000);

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> jdbc.update("UPDATE accounts SET balance = -1 WHERE id = ?", alice))
                .hasStackTraceContaining("accounts_balance_non_negative");
    }
}
