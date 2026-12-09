package io.ledger.dto;

import java.time.Instant;

import io.ledger.model.ClientRole;

/**
 * A created API client.
 *
 * @param apiKey the plain key, returned ONCE on creation. The server keeps only its hash, and an
 *               idempotent replay of the same request returns {@code null} here (ADR 0020).
 */
public record ClientResponse(long id, String name, ClientRole role, Instant createdAt, String apiKey) {

    public ClientResponse withoutKey() {
        return new ClientResponse(id, name, role, createdAt, null);
    }
}
