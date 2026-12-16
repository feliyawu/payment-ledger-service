package io.ledger.controller;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.function.Function;
import java.util.function.Supplier;

import io.ledger.model.Caller;
import io.ledger.model.IdempotentResponse;
import io.ledger.service.IdempotencyService;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.micrometer.core.instrument.MeterRegistry;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.servlet.HandlerMapping;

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
     * @param caller    the authenticated client; keys are scoped per client (ADR 0020)
     * @param endpoint  e.g. {@code "POST /transfers"} or {@code "POST /transfers/42/reversal"}; part
     *                  of the fingerprint, so one key cannot be reused across endpoints or across
     *                  the resources in the path (reversing entry 42 is not reversing entry 43)
     * @param request   the validated request body
     * @param status    status of a successful first response
     * @param action    the real work; runs at most once per key
     * @param location  builds the Location header from the result, or {@code null} for none
     */
    public <T> ResponseEntity<String> handle(
            Caller caller, String key, String endpoint, Object request, HttpStatus status,
            Supplier<T> action, Function<T, URI> location) {
        return handle(caller, key, endpoint, request, status, action, location, null);
    }

    /**
     * Same as above, for a result that carries a secret (a new API key): the client receives the
     * full result once, but only {@code storedView(result)} is persisted for replays (ADR 0020).
     */
    public <T> ResponseEntity<String> handle(
            Caller caller, String key, String endpoint, Object request, HttpStatus status,
            Supplier<T> action, Function<T, URI> location, Function<T, ?> storedView) {
        // Hash the re-serialized record, not the raw bytes: whitespace or field order in the
        // client's JSON must not turn a genuine retry into a 409.
        String requestHash = sha256(endpoint + "\n" + toJson(request));

        IdempotentResponse response = idempotencyService.execute(caller.clientId(), key, requestHash, () -> {
            T result = action.get();
            URI uri = location == null ? null : location.apply(result);
            IdempotentResponse fresh =
                    IdempotentResponse.fresh(status.value(), toJson(result), uri == null ? null : uri.toString());
            return storedView == null ? fresh : fresh.withStoredBody(toJson(storedView.apply(result)));
        });

        ResponseEntity.BodyBuilder builder = ResponseEntity.status(response.status())
                .contentType(MediaType.APPLICATION_JSON);
        if (response.location() != null) {
            builder.location(URI.create(response.location()));
        }
        if (response.replayed()) {
            builder.header(REPLAYED_HEADER, "true");
            // Many replays = clients retrying a lot (timeouts?). Worth watching per endpoint.
            meterRegistry.counter("ledger.idempotency.replays", "endpoint", metricEndpoint(endpoint)).increment();
        }
        return builder.body(response.body());
    }

    /**
     * The endpoint as a metric label: the route template ({@code POST /transfers/{entryId}/reversal}),
     * never the concrete path. A label with ids in it would create a new time series for every
     * refund or capture, and Prometheus slows down as series pile up. The fingerprint above keeps
     * the concrete path on purpose.
     */
    private static String metricEndpoint(String endpoint) {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            Object pattern = attributes.getRequest().getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
            if (pattern != null) {
                return attributes.getRequest().getMethod() + " " + pattern;
            }
        }
        return endpoint;   // outside an HTTP request (unit tests): fall back to what the caller passed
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
