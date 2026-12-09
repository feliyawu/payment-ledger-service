package io.ledger.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import io.ledger.exception.InsufficientFundsException;
import io.ledger.exception.InvalidJournalEntryException;
import io.ledger.exception.NotFoundException;
import io.ledger.model.Account;
import io.ledger.model.AccountType;
import io.ledger.model.JournalEntry;
import io.ledger.model.LedgerLine;
import io.ledger.model.PostingLine;
import io.ledger.repository.AccountRepository;
import io.ledger.repository.BalanceCache;
import io.ledger.repository.JournalEntryRepository;
import io.ledger.repository.LedgerLineRepository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * Specification of {@link LedgerService#post}. Fixtures (fresh per test):
 * 1 = SYSTEM IDR (balance 0), 2 = CUSTOMER IDR (balance 0), 3 = CUSTOMER USD,
 * 4 = CUSTOMER IDR with balance 5_000. Account 99 does not exist.
 */
@ExtendWith(MockitoExtension.class)
class LedgerServiceTest {

    @Mock
    private AccountRepository accountRepository;

    @Mock
    private JournalEntryRepository journalEntryRepository;

    @Mock
    private LedgerLineRepository ledgerLineRepository;

    @Mock
    private BalanceCache balanceCache;

    @InjectMocks
    private LedgerService ledgerService;

    private final Map<Long, Account> accounts = new HashMap<>();

    @BeforeEach
    void setUp() {
        accounts.put(1L, account(1L, AccountType.SYSTEM, "IDR", 0));
        accounts.put(2L, account(2L, AccountType.CUSTOMER, "IDR", 0));
        accounts.put(3L, account(3L, AccountType.CUSTOMER, "USD", 0));
        accounts.put(4L, account(4L, AccountType.CUSTOMER, "IDR", 5_000));

        // Lenient: rejected postings stop before some stubs are used.
        lenient().when(accountRepository.findByIdForUpdate(anyLong()))
                .thenAnswer(invocation -> Optional.ofNullable(accounts.get(invocation.<Long>getArgument(0))));
        lenient().when(journalEntryRepository.save(any(JournalEntry.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void postsBalancedEntryAndUpdatesCachedBalances() {
        JournalEntry entry = ledgerService.post("top-up", List.of(
                new PostingLine(1L, -10_000),
                new PostingLine(2L, 10_000)));

        assertThat(entry.getLines()).extracting(LedgerLine::getAccountId, LedgerLine::getAmount)
                .containsExactly(tuple(1L, -10_000L), tuple(2L, 10_000L));
        assertThat(accounts.get(1L).getBalance()).isEqualTo(-10_000);
        assertThat(accounts.get(2L).getBalance()).isEqualTo(10_000);
        verify(journalEntryRepository).save(entry);
    }

    @Test
    void eachLineRecordsTheRunningBalanceOfItsAccount() {
        // Account 4 starts at 5_000 and appears twice: -1_000 then -500.
        JournalEntry entry = ledgerService.post("split", List.of(
                new PostingLine(4L, -1_000),
                new PostingLine(2L, 1_500),
                new PostingLine(4L, -500)));

        assertThat(entry.getLines()).extracting(LedgerLine::getAccountId, LedgerLine::getBalanceAfter)
                .containsExactly(tuple(4L, 4_000L), tuple(2L, 1_500L), tuple(4L, 3_500L));
        assertThat(accounts.get(4L).getBalance()).isEqualTo(3_500);
    }

    @Test
    void sumsSeveralLinesForTheSameAccount() {
        ledgerService.post("split", List.of(
                new PostingLine(1L, -10_000),
                new PostingLine(2L, 7_000),
                new PostingLine(2L, 3_000)));

        assertThat(accounts.get(2L).getBalance()).isEqualTo(10_000);
    }

    @Test
    void locksAccountsInAscendingIdOrderRegardlessOfLineOrder() {
        ledgerService.post("pay", List.of(
                new PostingLine(4L, -1_000),
                new PostingLine(2L, 1_000)));

        InOrder order = inOrder(accountRepository);
        order.verify(accountRepository).findByIdForUpdate(2L);
        order.verify(accountRepository).findByIdForUpdate(4L);
    }

    @Test
    void customerMaySpendExactlyItsBalance() {
        ledgerService.post("pay", List.of(
                new PostingLine(4L, -5_000),
                new PostingLine(2L, 5_000)));

        assertThat(accounts.get(4L).getBalance()).isZero();
    }

    @Test
    void rejectsCustomerGoingNegativeAndChangesNothing() {
        assertRejected(List.of(
                new PostingLine(4L, -5_001),
                new PostingLine(2L, 5_001)), InsufficientFundsException.class);

        assertThat(accounts.get(4L).getBalance()).isEqualTo(5_000);
        assertThat(accounts.get(2L).getBalance()).isZero();
    }

    @Test
    void systemAccountMayGoNegative() {
        ledgerService.post("funding", List.of(
                new PostingLine(1L, -1_000_000),
                new PostingLine(2L, 1_000_000)));

        assertThat(accounts.get(1L).getBalance()).isEqualTo(-1_000_000);
    }

    @Test
    void rejectsSingleLine() {
        assertRejected(List.of(new PostingLine(2L, 10_000)), InvalidJournalEntryException.class);
    }

    @Test
    void rejectsEmptyEntry() {
        assertRejected(List.of(), InvalidJournalEntryException.class);
    }

    @Test
    void rejectsZeroAmount() {
        assertRejected(List.of(
                new PostingLine(1L, 0),
                new PostingLine(2L, 0)), InvalidJournalEntryException.class);
    }

    @Test
    void rejectsUnbalancedEntry() {
        assertRejected(List.of(
                new PostingLine(1L, -10_000),
                new PostingLine(2L, 9_999)), InvalidJournalEntryException.class);
    }

    @Test
    void rejectsSumThatOverflows() {
        // The real sum is 2^64, but with plain `+` a long wraps around to exactly 0 and looks balanced.
        assertRejected(List.of(
                new PostingLine(1L, Long.MAX_VALUE),
                new PostingLine(2L, Long.MAX_VALUE),
                new PostingLine(2L, 2)), InvalidJournalEntryException.class);
    }

    @Test
    void rejectsPerAccountSumThatOverflows() {
        // Running total stays small, but account 2's net change overflows.
        assertRejected(List.of(
                new PostingLine(2L, Long.MAX_VALUE),
                new PostingLine(1L, -Long.MAX_VALUE),
                new PostingLine(2L, Long.MAX_VALUE),
                new PostingLine(1L, -Long.MAX_VALUE)), InvalidJournalEntryException.class);
    }

    @Test
    void rejectsUnknownAccount() {
        assertRejected(List.of(
                new PostingLine(1L, -10_000),
                new PostingLine(99L, 10_000)), NotFoundException.class);
    }

    @Test
    void rejectsMixedCurrencies() {
        assertRejected(List.of(
                new PostingLine(1L, -10_000),
                new PostingLine(3L, 10_000)), InvalidJournalEntryException.class);
    }

    private void assertRejected(List<PostingLine> lines, Class<? extends RuntimeException> expected) {
        assertThatThrownBy(() -> ledgerService.post("test", lines)).isInstanceOf(expected);
        verify(journalEntryRepository, never()).save(any());
    }

    private static Account account(long id, AccountType type, String currency, long balance) {
        Account account = new Account("account-" + id, type, currency, null);
        ReflectionTestUtils.setField(account, "id", id);
        ReflectionTestUtils.setField(account, "balance", balance);
        return account;
    }
}
