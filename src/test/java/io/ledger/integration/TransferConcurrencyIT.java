package io.ledger.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;
import java.util.stream.Collectors;

import io.ledger.TestcontainersConfiguration;
import io.ledger.model.AccountType;
import io.ledger.service.AccountService;
import io.ledger.service.LedgerService;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;

/**
 * Fires many transfers at the same time through the real HTTP API and PostgreSQL.
 * A start latch releases all threads together to maximise contention on the same rows.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class TransferConcurrencyIT {

    private static final int THREADS = 32;

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private AccountService accountService;

    @Autowired
    private LedgerService ledgerService;

    private TransferTestSupport support;
    private ExecutorService executor;

    @BeforeEach
    void setUp() {
        support = new TransferTestSupport(rest, accountService, ledgerService);
        executor = Executors.newFixedThreadPool(THREADS);
    }

    @AfterEach
    void tearDown() {
        executor.shutdownNow();
    }

    @Test
    void hundredParallelTransfersFromOneAccountNeverOverspend() throws Exception {
        long alice = support.fundedCustomer(500);
        long bob = support.createAccount(AccountType.CUSTOMER, "IDR");

        List<Callable<HttpStatusCode>> tasks = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            tasks.add(() -> support.transfer(alice, bob, 10).getStatusCode());
        }
        Map<HttpStatusCode, Long> statuses = runTogether(tasks);

        // 500 / 10 = exactly 50 transfers fit; every other one must be rejected, none may fail with 5xx.
        assertThat(statuses).containsOnlyKeys(HttpStatus.CREATED, HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(statuses.get(HttpStatus.CREATED)).isEqualTo(50);
        assertThat(statuses.get(HttpStatus.UNPROCESSABLE_ENTITY)).isEqualTo(50);
        assertThat(support.consistentBalance(alice)).isZero();
        assertThat(support.consistentBalance(bob)).isEqualTo(500);
    }

    @Test
    void opposingTransfersDoNotDeadlock() throws Exception {
        long a = support.fundedCustomer(10_000);
        long b = support.fundedCustomer(10_000);

        // Half A->B, half B->A. Without a global lock order, PostgreSQL would detect deadlocks
        // and abort some transactions, which would surface here as 5xx responses.
        List<Callable<HttpStatusCode>> tasks = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            boolean forward = i % 2 == 0;
            tasks.add(() -> (forward ? support.transfer(a, b, 7) : support.transfer(b, a, 7)).getStatusCode());
        }
        Map<HttpStatusCode, Long> statuses = runTogether(tasks);

        assertThat(statuses).containsOnlyKeys(HttpStatus.CREATED);
        assertThat(support.consistentBalance(a)).isEqualTo(10_000);
        assertThat(support.consistentBalance(b)).isEqualTo(10_000);
    }

    private Map<HttpStatusCode, Long> runTogether(List<Callable<HttpStatusCode>> tasks) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        List<Future<HttpStatusCode>> futures = new ArrayList<>();
        for (Callable<HttpStatusCode> task : tasks) {
            futures.add(executor.submit(() -> {
                start.await();
                return task.call();
            }));
        }
        start.countDown();

        List<HttpStatusCode> results = new ArrayList<>();
        for (Future<HttpStatusCode> future : futures) {
            results.add(future.get());
        }
        return results.stream().collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));
    }
}
