package io.ledger.transfer;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;

import io.ledger.account.AccountService;
import io.ledger.account.AccountType;
import io.ledger.account.CreateAccountRequest;
import io.ledger.ledger.BalanceResponse;
import io.ledger.ledger.LedgerService;

import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

/**
 * Shared helpers for transfer integration tests: create accounts, fund them, call the API.
 */
record TransferTestSupport(TestRestTemplate rest, AccountService accounts, LedgerService ledger) {

    long createAccount(AccountType type, String currency) {
        return accounts.create(new CreateAccountRequest("test", type, currency)).id();
    }

    /** Creates a CUSTOMER account holding {@code amount}, funded from a fresh SYSTEM account. */
    long fundedCustomer(long amount) {
        long funding = createAccount(AccountType.SYSTEM, "IDR");
        long customer = createAccount(AccountType.CUSTOMER, "IDR");
        assertThat(transfer(funding, customer, amount).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return customer;
    }

    ResponseEntity<String> transfer(long from, long to, long amount) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Idempotency-Key", UUID.randomUUID().toString());
        Map<String, Object> body = Map.of("fromAccountId", from, "toAccountId", to, "amount", amount);
        return rest.postForEntity("/transfers", new HttpEntity<>(body, headers), String.class);
    }

    long cachedBalance(long accountId) {
        ResponseEntity<BalanceResponse> response =
                rest.getForEntity("/accounts/{id}/balance", BalanceResponse.class, accountId);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return response.getBody().balance();
    }

    /** Asserts the cached balance equals the source of truth (sum of ledger lines) and returns it. */
    long consistentBalance(long accountId) {
        long cached = cachedBalance(accountId);
        assertThat(cached).as("cached balance of account %d", accountId)
                .isEqualTo(ledger.derivedBalanceOf(accountId));
        return cached;
    }
}
