package io.ledger.service;

import java.time.Instant;
import java.util.List;

import io.ledger.dto.BalanceResponse;
import io.ledger.dto.StatementResponse;
import io.ledger.exception.NotFoundException;
import io.ledger.model.Account;
import io.ledger.model.Caller;
import io.ledger.repository.AccountRepository;
import io.ledger.repository.StatementRepository;
import io.ledger.repository.StatementRepository.StatementRow;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Account statements and historical balances, read from {@code ledger_lines.balance_after} (ADR 0018). */
@Service
@Transactional(readOnly = true)
public class StatementService {

    private final AccountRepository accountRepository;
    private final StatementRepository statementRepository;
    private final LedgerService ledgerService;
    private final AccessPolicy accessPolicy;

    public StatementService(AccountRepository accountRepository, StatementRepository statementRepository,
                            LedgerService ledgerService, AccessPolicy accessPolicy) {
        this.accountRepository = accountRepository;
        this.statementRepository = statementRepository;
        this.ledgerService = ledgerService;
        this.accessPolicy = accessPolicy;
    }

    /** Current balance (may come from the Redis cache, ADR 0011), for the owner or an admin. */
    public BalanceResponse currentBalance(Caller caller, long accountId) {
        accessPolicy.requireCanRead(caller, accountId);
        return ledgerService.balanceOf(accountId);
    }

    /**
     * One page of the statement, newest first.
     *
     * @param cursor {@code null} for the first page, else the {@code nextCursor} of the previous page
     */
    public StatementResponse statement(Caller caller, long accountId, int limit, String cursor) {
        accessPolicy.requireCanRead(caller, accountId);
        Account account = account(accountId);
        long beforeLineId = cursor == null ? Long.MAX_VALUE : StatementCursor.decode(cursor);

        // Ask for one row more than the page size: if it comes back, there is a next page.
        List<StatementRow> rows = statementRepository.linesBefore(accountId, beforeLineId, limit + 1);
        boolean hasMore = rows.size() > limit;
        List<StatementRow> page = hasMore ? rows.subList(0, limit) : rows;

        String nextCursor = hasMore ? StatementCursor.encode(page.get(page.size() - 1).lineId()) : null;
        List<StatementResponse.Line> lines = page.stream()
                .map(r -> new StatementResponse.Line(
                        r.lineId(), r.journalEntryId(), r.amount(), r.balanceAfter(), r.description(), r.createdAt()))
                .toList();
        return new StatementResponse(account.getId(), account.getCurrency(), lines, nextCursor);
    }

    /** The balance at {@code asOf}: balance_after of the newest line up to then, or 0 before the first line. */
    public BalanceResponse balanceAsOf(Caller caller, long accountId, Instant asOf) {
        accessPolicy.requireCanRead(caller, accountId);
        Account account = account(accountId);
        long balance = statementRepository.balanceAsOf(accountId, asOf).orElse(0L);
        return new BalanceResponse(account.getId(), account.getCurrency(), balance);
    }

    private Account account(long accountId) {
        return accountRepository.findById(accountId).orElseThrow(() -> new NotFoundException("Account", accountId));
    }
}
