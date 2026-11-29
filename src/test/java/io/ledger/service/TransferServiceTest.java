package io.ledger.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import io.ledger.dto.TransferCompletedEvent;
import io.ledger.dto.TransferRequest;
import io.ledger.dto.TransferResponse;
import io.ledger.exception.InvalidTransferException;
import io.ledger.model.JournalEntry;
import io.ledger.model.PostingLine;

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

    @InjectMocks
    private TransferService transferService;

    @Test
    void postsDebitOnSourceAndCreditOnDestination() {
        when(ledgerService.post(anyString(), anyList())).thenReturn(new JournalEntry("rent"));

        TransferResponse response = transferService.transfer(new TransferRequest(1L, 2L, 2_500L, "rent"));

        verify(ledgerService).post(eq("rent"), eq(List.of(
                new PostingLine(1L, -2_500),
                new PostingLine(2L, 2_500))));
        assertThat(response.amount()).isEqualTo(2_500);
        assertThat(response.description()).isEqualTo("rent");
    }

    @Test
    void recordsTransferCompletedEventKeyedBySourceAccount() {
        when(ledgerService.post(anyString(), anyList())).thenReturn(new JournalEntry("rent"));

        transferService.transfer(new TransferRequest(1L, 2L, 2_500L, "rent"));

        ArgumentCaptor<TransferCompletedEvent> event = ArgumentCaptor.forClass(TransferCompletedEvent.class);
        verify(outboxService).record(eq(TransferCompletedEvent.TYPE), eq("1"), event.capture());
        assertThat(event.getValue().fromAccountId()).isEqualTo(1L);
        assertThat(event.getValue().toAccountId()).isEqualTo(2L);
        assertThat(event.getValue().amount()).isEqualTo(2_500L);
    }

    @Test
    void usesDefaultDescriptionWhenBlank() {
        when(ledgerService.post(anyString(), anyList())).thenAnswer(inv -> new JournalEntry(inv.getArgument(0)));

        TransferResponse response = transferService.transfer(new TransferRequest(1L, 2L, 100L, " "));

        assertThat(response.description()).isEqualTo("Transfer from account 1 to account 2");
    }

    @Test
    void rejectsTransferToSameAccount() {
        assertThatThrownBy(() -> transferService.transfer(new TransferRequest(1L, 1L, 100L, null)))
                .isInstanceOf(InvalidTransferException.class);
        verify(ledgerService, never()).post(any(), any());
    }
}
