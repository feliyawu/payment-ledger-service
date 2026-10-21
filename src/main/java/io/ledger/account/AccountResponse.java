package io.ledger.account;

import java.time.Instant;

public record AccountResponse(Long id, String name, AccountType type, String currency, Instant createdAt) {

    static AccountResponse from(Account account) {
        return new AccountResponse(
                account.getId(),
                account.getName(),
                account.getType(),
                account.getCurrency(),
                account.getCreatedAt());
    }
}
