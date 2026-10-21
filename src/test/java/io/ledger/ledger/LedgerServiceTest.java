package io.ledger.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import io.ledger.account.Account;
import io.ledger.account.AccountRepository;
import io.ledger.account.AccountType;
import io.ledger.common.NotFoundException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * Specification of the posting rules in {@link LedgerService#post}. Accounts 1 and 2 use IDR,
 * account 3 uses USD, account 99 does not exist.
 */
@ExtendWith(MockitoExtension.class)
class LedgerServiceTest {

    @Mock
    private AccountRepository accountRepository;

    @Mock
    private JournalEntryRepository journalEntryRepository;

    @Mock
    private LedgerLineRepository ledgerLineRepository;

    @InjectMocks
    private LedgerService ledgerService;

    private final Map<Long, Account> accounts = Map.of(
            1L, account(1L, "IDR"),
            2L, account(2L, "IDR"),
            3L, account(3L, "USD"));

    // Lenient: the rules may be checked in any order, so not every stub is used by every test.
    @BeforeEach
    void stubRepositories() {
        lenient().when(accountRepository.findAllById(any())).thenAnswer(invocation -> {
            Iterable<Long> ids = invocation.getArgument(0);
            List<Account> found = new ArrayList<>();
            ids.forEach(id -> {
                if (accounts.containsKey(id)) {
                    found.add(accounts.get(id));
                }
            });
            return found;
        });
        lenient().when(accountRepository.findById(anyLong()))
                .thenAnswer(invocation -> Optional.ofNullable(accounts.get(invocation.<Long>getArgument(0))));
        lenient().when(journalEntryRepository.save(any(JournalEntry.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void postsBalancedEntry() {
        JournalEntry entry = ledgerService.post("top-up", List.of(
                new PostingLine(1L, -10_000),
                new PostingLine(2L, 10_000)));

        assertThat(entry.getLines()).extracting(LedgerLine::getAccountId, LedgerLine::getAmount)
                .containsExactly(tuple(1L, -10_000L), tuple(2L, 10_000L));
        verify(journalEntryRepository).save(entry);
    }

    @Test
    void postsEntryWithMoreThanTwoLines() {
        ledgerService.post("split", List.of(
                new PostingLine(1L, -10_000),
                new PostingLine(2L, 7_000),
                new PostingLine(2L, 3_000)));

        verify(journalEntryRepository).save(any(JournalEntry.class));
    }

    @Test
    void rejectsSingleLine() {
        assertRejected(List.of(new PostingLine(1L, 10_000)), InvalidJournalEntryException.class);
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
        // Either ArithmeticException (from Math.addExact) or InvalidJournalEntryException is acceptable.
        assertRejected(List.of(
                new PostingLine(1L, Long.MAX_VALUE),
                new PostingLine(2L, Long.MAX_VALUE),
                new PostingLine(2L, 2)), RuntimeException.class);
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
        assertThatThrownBy(() -> ledgerService.post("test", lines))
                .isInstanceOf(expected)
                .isNotInstanceOf(UnsupportedOperationException.class);
        verify(journalEntryRepository, never()).save(any());
    }

    private static Account account(long id, String currency) {
        Account account = new Account("account-" + id, AccountType.CUSTOMER, currency);
        ReflectionTestUtils.setField(account, "id", id);
        return account;
    }
}
