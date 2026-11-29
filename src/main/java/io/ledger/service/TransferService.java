package io.ledger.service;

import java.util.List;

import io.ledger.dto.TransferCompletedEvent;
import io.ledger.dto.TransferRequest;
import io.ledger.dto.TransferResponse;
import io.ledger.exception.InvalidTransferException;
import io.ledger.model.JournalEntry;
import io.ledger.model.PostingLine;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Turns "move X from A to B" into a balanced journal entry and a {@code TransferCompleted} outbox
 * event. Locking, balance checks and the cached-balance update happen in {@link LedgerService#post},
 * inside this same transaction.
 */
@Service
public class TransferService {

    private final LedgerService ledgerService;
    private final OutboxService outboxService;

    public TransferService(LedgerService ledgerService, OutboxService outboxService) {
        this.ledgerService = ledgerService;
        this.outboxService = outboxService;
    }

    @Transactional
    public TransferResponse transfer(TransferRequest request) {
        long from = request.fromAccountId();
        long to = request.toAccountId();
        long amount = request.amount();
        if (from == to) {
            throw new InvalidTransferException("Cannot transfer to the same account");
        }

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
}
