package io.ledger.service;

import static io.ledger.TestCallers.ADMIN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;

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
import io.ledger.model.JournalEntry;
import io.ledger.model.PostingLine;
import io.ledger.repository.AccountRepository;
import io.ledger.repository.JournalEntryRepository;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class TransferServiceTest {

    @Mock
    private LedgerService ledgerService;

    @Mock
    private OutboxService outboxService;

    @Mock
    private JournalEntryRepository journalEntryRepository;

    @Mock
    private AccessPolicy accessPolicy;

    @Mock
    private AccountRepository accountRepository;   // findAllById -> empty list: no HOLD accounts

    @InjectMocks
    private TransferService transferService;

    @Test
    void postsDebitOnSourceAndCreditOnDestination() {
        when(ledgerService.post(anyString(), anyList())).thenReturn(new JournalEntry("rent"));

        TransferResponse response = transferService.transfer(ADMIN, new TransferRequest(1L, 2L, 2_500L, "rent"));

        verify(ledgerService).post(eq("rent"), eq(List.of(
                new PostingLine(1L, -2_500),
                new PostingLine(2L, 2_500))));
        assertThat(response.amount()).isEqualTo(2_500);
        assertThat(response.description()).isEqualTo("rent");
    }

    @Test
    void recordsTransferCompletedEventKeyedBySourceAccount() {
        when(ledgerService.post(anyString(), anyList())).thenReturn(new JournalEntry("rent"));

        transferService.transfer(ADMIN, new TransferRequest(1L, 2L, 2_500L, "rent"));

        ArgumentCaptor<TransferCompletedEvent> event = ArgumentCaptor.forClass(TransferCompletedEvent.class);
        verify(outboxService).record(eq(TransferCompletedEvent.TYPE), eq("1"), event.capture());
        assertThat(event.getValue().fromAccountId()).isEqualTo(1L);
        assertThat(event.getValue().toAccountId()).isEqualTo(2L);
        assertThat(event.getValue().amount()).isEqualTo(2_500L);
    }

    @Test
    void usesDefaultDescriptionWhenBlank() {
        when(ledgerService.post(anyString(), anyList())).thenAnswer(inv -> new JournalEntry(inv.getArgument(0)));

        TransferResponse response = transferService.transfer(ADMIN, new TransferRequest(1L, 2L, 100L, " "));

        assertThat(response.description()).isEqualTo("Transfer from account 1 to account 2");
    }

    @Test
    void rejectsTransferToSameAccount() {
        assertThatThrownBy(() -> transferService.transfer(ADMIN, new TransferRequest(1L, 1L, 100L, null)))
                .isInstanceOf(InvalidTransferException.class);
        verify(ledgerService, never()).post(any(), any());
    }

    // --- reversal ---

    /** Entry 12: account 1 paid 2 500 to account 2. */
    private JournalEntry originalTransfer() {
        JournalEntry entry = new JournalEntry("rent");
        entry.addLine(1L, -2_500, 7_500);
        entry.addLine(2L, 2_500, 2_500);
        return entry;
    }

    @Test
    void reversalPostsEveryLineWithFlippedSignAndLinksTheOriginal() {
        when(journalEntryRepository.findByIdForUpdate(12L)).thenReturn(Optional.of(originalTransfer()));
        when(ledgerService.post(anyString(), anyList(), eq(12L)))
                .thenAnswer(inv -> new JournalEntry(inv.getArgument(0), 12L));

        ReversalResponse response = transferService.reverse(ADMIN, 12L, ReversalRequest.EMPTY);

        verify(ledgerService).post(eq("Reversal of journal entry 12"), eq(List.of(
                new PostingLine(1L, 2_500),
                new PostingLine(2L, -2_500))), eq(12L));
        assertThat(response.reversesEntryId()).isEqualTo(12L);
        assertThat(response.lines()).containsExactly(new LineResponse(1L, 2_500), new LineResponse(2L, -2_500));
    }

    @Test
    void reversalRecordsEventKeyedByOriginalSourceAccount() {
        when(journalEntryRepository.findByIdForUpdate(12L)).thenReturn(Optional.of(originalTransfer()));
        when(ledgerService.post(anyString(), anyList(), eq(12L))).thenReturn(new JournalEntry("x", 12L));

        transferService.reverse(ADMIN, 12L, new ReversalRequest("customer refund"));

        ArgumentCaptor<TransferReversedEvent> event = ArgumentCaptor.forClass(TransferReversedEvent.class);
        verify(outboxService).record(eq(TransferReversedEvent.TYPE), eq("1"), event.capture());
        assertThat(event.getValue().reversesEntryId()).isEqualTo(12L);
        verify(ledgerService).post(eq("customer refund"), anyList(), eq(12L));
    }

    @Test
    void reversalOfUnknownEntryIsNotFound() {
        when(journalEntryRepository.findByIdForUpdate(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> transferService.reverse(ADMIN, 99L, ReversalRequest.EMPTY))
                .isInstanceOf(NotFoundException.class);
        verify(ledgerService, never()).post(any(), any(), any());
    }

    @Test
    void reversalOfAReversalIsRejected() {
        JournalEntry reversal = new JournalEntry("undo", 5L);
        when(journalEntryRepository.findByIdForUpdate(12L)).thenReturn(Optional.of(reversal));

        assertThatThrownBy(() -> transferService.reverse(ADMIN, 12L, ReversalRequest.EMPTY))
                .isInstanceOf(InvalidTransferException.class)
                .hasMessageContaining("itself a reversal");
        verify(ledgerService, never()).post(any(), any(), any());
    }

    @Test
    void secondReversalIsAConflict() {
        when(journalEntryRepository.findByIdForUpdate(12L)).thenReturn(Optional.of(originalTransfer()));
        when(journalEntryRepository.existsByReversesEntryId(anyLong())).thenReturn(true);

        assertThatThrownBy(() -> transferService.reverse(ADMIN, 12L, ReversalRequest.EMPTY))
                .isInstanceOf(TransferAlreadyReversedException.class);
        verify(ledgerService, never()).post(any(), any(), any());
        verify(outboxService, never()).record(any(), any(), any());
    }
}
