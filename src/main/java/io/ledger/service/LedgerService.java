package io.ledger.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

import io.ledger.dto.BalanceResponse;
import io.ledger.exception.InsufficientFundsException;
import io.ledger.exception.InvalidJournalEntryException;
import io.ledger.exception.NotFoundException;
import io.ledger.model.Account;
import io.ledger.model.JournalEntry;
import io.ledger.model.PostingLine;
import io.ledger.repository.AccountRepository;
import io.ledger.repository.BalanceCache;
import io.ledger.repository.JournalEntryRepository;
import io.ledger.repository.LedgerLineRepository;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The only place that writes ledger lines, so every posting goes through the same rules,
 * the same locking order, and the same cached-balance update.
 */
@Service
@Transactional(readOnly = true)
public class LedgerService {

    private final AccountRepository accountRepository;
    private final JournalEntryRepository journalEntryRepository;
    private final LedgerLineRepository ledgerLineRepository;
    private final BalanceCache balanceCache;

    public LedgerService(
            AccountRepository accountRepository,
            JournalEntryRepository journalEntryRepository,
            LedgerLineRepository ledgerLineRepository,
            BalanceCache balanceCache) {
        this.accountRepository = accountRepository;
        this.journalEntryRepository = journalEntryRepository;
        this.ledgerLineRepository = ledgerLineRepository;
        this.balanceCache = balanceCache;
    }

    /**
     * Records one journal entry and updates the cached balances, all in one transaction:
     * either everything is stored or nothing is.
     */
    @Transactional
    public JournalEntry post(String description, List<PostingLine> lines) {
        return post(description, lines, null);
    }

    /**
     * Same as {@link #post(String, List)}, optionally marking the entry as the reversal of
     * {@code reversesEntryId}. A reversal goes through exactly the same locking and balance rules.
     */
    @Transactional
    public JournalEntry post(String description, List<PostingLine> lines, Long reversesEntryId) {
        validateLines(lines);

        // Net change per account, sorted by account id (TreeMap). One account may appear in several lines.
        SortedMap<Long, Long> deltas = new TreeMap<>();
        try {
            for (PostingLine line : lines) {
                deltas.merge(line.accountId(), line.amount(), Math::addExact);
            }
        } catch (ArithmeticException e) {
            throw new InvalidJournalEntryException("Line amounts overflow");
        }

        List<Account> accounts = lockInAscendingIdOrder(new TreeSet<>(deltas.keySet()));
        validateSingleCurrency(accounts);

        for (Account account : accounts) {
            long delta = deltas.get(account.getId());
            long newBalance = Math.addExact(account.getBalance(), delta);
            if (newBalance < 0 && !account.getType().allowsNegativeBalance()) {
                throw new InsufficientFundsException(account.getId(), account.getBalance(), delta);
            }
        }

        // Running balance per account, starting from the balance before this entry. Exact,
        // because we hold every account's row lock: nobody else can post in between (ADR 0018).
        Map<Long, Long> running = new HashMap<>();
        accounts.forEach(account -> running.put(account.getId(), account.getBalance()));

        // All checks passed: apply. Hibernate flushes the balance UPDATEs at commit (dirty checking).
        accounts.forEach(account -> account.applyLedgerDelta(deltas.get(account.getId())));

        JournalEntry entry = new JournalEntry(description, reversesEntryId);
        for (PostingLine line : lines) {
            long balanceAfter = running.merge(line.accountId(), line.amount(), Math::addExact);
            entry.addLine(line.accountId(), line.amount(), balanceAfter);
        }
        JournalEntry saved = journalEntryRepository.save(entry);

        // Read cache only (ADR 0011). Evicted after COMMIT; the checks above never use the cache.
        balanceCache.evictAfterCommit(deltas.keySet());
        return saved;
    }

    /** For display. May lag a just-committed transfer by at most the cache TTL (ADR 0011). */
    public BalanceResponse balanceOf(long accountId) {
        Optional<BalanceResponse> cached = balanceCache.get(accountId);
        if (cached.isPresent()) {
            return cached.get();
        }
        Account account = accountRepository.findById(accountId)
                .orElseThrow(() -> new NotFoundException("Account", accountId));
        BalanceResponse balance = new BalanceResponse(account.getId(), account.getCurrency(), account.getBalance());
        balanceCache.put(balance);
        return balance;
    }

    /** Balance recomputed from the source of truth. Used by tests and reconciliation. */
    public long derivedBalanceOf(long accountId) {
        return ledgerLineRepository.sumAmountByAccountId(accountId);
    }

    /**
     * Every transaction locks accounts in the same global order (ascending id). Two transfers
     * A->B and B->A then both try A first, so one simply waits instead of deadlocking.
     *
     * <p>Callers must not load these Account entities earlier in the same transaction: Hibernate
     * would return that already-loaded (unlocked, possibly stale) object here although the row is
     * now locked, and the balance check would use an old balance. TransferConcurrencyIT catches it.
     */
    private List<Account> lockInAscendingIdOrder(SortedSet<Long> accountIds) {
        List<Account> locked = new ArrayList<>();
        for (Long id : accountIds) {
            locked.add(accountRepository.findByIdForUpdate(id)
                    .orElseThrow(() -> new NotFoundException("Account", id)));
        }
        return locked;
    }

    /**
     * Cheap in-memory rules, checked before touching the database:
     * at least two lines, no zero amounts, amounts sum to exactly 0 (overflow-safe).
     */
    private static void validateLines(List<PostingLine> lines) {
        if (lines.size() < 2) {
            throw new InvalidJournalEntryException("A journal entry needs at least two lines");
        }

        long sum = 0;
        for (PostingLine line : lines) {
            if (line.amount() == 0) {
                throw new InvalidJournalEntryException("Line amount must not be zero (account " + line.accountId() + ")");
            }
            try {
                sum = Math.addExact(sum, line.amount());
            } catch (ArithmeticException e) {
                throw new InvalidJournalEntryException("Line amounts overflow");
            }
        }
        if (sum != 0) {
            throw new InvalidJournalEntryException("Journal entry is unbalanced: amounts sum to " + sum);
        }
    }

    private static void validateSingleCurrency(List<Account> accounts) {
        Set<String> currencies = accounts.stream().map(Account::getCurrency).collect(Collectors.toSet());
        if (currencies.size() > 1) {
            throw new InvalidJournalEntryException("All accounts in a journal entry must share one currency, got " + currencies);
        }
    }
}
