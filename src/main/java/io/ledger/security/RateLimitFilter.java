package io.ledger.security;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.OptionalLong;

import io.ledger.model.Caller;
import io.ledger.model.ClientRole;
import io.ledger.repository.RateLimitCounter;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Limits each CLIENT to {@code requestsPerMinute} requests per fixed one-minute window (ADR 0023).
 * Runs right after {@link ApiKeyAuthenticationFilter}, so it knows who is calling; unauthenticated
 * requests (public paths, or a 401 to come) are not counted. ADMIN keys are not limited: they are
 * operators and the load test, not untrusted callers.
 *
 * <p>Every limited response carries {@code RateLimit-Limit}, {@code RateLimit-Remaining} and
 * {@code RateLimit-Reset} (seconds until the window ends). Over the limit: 429 with
 * {@code Retry-After}, before anything else runs, so a rejected request changes nothing.
 */
public class RateLimitFilter extends OncePerRequestFilter {

    static final Duration WINDOW = Duration.ofMinutes(1);

    private static final Logger log = LoggerFactory.getLogger(RateLimitFilter.class);

    private final RateLimitCounter counter;
    private final ObjectMapper objectMapper;
    private final boolean enabled;
    private final int requestsPerMinute;
    private final Counter rejected;
    private final Counter unavailable;

    public RateLimitFilter(RateLimitCounter counter, ObjectMapper objectMapper, MeterRegistry meterRegistry,
                           boolean enabled, int requestsPerMinute) {
        if (requestsPerMinute < 1) {
            throw new IllegalArgumentException("ledger.rate-limit.requests-per-minute must be at least 1");
        }
        this.counter = counter;
        this.objectMapper = objectMapper;
        this.enabled = enabled;
        this.requestsPerMinute = requestsPerMinute;
        this.rejected = Counter.builder("ledger.rate_limit.rejected")
                .description("Requests answered 429 because the client exceeded its rate limit")
                .register(meterRegistry);
        this.unavailable = Counter.builder("ledger.rate_limit.unavailable")
                .description("Requests let through because the rate limit counter (Redis) was unavailable")
                .register(meterRegistry);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Caller caller = currentCaller();
        if (!enabled || caller == null || caller.role() == ClientRole.ADMIN) {
            chain.doFilter(request, response);
            return;
        }

        long nowSeconds = Instant.now().getEpochSecond();
        long window = nowSeconds / WINDOW.toSeconds();
        long resetSeconds = WINDOW.toSeconds() - nowSeconds % WINDOW.toSeconds();

        OptionalLong count = counter.increment(caller.clientId(), window, WINDOW.multipliedBy(2));
        if (count.isEmpty()) {
            unavailable.increment();   // fail open: see RateLimitCounter
            chain.doFilter(request, response);
            return;
        }

        long remaining = Math.max(0, requestsPerMinute - count.getAsLong());
        response.setHeader("RateLimit-Limit", String.valueOf(requestsPerMinute));
        response.setHeader("RateLimit-Remaining", String.valueOf(remaining));
        response.setHeader("RateLimit-Reset", String.valueOf(resetSeconds));

        if (count.getAsLong() > requestsPerMinute) {
            rejected.increment();
            if (count.getAsLong() == requestsPerMinute + 1) {
                // Once per client per window, not per rejected request: a flooding client must not flood the log.
                log.warn("Client {} exceeded its rate limit of {} requests per minute", caller.clientId(),
                        requestsPerMinute);
            }
            response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(resetSeconds));
            ProblemResponses.write(objectMapper, request, response, HttpStatus.TOO_MANY_REQUESTS, "Too many requests",
                    "Rate limit of " + requestsPerMinute + " requests per minute exceeded; retry after "
                            + resetSeconds + " seconds");
            return;
        }
        chain.doFilter(request, response);
    }

    private static Caller currentCaller() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.getPrincipal() instanceof Caller caller ? caller : null;
    }
}
