package io.ledger.dto;

import java.time.Instant;

import io.ledger.model.ApiClient;
import io.ledger.model.ClientRole;

/**
 * An API client, as the admin endpoints return it.
 *
 * @param apiKey                the plain key, returned ONCE, on creation or rotation. The server
 *                              keeps only its hash, and an idempotent replay of the same request
 *                              returns {@code null} here (ADR 0020, ADR 0022)
 * @param previousKeyValidUntil after a rotation: when the previous key stops working; {@code null}
 *                              if no previous key is valid
 */
public record ClientResponse(long id, String name, ClientRole role, boolean active, Instant createdAt,
                             Instant previousKeyValidUntil, String apiKey) {

    public static ClientResponse of(ApiClient client, Instant now, String apiKey) {
        return new ClientResponse(client.getId(), client.getName(), client.getRole(), client.isActive(),
                client.getCreatedAt(), client.previousKeyValidUntil(now), apiKey);
    }

    public ClientResponse withoutKey() {
        return new ClientResponse(id, name, role, active, createdAt, previousKeyValidUntil, null);
    }
}
