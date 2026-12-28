package io.ledger.security;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import io.ledger.model.ApiClient;
import io.ledger.model.Caller;
import io.ledger.repository.ApiClientRepository;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates a request by its {@code X-API-Key} header (ADR 0020).
 *
 * <ul>
 *   <li>No header: continue unauthenticated. Public paths work; protected ones get 401 from the
 *       entry point in {@link SecurityConfig}.</li>
 *   <li>Unknown, expired or deactivated key: 401 right here. A wrong key is never treated as "no key".</li>
 *   <li>Valid key: the {@link Caller} becomes the principal, with authority ROLE_CLIENT or ROLE_ADMIN.</li>
 * </ul>
 */
public class ApiKeyAuthenticationFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-API-Key";

    private final ApiClientRepository clients;
    private final ObjectMapper objectMapper;
    private final Counter failures;

    public ApiKeyAuthenticationFilter(ApiClientRepository clients, ObjectMapper objectMapper, MeterRegistry meterRegistry) {
        this.clients = clients;
        this.objectMapper = objectMapper;
        this.failures = Counter.builder("ledger.auth.failures")
                .description("Requests with an unknown or deactivated API key")
                .register(meterRegistry);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String apiKey = request.getHeader(HEADER);
        if (apiKey == null || apiKey.isBlank()) {
            chain.doFilter(request, response);
            return;
        }

        // Look up by hash: the plain key is never stored or compared. A previous key still in its
        // grace period after a rotation also matches (ADR 0022).
        Optional<ApiClient> client = clients.findActiveByKey(ApiKeys.hash(apiKey.strip()), Instant.now());
        if (client.isEmpty()) {
            failures.increment();
            ProblemResponses.write(objectMapper, request, response, HttpStatus.UNAUTHORIZED,
                    "Invalid API key", "The " + HEADER + " header does not match an active client");
            return;
        }

        Caller caller = client.get().toCaller();
        var authentication = new UsernamePasswordAuthenticationToken(
                caller, null, List.of(new SimpleGrantedAuthority("ROLE_" + caller.role().name())));
        SecurityContextHolder.getContext().setAuthentication(authentication);
        try {
            chain.doFilter(request, response);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
