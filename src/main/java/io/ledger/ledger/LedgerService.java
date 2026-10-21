package io.ledger.ledger;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import io.ledger.account.Account;
import io.ledger.account.AccountRepository;
import io.ledger.common.NotFoundException;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class LedgerService {

    private final AccountRepository accountRepository;
    private final JournalEntryRepository journalEntryRepository;
    private final LedgerLineRepository ledgerLineRepository;

    public LedgerService(
            AccountRepository accountRepository,
            JournalEntryRepository journalEntryRepository,
            LedgerLineRepository ledgerLineRepository) {
        this.accountRepository = accountRepository;
        this.journalEntryRepository = journalEntryRepository;
        this.ledgerLineRepository = ledgerLineRepository;
    }

    /**
     * Records one journal entry. All lines are written in the same transaction, so either the
     * whole entry is stored or nothing is.
     */
    @Transactional
    public JournalEntry post(String description, List<PostingLine> lines) {
        validate(lines);

        JournalEntry entry = new JournalEntry(description);
        lines.forEach(line -> entry.addLine(line.accountId(), line.amount()));
        return journalEntryRepository.save(entry);
    }

    public BalanceResponse balanceOf(long accountId) {
        Account account = accountRepository.findById(accountId)
                .orElseThrow(() -> new NotFoundException("Account", accountId));
        long balance = ledgerLineRepository.sumAmountByAccountId(accountId);
        return new BalanceResponse(account.getId(), account.getCurrency(), balance);
    }

    /**
     * Posting rules. Cheap in-memory checks run first, so obviously bad input never hits the database.
     *
     * <ol>
     *   <li>At least two lines.</li>
     *   <li>No line has amount 0.</li>
     *   <li>Amounts sum to exactly 0 (overflow-safe).</li>
     *   <li>Every account exists.</li>
     *   <li>All accounts use the same currency.</li>
     * </ol>
     */
    private void validate(List<PostingLine> lines) {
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

        Set<Long> accountIds = lines.stream().map(PostingLine::accountId).collect(Collectors.toSet());
        List<Account> accounts = accountRepository.findAllById(accountIds);
        if (accounts.size() < accountIds.size()) {
            Set<Long> found = accounts.stream().map(Account::getId).collect(Collectors.toSet());
            Long missing = accountIds.stream().filter(id -> !found.contains(id)).findFirst().orElseThrow();
            throw new NotFoundException("Account", missing);
        }

        Set<String> currencies = accounts.stream().map(Account::getCurrency).collect(Collectors.toSet());
        if (currencies.size() > 1) {
            throw new InvalidJournalEntryException("All accounts in a journal entry must share one currency, got " + currencies);
        }
    }
}
