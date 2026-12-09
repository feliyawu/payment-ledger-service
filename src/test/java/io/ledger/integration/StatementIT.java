package io.ledger.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import io.ledger.TestcontainersConfiguration;
import io.ledger.dto.BalanceResponse;
import io.ledger.dto.StatementResponse;
import io.ledger.model.AccountType;
import io.ledger.service.AccountService;
import io.ledger.service.LedgerService;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/** Statements and historical balances against real PostgreSQL (ADR 0018). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class StatementIT {

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private AccountService accountService;

    @Autowired
    private LedgerService ledgerService;

    private TransferTestSupport support;

    @BeforeEach
    void setUp() {
        support = new TransferTestSupport(rest, accountService, ledgerService);
    }

    @Test
    void pagesThroughTheWholeStatementNewestFirstWithRunningBalances() {
        long alice = support.fundedCustomer(1_000);               // line 1: +1000
        long bob = support.createAccount(AccountType.CUSTOMER, "IDR");
        support.transfer(alice, bob, 100);                         // -100 -> 900
        support.transfer(alice, bob, 200);                         // -200 -> 700
        support.transfer(bob, alice, 50);                          // +50  -> 750
        support.transfer(alice, bob, 300);                         // -300 -> 450

        List<StatementResponse.Line> all = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            StatementResponse page = statement(alice, 2, cursor);
            assertThat(page.lines()).hasSizeLessThanOrEqualTo(2);
            all.addAll(page.lines());
            cursor = page.nextCursor();
            pages++;
        } while (cursor != null);

        assertThat(pages).isEqualTo(3);   // 2 + 2 + 1 lines
        assertThat(all).extracting(StatementResponse.Line::amount).containsExactly(-300L, 50L, -200L, -100L, 1_000L);
        assertThat(all).extracting(StatementResponse.Line::balanceAfter).containsExactly(450L, 750L, 700L, 900L, 1_000L);
        assertThat(all.get(0).balanceAfter()).isEqualTo(support.consistentBalance(alice));
        assertThat(all).extracting(StatementResponse.Line::lineId).isSortedAccordingTo(Comparator.reverseOrder());
    }

    @Test
    void balanceAsOfReturnsTheBalanceAtThatMoment() throws Exception {
        long alice = support.fundedCustomer(1_000);
        long bob = support.createAccount(AccountType.CUSTOMER, "IDR");
        Instant beforeAnything = Instant.parse("2000-01-01T00:00:00Z");
        Thread.sleep(5);
        Instant afterFunding = Instant.now();
        Thread.sleep(5);
        support.transfer(alice, bob, 400);

        assertThat(balanceAsOf(alice, beforeAnything)).isZero();
        assertThat(balanceAsOf(alice, afterFunding)).isEqualTo(1_000);
        assertThat(balanceAsOf(alice, Instant.now())).isEqualTo(600);
    }

    @Test
    void parallelTransfersStillProduceAGaplessRunningBalance() throws Exception {
        long alice = support.fundedCustomer(10_000);
        long bob = support.createAccount(AccountType.CUSTOMER, "IDR");
        int transfers = 50;

        ExecutorService executor = Executors.newFixedThreadPool(16);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<ResponseEntity<String>>> futures = new ArrayList<>();
            for (int i = 0; i < transfers; i++) {
                futures.add(executor.submit(() -> {
                    start.await();
                    return support.transfer(alice, bob, 7);
                }));
            }
            start.countDown();
            for (Future<ResponseEntity<String>> future : futures) {
                assertThat(future.get().getStatusCode()).isEqualTo(HttpStatus.CREATED);
            }
        } finally {
            executor.shutdownNow();
        }

        // Oldest first: every line's balanceAfter must equal the previous one plus its amount.
        List<StatementResponse.Line> lines = new ArrayList<>(statement(alice, 200, null).lines());
        lines.sort(Comparator.comparing(StatementResponse.Line::lineId));
        assertThat(lines).hasSize(transfers + 1);
        long expected = 0;
        for (StatementResponse.Line line : lines) {
            expected += line.amount();
            assertThat(line.balanceAfter()).as("line %d", line.lineId()).isEqualTo(expected);
        }
        assertThat(expected).isEqualTo(10_000 - transfers * 7L).isEqualTo(support.consistentBalance(alice));
    }

    @Test
    void tamperedCursorIs400AndUnknownAccountIs404() {
        long alice = support.fundedCustomer(100);

        ResponseEntity<String> badCursor =
                rest.getForEntity("/accounts/{id}/statement?cursor=garbage!", String.class, alice);
        ResponseEntity<String> unknown = rest.getForEntity("/accounts/{id}/statement", String.class, Long.MAX_VALUE);

        assertThat(badCursor.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(unknown.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    private StatementResponse statement(long accountId, int limit, String cursor) {
        String url = "/accounts/{id}/statement?limit={limit}" + (cursor == null ? "" : "&cursor=" + cursor);
        ResponseEntity<StatementResponse> response = rest.getForEntity(url, StatementResponse.class, accountId, limit);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return response.getBody();
    }

    private long balanceAsOf(long accountId, Instant asOf) {
        ResponseEntity<BalanceResponse> response =
                rest.getForEntity("/accounts/{id}/balance?asOf={asOf}", BalanceResponse.class, accountId, asOf.toString());
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return response.getBody().balance();
    }
}
