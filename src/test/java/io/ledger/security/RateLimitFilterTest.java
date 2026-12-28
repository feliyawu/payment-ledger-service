package io.ledger.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.OptionalLong;

import io.ledger.model.Caller;
import io.ledger.model.ClientRole;
import io.ledger.repository.RateLimitCounter;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

class RateLimitFilterTest {

    private static final int LIMIT = 5;

    private final RateLimitCounter counter = mock(RateLimitCounter.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final RateLimitFilter filter = new RateLimitFilter(counter, new ObjectMapper(), meters, true, LIMIT);
    private final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/accounts/1");
    private final MockHttpServletResponse response = new MockHttpServletResponse();
    private final MockFilterChain chain = new MockFilterChain();

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void clientUnderTheLimitPassesWithHeaders() throws Exception {
        authenticate(7, ClientRole.CLIENT);
        when(counter.increment(any(Long.class), anyLong(), any())).thenReturn(OptionalLong.of(2));

        filter.doFilter(request, response, chain);

        assertThat(chain.getRequest()).isNotNull();   // passed on
        assertThat(response.getHeader("RateLimit-Limit")).isEqualTo("5");
        assertThat(response.getHeader("RateLimit-Remaining")).isEqualTo("3");
        assertThat(Integer.parseInt(response.getHeader("RateLimit-Reset"))).isBetween(1, 60);
    }

    @Test
    void clientOverTheLimitGets429AndTheRequestStopsHere() throws Exception {
        authenticate(7, ClientRole.CLIENT);
        when(counter.increment(any(Long.class), anyLong(), any())).thenReturn(OptionalLong.of(LIMIT + 1));

        filter.doFilter(request, response, chain);

        assertThat(chain.getRequest()).isNull();      // nothing behind the filter ran
        assertThat(response.getStatus()).isEqualTo(429);
        assertThat(response.getHeader("RateLimit-Remaining")).isEqualTo("0");
        assertThat(Integer.parseInt(response.getHeader("Retry-After"))).isBetween(1, 60);
        assertThat(response.getContentAsString()).contains("Too many requests");
        assertThat(meters.get("ledger.rate_limit.rejected").counter().count()).isEqualTo(1);
    }

    @Test
    void adminIsNotCounted() throws Exception {
        authenticate(1, ClientRole.ADMIN);

        filter.doFilter(request, response, chain);

        assertThat(chain.getRequest()).isNotNull();
        verify(counter, never()).increment(any(Long.class), anyLong(), any());
        assertThat(response.getHeader("RateLimit-Limit")).isNull();
    }

    @Test
    void unauthenticatedRequestIsNotCounted() throws Exception {
        filter.doFilter(request, response, chain);

        assertThat(chain.getRequest()).isNotNull();
        verify(counter, never()).increment(any(Long.class), anyLong(), any());
    }

    @Test
    void redisDownLetsTheRequestThrough() throws Exception {
        authenticate(7, ClientRole.CLIENT);
        when(counter.increment(any(Long.class), anyLong(), any())).thenReturn(OptionalLong.empty());

        filter.doFilter(request, response, chain);

        assertThat(chain.getRequest()).isNotNull();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(meters.get("ledger.rate_limit.unavailable").counter().count()).isEqualTo(1);
    }

    private static void authenticate(long clientId, ClientRole role) {
        Caller caller = new Caller(clientId, role);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                caller, null, List.of(new SimpleGrantedAuthority("ROLE_" + role.name()))));
    }
}
