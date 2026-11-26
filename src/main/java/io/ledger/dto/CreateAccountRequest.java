package io.ledger.dto;

import io.ledger.model.AccountType;
import io.ledger.validation.CurrencyCode;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record CreateAccountRequest(
        @NotBlank @Size(max = 100) String name,
        @NotNull AccountType type,
        @NotNull @CurrencyCode String currency) {
}
