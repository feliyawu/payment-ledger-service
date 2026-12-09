package io.ledger.model;

/**
 * A response that can be stored and replayed byte-for-byte.
 *
 * @param status     HTTP status code
 * @param body       JSON body exactly as sent to the client
 * @param location   value of the Location header, or {@code null}
 * @param replayed   {@code true} when served from a stored response instead of running the request
 * @param storedBody what is persisted for replays. Equal to {@code body}, except for a response that
 *                   carries a secret (a new API key): then the stored copy leaves it out (ADR 0020).
 */
public record IdempotentResponse(int status, String body, String location, boolean replayed, String storedBody) {

    public IdempotentResponse(int status, String body, String location, boolean replayed) {
        this(status, body, location, replayed, body);
    }

    public static IdempotentResponse fresh(int status, String body, String location) {
        return new IdempotentResponse(status, body, location, false);
    }

    public IdempotentResponse withStoredBody(String stored) {
        return new IdempotentResponse(status, body, location, replayed, stored);
    }
}
