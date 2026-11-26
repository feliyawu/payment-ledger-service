package io.ledger.dto;

import java.time.Instant;

import io.ledger.model.Account;
import io.ledger.model.AccountType;

public record AccountResponse(Long id, String name, AccountType type, String currency, Instant createdAt) {

    public static AccountResponse from(Account account) {
        return new AccountResponse(
                account.getId(),
                account.getName(),
                account.getType(),
                account.getCurrency(),
                account.getCreatedAt());
    }
}
