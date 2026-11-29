package io.ledger.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;

import io.ledger.dto.BalanceResponse;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@ExtendWith(MockitoExtension.class)
class BalanceCacheTest {

    private static final Duration TTL = Duration.ofSeconds(30);

    @Mock
    private StringRedisTemplate redis;

    @Mock
    private ValueOperations<String, String> values;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @AfterEach
    void clearSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void hitReturnsCachedBalance() {
        when(redis.opsForValue()).thenReturn(values);
        when(values.get("ledger:balance:7")).thenReturn("{\"accountId\":7,\"currency\":\"IDR\",\"balance\":500}");

        assertThat(cache(true).get(7)).contains(new BalanceResponse(7L, "IDR", 500));
    }

    @Test
    void redisFailureIsTreatedAsMissNotAsError() {
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(anyString())).thenThrow(new RedisConnectionFailureException("down"));

        assertThat(cache(true).get(7)).isEmpty();
    }

    @Test
    void putStoresJsonWithTtl() {
        when(redis.opsForValue()).thenReturn(values);

        cache(true).put(new BalanceResponse(7L, "IDR", 500));

        verify(values).set("ledger:balance:7", "{\"accountId\":7,\"currency\":\"IDR\",\"balance\":500}", TTL);
    }

    @Test
    void evictionWaitsForCommit() {
        TransactionSynchronizationManager.initSynchronization();

        cache(true).evictAfterCommit(List.of(1L, 2L));
        verify(redis, never()).delete(anyCollection());

        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        verify(redis).delete(List.of("ledger:balance:1", "ledger:balance:2"));
    }

    @Test
    void disabledCacheNeverTouchesRedis() {
        BalanceCache cache = cache(false);

        assertThat(cache.get(7)).isEmpty();
        cache.put(new BalanceResponse(7L, "IDR", 500));
        cache.evictAfterCommit(List.of(7L));

        verifyNoInteractions(redis);
    }

    private BalanceCache cache(boolean enabled) {
        return new BalanceCache(redis, objectMapper, enabled, TTL);
    }
}
