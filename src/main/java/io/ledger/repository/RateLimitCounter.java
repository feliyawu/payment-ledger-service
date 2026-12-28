package io.ledger.repository;

import java.time.Duration;
import java.util.List;
import java.util.OptionalLong;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Repository;

/**
 * Request counters per API client and time window, in Redis (ADR 0023). Redis is shared by every
 * app instance, so the limit holds for the whole service, not per instance.
 *
 * <p>Fails open: if Redis is down or slow, {@link #increment} returns empty and the caller lets the
 * request through. Rate limiting protects capacity; it must not take the ledger down with it.
 */
@Repository
public class RateLimitCounter {

    private static final Logger log = LoggerFactory.getLogger(RateLimitCounter.class);
    private static final String KEY_PREFIX = "ledger:ratelimit:";

    // INCR and EXPIRE in one atomic step: two requests can never both see "1", and a counter can
    // never be left without an expiry if the app dies between the two commands.
    private static final RedisScript<Long> INCREMENT = new DefaultRedisScript<>("""
            local count = redis.call('INCR', KEYS[1])
            if count == 1 then
              redis.call('EXPIRE', KEYS[1], ARGV[1])
            end
            return count
            """, Long.class);

    private final StringRedisTemplate redis;

    public RateLimitCounter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /**
     * Counts one request of {@code clientId} in window {@code window} and returns the new count,
     * or empty if Redis could not be reached.
     *
     * @param expireAfter how long Redis keeps the counter; longer than the window, so clock skew
     *                    between instances cannot drop a counter that is still in use
     */
    public OptionalLong increment(long clientId, long window, Duration expireAfter) {
        try {
            Long count = redis.execute(INCREMENT, List.of(KEY_PREFIX + clientId + ":" + window),
                    String.valueOf(expireAfter.toSeconds()));
            return count == null ? OptionalLong.empty() : OptionalLong.of(count);
        } catch (Exception e) {
            log.warn("Rate limit counter unavailable for client {}, allowing the request: {}", clientId, e.toString());
            return OptionalLong.empty();
        }
    }
}
