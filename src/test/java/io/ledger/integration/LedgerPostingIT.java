package io.ledger.integration;

import static io.ledger.TestCallers.ADMIN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import io.ledger.TestcontainersConfiguration;
import io.ledger.dto.BalanceResponse;
import io.ledger.dto.CreateAccountRequest;
import io.ledger.exception.InvalidJournalEntryException;
import io.ledger.model.AccountType;
import io.ledger.model.JournalEntry;
import io.ledger.model.PostingLine;
import io.ledger.service.AccountService;
import io.ledger.service.LedgerService;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

/**
 * End-to-end: LedgerService -> PostgreSQL -> balance endpoint.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class LedgerPostingIT {

    @Autowired
    private LedgerService ledgerService;

    @Autowired
    private AccountService accountService;

    @Autowired
    private TestRestTemplate restTemplate;

    @Test
    void postedEntryChangesBalances() {
        long funding = createAccount(AccountType.SYSTEM);
        long alice = createAccount(AccountType.CUSTOMER);

        JournalEntry entry = ledgerService.post("top-up", List.of(
                new PostingLine(funding, -100_000),
                new PostingLine(alice, 100_000)));

        assertThat(entry.getId()).isNotNull();
        assertThat(balance(alice)).isEqualTo(100_000).isEqualTo(ledgerService.derivedBalanceOf(alice));
        assertThat(balance(funding)).isEqualTo(-100_000).isEqualTo(ledgerService.derivedBalanceOf(funding));
    }

    @Test
    void rejectedEntryLeavesNoTrace() {
        long funding = createAccount(AccountType.SYSTEM);
        long alice = createAccount(AccountType.CUSTOMER);

        assertThatThrownBy(() -> ledgerService.post("broken", List.of(
                new PostingLine(funding, -100_000),
                new PostingLine(alice, 99_999))))
                .isInstanceOf(InvalidJournalEntryException.class);

        assertThat(balance(alice)).isZero();
    }

    @Test
    void balanceOfUnknownAccountReturns404() {
        ResponseEntity<String> response = restTemplate.getForEntity("/accounts/999999/balance", String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
    }

    private long createAccount(AccountType type) {
        return accountService.create(ADMIN, new CreateAccountRequest("test", type, "IDR")).id();
    }

    private long balance(long accountId) {
        ResponseEntity<BalanceResponse> response =
                restTemplate.getForEntity("/accounts/{id}/balance", BalanceResponse.class, accountId);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return response.getBody().balance();
    }
}
