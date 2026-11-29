package io.ledger.controller;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.function.Function;
import java.util.function.Supplier;

import io.ledger.model.IdempotentResponse;
import io.ledger.service.IdempotencyService;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.micrometer.core.instrument.MeterRegistry;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

/**
 * HTTP side of idempotency, shared by all write endpoints: fingerprints the request, turns the
 * result into JSON, and builds the HTTP response. The decision "run or replay" lives in
 * {@link IdempotencyService}.
 */
@Component
public class IdempotentRequests {

    static final String REPLAYED_HEADER = "Idempotent-Replayed";

    private final IdempotencyService idempotencyService;
    private final ObjectMapper objectMapper;
    private final MeterRegistry meterRegistry;

    public IdempotentRequests(IdempotencyService idempotencyService, ObjectMapper objectMapper, MeterRegistry meterRegistry) {
        this.idempotencyService = idempotencyService;
        this.objectMapper = objectMapper;
        this.meterRegistry = meterRegistry;
    }

    /**
     * @param endpoint  e.g. {@code "POST /transfers"}; part of the fingerprint, so one key cannot
     *                  be reused across endpoints
     * @param request   the validated request body
     * @param status    status of a successful first response
     * @param action    the real work; runs at most once per key
     * @param location  builds the Location header from the result, or {@code null} for none
     */
    public <T> ResponseEntity<String> handle(
            String key, String endpoint, Object request, HttpStatus status,
            Supplier<T> action, Function<T, URI> location) {
        // Hash the re-serialized record, not the raw bytes: whitespace or field order in the
        // client's JSON must not turn a genuine retry into a 409.
        String requestHash = sha256(endpoint + "\n" + toJson(request));

        IdempotentResponse response = idempotencyService.execute(key, requestHash, () -> {
            T result = action.get();
            URI uri = location == null ? null : location.apply(result);
            return IdempotentResponse.fresh(status.value(), toJson(result), uri == null ? null : uri.toString());
        });

        ResponseEntity.BodyBuilder builder = ResponseEntity.status(response.status())
                .contentType(MediaType.APPLICATION_JSON);
        if (response.location() != null) {
            builder.location(URI.create(response.location()));
        }
        if (response.replayed()) {
            builder.header(REPLAYED_HEADER, "true");
            // Many replays = clients retrying a lot (timeouts?). Worth watching per endpoint.
            meterRegistry.counter("ledger.idempotency.replays", "endpoint", endpoint).increment();
        }
        return builder.body(response.body());
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialize " + value.getClass().getSimpleName(), e);
        }
    }

    static String sha256(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by every JVM", e);
        }
    }
}
