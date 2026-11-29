package io.ledger.integration;

import static org.assertj.core.api.Assertions.assertThat;

import io.ledger.TestcontainersConfiguration;
import io.ledger.model.AccountType;
import io.ledger.service.AccountService;
import io.ledger.service.LedgerService;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class BalanceCacheIT {

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private AccountService accountService;

    @Autowired
    private LedgerService ledgerService;

    @Autowired
    private StringRedisTemplate redis;

    private TransferTestSupport support;

    @BeforeEach
    void setUp() {
        support = new TransferTestSupport(rest, accountService, ledgerService);
    }

    @Test
    void balanceReadFillsCacheAndTransferEvictsIt() {
        long alice = support.fundedCustomer(1_000);
        long bob = support.createAccount(AccountType.CUSTOMER, "IDR");

        assertThat(support.cachedBalance(alice)).isEqualTo(1_000);
        assertThat(redis.hasKey(key(alice))).isTrue();

        support.transfer(alice, bob, 400);

        assertThat(redis.hasKey(key(alice))).as("evicted after commit").isFalse();
        assertThat(support.consistentBalance(alice)).isEqualTo(600);
        assertThat(support.consistentBalance(bob)).isEqualTo(400);
    }

    @Test
    void readsAreServedFromRedisWhenPresent() {
        long alice = support.fundedCustomer(1_000);
        support.cachedBalance(alice);   // fill the cache

        // Overwrite the cached value: if the next read returns it, the read came from Redis.
        redis.opsForValue().set(key(alice), "{\"accountId\":" + alice + ",\"currency\":\"IDR\",\"balance\":42}");
        try {
            assertThat(support.cachedBalance(alice)).isEqualTo(42);
        } finally {
            redis.delete(key(alice));
        }
    }

    private static String key(long accountId) {
        return "ledger:balance:" + accountId;
    }
}
