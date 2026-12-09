package io.ledger.service;

import java.util.List;

import io.ledger.dto.LineResponse;
import io.ledger.dto.ReversalRequest;
import io.ledger.dto.ReversalResponse;
import io.ledger.dto.TransferCompletedEvent;
import io.ledger.dto.TransferRequest;
import io.ledger.dto.TransferResponse;
import io.ledger.dto.TransferReversedEvent;
import io.ledger.exception.InvalidTransferException;
import io.ledger.exception.NotFoundException;
import io.ledger.exception.TransferAlreadyReversedException;
import io.ledger.model.Caller;
import io.ledger.model.JournalEntry;
import io.ledger.model.LedgerLine;
import io.ledger.model.PostingLine;
import io.ledger.repository.AccountRepository;
import io.ledger.repository.JournalEntryRepository;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Turns "move X from A to B" into a balanced journal entry and a {@code TransferCompleted} outbox
 * event, and "undo transfer N" into a reversing entry and a {@code TransferReversed} event.
 * Locking, balance checks and the cached-balance update happen in {@link LedgerService#post},
 * inside this same transaction.
 */
@Service
public class TransferService {

    static final String REVERSAL_UNIQUE_CONSTRAINT = "journal_entries_reverses_entry_id_key";

    private final LedgerService ledgerService;
    private final OutboxService outboxService;
    private final JournalEntryRepository journalEntryRepository;
    private final AccountRepository accountRepository;
    private final AccessPolicy accessPolicy;

    public TransferService(
            LedgerService ledgerService,
            OutboxService outboxService,
            JournalEntryRepository journalEntryRepository,
            AccountRepository accountRepository,
            AccessPolicy accessPolicy) {
        this.ledgerService = ledgerService;
        this.outboxService = outboxService;
        this.journalEntryRepository = journalEntryRepository;
        this.accountRepository = accountRepository;
        this.accessPolicy = accessPolicy;
    }

    @Transactional
    public TransferResponse transfer(Caller caller, TransferRequest request) {
        long from = request.fromAccountId();
        long to = request.toAccountId();
        long amount = request.amount();
        if (from == to) {
            throw new InvalidTransferException("Cannot transfer to the same account");
        }
        rejectHoldAccounts(List.of(from, to));
        // You may send from your own account to anyone's (ADR 0020).
        accessPolicy.requireCanDebit(caller, List.of(from));

        String description = request.description() != null && !request.description().isBlank()
                ? request.description()
                : "Transfer from account " + from + " to account " + to;

        JournalEntry entry = ledgerService.post(description, List.of(
                new PostingLine(from, -amount),
                new PostingLine(to, amount)));

        // Same transaction as the ledger lines: the event exists if and only if the transfer committed.
        // Keyed by the source account, so events about one account stay in order in Kafka.
        outboxService.record(TransferCompletedEvent.TYPE, String.valueOf(from),
                new TransferCompletedEvent(entry.getId(), from, to, amount, entry.getCreatedAt()));

        return new TransferResponse(entry.getId(), from, to, amount, entry.getDescription(), entry.getCreatedAt());
    }

    /**
     * Undoes a transfer by posting a NEW entry with every line's sign flipped. The original entry
     * is never touched (append-only ledger). An entry can be reversed at most once.
     */
    @Transactional
    public ReversalResponse reverse(Caller caller, long entryId, ReversalRequest request) {
        // 1. Lock the original entry. Two reversals of the same entry now run one after the other,
        //    so the second one reaches step 3 only after the first has committed.
        JournalEntry original = journalEntryRepository.findByIdForUpdate(entryId)
                .orElseThrow(() -> new NotFoundException("Journal entry", entryId));

        // 2. Undoing an undo is just a new transfer; keep the history simple and refuse it.
        if (original.isReversal()) {
            throw new InvalidTransferException("Journal entry " + entryId + " is itself a reversal and cannot be reversed");
        }

        // 3. Already reversed? Runs under the lock from step 1, so it sees any committed reversal.
        if (journalEntryRepository.existsByReversesEntryId(entryId)) {
            throw new TransferAlreadyReversedException(entryId);
        }

        // 3b. Entries of holds touch HOLD accounts; reversing one would bypass the hold's state
        //     (e.g. refill the HOLD account of an already captured hold). Use void, or a new transfer.
        rejectHoldAccounts(original.getLines().stream().map(LedgerLine::getAccountId).toList());

        // 3c. A reversal takes the money back from whoever received it, so it is theirs to give
        //     (or an admin's). The original sender cannot pull money out of someone else's account.
        accessPolicy.requireCanDebit(caller, original.getLines().stream()
                .filter(line -> line.getAmount() > 0).map(LedgerLine::getAccountId).toList());

        // 4. Mirror image of the original: same accounts, opposite signs. Still sums to zero.
        List<PostingLine> flipped = original.getLines().stream()
                .map(line -> new PostingLine(line.getAccountId(), -line.getAmount()))
                .toList();

        String description = request.description() != null && !request.description().isBlank()
                ? request.description()
                : "Reversal of journal entry " + entryId;

        // 5. Same rules as any posting: lock accounts in id order, no negative customer balance.
        JournalEntry reversal;
        try {
            reversal = ledgerService.post(description, flipped, entryId);
        } catch (DataIntegrityViolationException e) {
            // Safety net: the UNIQUE constraint caught a duplicate that got past step 3.
            if (String.valueOf(e.getMostSpecificCause().getMessage()).contains(REVERSAL_UNIQUE_CONSTRAINT)) {
                throw new TransferAlreadyReversedException(entryId);
            }
            throw e;
        }

        List<LineResponse> lines = flipped.stream()
                .map(line -> new LineResponse(line.accountId(), line.amount()))
                .toList();

        // 6. Same Kafka key as the original TransferCompleted event (its source account), so a
        //    consumer always sees "completed" before "reversed" for this transfer.
        outboxService.record(TransferReversedEvent.TYPE, String.valueOf(originalSource(original)),
                new TransferReversedEvent(reversal.getId(), entryId, lines, reversal.getCreatedAt()));

        return new ReversalResponse(reversal.getId(), entryId, reversal.getDescription(), lines, reversal.getCreatedAt());
    }

    /**
     * HOLD accounts are moved only by {@link HoldService} (ADR 0019). Unknown ids are ignored here;
     * {@code LedgerService} reports them as 404.
     */
    private void rejectHoldAccounts(List<Long> accountIds) {
        // Ids only. Never load Account entities before LedgerService locks them: Hibernate would
        // hand LedgerService the stale, unlocked copy (see AccountRepository#findHoldAccountIds).
        List<Long> holdAccounts = accountRepository.findHoldAccountIds(accountIds);
        if (!holdAccounts.isEmpty()) {
            throw new InvalidTransferException(
                    "Account " + holdAccounts.get(0) + " is a HOLD account; use the /holds endpoints");
        }
    }

    /** The account money left in the original transfer (its negative line). */
    private static long originalSource(JournalEntry original) {
        return original.getLines().stream()
                .filter(line -> line.getAmount() < 0)
                .map(LedgerLine::getAccountId)
                .min(Long::compare)
                .orElseThrow(() -> new IllegalStateException("Entry " + original.getId() + " has no debit line"));
    }
}
