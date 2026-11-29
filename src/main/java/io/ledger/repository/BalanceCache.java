package io.ledger.repository;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import io.ledger.dto.BalanceResponse;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Redis read cache for {@code GET /accounts/{id}/balance} (ADR 0011).
 *
 * <p>Display only. Transfers never read it: balance checks always use PostgreSQL under a row lock.
 * Every Redis error is swallowed and treated as a cache miss, so Redis being down makes reads
 * slower, never wrong or failing.
 */
@Repository
public class BalanceCache {

    private static final Logger log = LoggerFactory.getLogger(BalanceCache.class);
    private static final String KEY_PREFIX = "ledger:balance:";

    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;
    private final boolean enabled;
    private final Duration ttl;

    public BalanceCache(
            StringRedisTemplate redis,
            ObjectMapper objectMapper,
            @Value("${ledger.balance-cache.enabled:true}") boolean enabled,
            @Value("${ledger.balance-cache.ttl:30s}") Duration ttl) {
        this.redis = redis;
        this.objectMapper = objectMapper;
        this.enabled = enabled;
        this.ttl = ttl;
    }

    public Optional<BalanceResponse> get(long accountId) {
        if (!enabled) {
            return Optional.empty();
        }
        try {
            String json = redis.opsForValue().get(key(accountId));
            return json == null ? Optional.empty() : Optional.of(objectMapper.readValue(json, BalanceResponse.class));
        } catch (Exception e) {
            log.warn("Balance cache read failed for account {}, using database: {}", accountId, e.toString());
            return Optional.empty();
        }
    }

    public void put(BalanceResponse balance) {
        if (!enabled) {
            return;
        }
        try {
            // TTL bounds how long a stale value can survive the race described in ADR 0011.
            redis.opsForValue().set(key(balance.accountId()), objectMapper.writeValueAsString(balance), ttl);
        } catch (Exception e) {
            log.warn("Balance cache write failed for account {}: {}", balance.accountId(), e.toString());
        }
    }

    /**
     * Evicts the accounts once the current transaction has COMMITTED. Evicting earlier would let a
     * concurrent reader load the old balance from the database and put it back into the cache.
     * Outside a transaction (unit tests) it evicts immediately.
     */
    public void evictAfterCommit(Collection<Long> accountIds) {
        if (!enabled) {
            return;
        }
        List<Long> ids = List.copyOf(accountIds);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    evict(ids);
                }
            });
        } else {
            evict(ids);
        }
    }

    private void evict(List<Long> accountIds) {
        try {
            redis.delete(accountIds.stream().map(BalanceCache::key).toList());
        } catch (Exception e) {
            // The TTL still expires the entry; the stale window is at most ttl.
            log.warn("Balance cache eviction failed for accounts {}: {}", accountIds, e.toString());
        }
    }

    static String key(long accountId) {
        return KEY_PREFIX + accountId;
    }
}
