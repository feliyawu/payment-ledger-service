package io.ledger.model;

/**
 * A response that can be stored and replayed byte-for-byte.
 *
 * @param status   HTTP status code
 * @param body     JSON body exactly as sent to the client
 * @param location value of the Location header, or {@code null}
 * @param replayed {@code true} when served from a stored response instead of running the request
 */
public record IdempotentResponse(int status, String body, String location, boolean replayed) {

    public static IdempotentResponse fresh(int status, String body, String location) {
        return new IdempotentResponse(status, body, location, false);
    }
}
