package io.ledger.dto;

import io.ledger.model.ClientRole;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** Body of {@code POST /admin/clients}. */
public record CreateClientRequest(@NotBlank @Size(max = 100) String name, @NotNull ClientRole role) {
}
