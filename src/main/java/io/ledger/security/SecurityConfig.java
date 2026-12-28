package io.ledger.security;

import io.ledger.repository.ApiClientRepository;
import io.ledger.repository.RateLimitCounter;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.micrometer.core.instrument.MeterRegistry;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;

/**
 * Who may call what (ADR 0020). Per-account rules (you may only use your own accounts) are not
 * here but in the services ({@code AccessPolicy}), because they depend on data, not on the URL.
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

    @Bean
    SecurityFilterChain apiSecurity(HttpSecurity http, ApiClientRepository clients, ObjectMapper objectMapper,
                                    MeterRegistry meterRegistry, RateLimitCounter rateLimitCounter,
                                    @Value("${ledger.rate-limit.enabled:true}") boolean rateLimitEnabled,
                                    @Value("${ledger.rate-limit.requests-per-minute:600}") int requestsPerMinute)
            throws Exception {
        return http
                // Stateless API: no session, no cookies, so no CSRF risk and no login form.
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .addFilterBefore(new ApiKeyAuthenticationFilter(clients, objectMapper, meterRegistry),
                        AnonymousAuthenticationFilter.class)
                // After authentication (it needs the caller), before any work (ADR 0023).
                .addFilterAfter(new RateLimitFilter(rateLimitCounter, objectMapper, meterRegistry,
                        rateLimitEnabled, requestsPerMinute), ApiKeyAuthenticationFilter.class)
                .authorizeHttpRequests(auth -> auth
                        // Public: the demo UI page and its assets (the UI then sends the key),
                        // API docs, health probes, and metrics (restrict by network in production).
                        .requestMatchers(HttpMethod.GET, "/", "/index.html", "/assets/**", "/favicon.*").permitAll()
                        .requestMatchers("/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs/**").permitAll()
                        .requestMatchers("/actuator/health/**", "/actuator/info", "/actuator/prometheus").permitAll()
                        .requestMatchers("/error").permitAll()
                        // Operator-only endpoints.
                        .requestMatchers("/admin/**", "/reconciliations/**").hasRole("ADMIN")
                        .anyRequest().authenticated())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, ex) -> ProblemResponses.write(objectMapper,
                                request, response, HttpStatus.UNAUTHORIZED, "Authentication required",
                                "Send your API key in the " + ApiKeyAuthenticationFilter.HEADER + " header"))
                        .accessDeniedHandler((request, response, ex) -> ProblemResponses.write(objectMapper,
                                request, response, HttpStatus.FORBIDDEN, "Forbidden",
                                "This API key may not call this endpoint")))
                .build();
    }
}
