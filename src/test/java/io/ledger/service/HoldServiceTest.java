package io.ledger.service;

import static io.ledger.TestCallers.ADMIN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import io.ledger.dto.CaptureRequest;
import io.ledger.dto.HoldRequest;
import io.ledger.exception.HoldNotActiveException;
import io.ledger.exception.InvalidHoldException;
import io.ledger.model.Hold;
import io.ledger.model.HoldStatus;
import io.ledger.model.JournalEntry;
import io.ledger.model.PostingLine;
import io.ledger.repository.AccountRepository;
import io.ledger.repository.HoldAccountRepository;
import io.ledger.repository.HoldRepository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/** Hold rules without a database. Fixture hold 5: payer 1, payee 2, HOLD account 9, amount 1_000. */
@ExtendWith(MockitoExtension.class)
class HoldServiceTest {

    @Mock
    private LedgerService ledgerService;

    @Mock
    private OutboxService outboxService;

    @Mock
    private AccountRepository accountRepository;

    @Mock
    private HoldAccountRepository holdAccountRepository;

    @Mock
    private HoldRepository holdRepository;

    @Mock
    private AccessPolicy accessPolicy;   // allows everything; ownership is tested in SecurityIT

    private HoldService service;

    @BeforeEach
    void setUp() {
        service = new HoldService(ledgerService, outboxService, accountRepository, holdAccountRepository,
                holdRepository, accessPolicy, Duration.ofDays(7));
    }

    private Hold openHold(Instant expiresAt) {
        Hold hold = new Hold(1L, 2L, 9L, 1_000, "hotel", expiresAt, 40L);
        ReflectionTestUtils.setField(hold, "id", 5L);   // as if saved
        return hold;
    }

    /** A saved journal entry: the service records its id on the hold. */
    private static JournalEntry entry(long id) {
        JournalEntry entry = new JournalEntry("x");
        ReflectionTestUtils.setField(entry, "id", id);
        return entry;
    }

    private void givenHold(Hold hold) {
        when(holdRepository.findByIdForUpdate(5L)).thenReturn(Optional.of(hold));
    }

    @Test
    void partialCaptureEmptiesHoldPaysPayeeAndReturnsTheRest() {
        Hold hold = openHold(Instant.now().plusSeconds(3_600));
        givenHold(hold);
        when(ledgerService.post(anyString(), anyList())).thenReturn(entry(77L));

        service.capture(ADMIN, 5L, new CaptureRequest(800L));

        verify(ledgerService).post(eq("Capture: hotel"), eq(List.of(
                new PostingLine(9L, -1_000),
                new PostingLine(2L, 800),
                new PostingLine(1L, 200))));
        assertThat(hold.getStatus()).isEqualTo(HoldStatus.CAPTURED);
        assertThat(hold.getCapturedAmount()).isEqualTo(800L);
        assertThat(hold.getSettleEntryId()).isEqualTo(77L);
    }

    @Test
    void fullCaptureHasNoReturnLine() {
        givenHold(openHold(Instant.now().plusSeconds(3_600)));
        when(ledgerService.post(anyString(), anyList())).thenReturn(entry(77L));

        service.capture(ADMIN, 5L, CaptureRequest.FULL);

        verify(ledgerService).post(anyString(), eq(List.of(new PostingLine(9L, -1_000), new PostingLine(2L, 1_000))));
    }

    @Test
    void captureMoreThanHeldIsRejected() {
        givenHold(openHold(Instant.now().plusSeconds(3_600)));

        assertThatThrownBy(() -> service.capture(ADMIN, 5L, new CaptureRequest(1_001L)))
                .isInstanceOf(InvalidHoldException.class);
        verify(ledgerService, never()).post(anyString(), anyList());
    }

    @Test
    void captureAfterDeadlineIsRejectedEvenBeforeTheJobRan() {
        givenHold(openHold(Instant.now().minusSeconds(1)));

        assertThatThrownBy(() -> service.capture(ADMIN, 5L, CaptureRequest.FULL))
                .isInstanceOf(HoldNotActiveException.class)
                .hasMessageContaining("expired");
    }

    @Test
    void captureOrVoidOfASettledHoldIsConflict() {
        Hold hold = openHold(Instant.now().plusSeconds(3_600));
        hold.markReleased(HoldStatus.VOIDED, 41L, Instant.now());
        when(holdRepository.findByIdForUpdate(5L)).thenReturn(Optional.of(hold));

        assertThatThrownBy(() -> service.capture(ADMIN, 5L, CaptureRequest.FULL)).isInstanceOf(HoldNotActiveException.class);
        assertThatThrownBy(() -> service.voidHold(ADMIN, 5L)).isInstanceOf(HoldNotActiveException.class);
    }

    @Test
    void voidReturnsEverythingToThePayer() {
        Hold hold = openHold(Instant.now().plusSeconds(3_600));
        givenHold(hold);
        when(ledgerService.post(anyString(), anyList())).thenReturn(entry(77L));

        service.voidHold(ADMIN, 5L);

        verify(ledgerService).post(eq("Void: hotel"), eq(List.of(new PostingLine(9L, -1_000), new PostingLine(1L, 1_000))));
        assertThat(hold.getStatus()).isEqualTo(HoldStatus.VOIDED);
    }

    @Test
    void expiryDoesNothingIfTheHoldWasCapturedMeanwhile() {
        Hold hold = openHold(Instant.now().minusSeconds(10));
        hold.markCaptured(1_000, 41L, Instant.now());
        givenHold(hold);

        assertThat(service.expireIfDue(5L, Instant.now())).isFalse();
        verify(ledgerService, never()).post(anyString(), anyList());
    }

    @Test
    void expiryDoesNothingBeforeTheDeadline() {
        givenHold(openHold(Instant.now().plusSeconds(3_600)));

        assertThat(service.expireIfDue(5L, Instant.now())).isFalse();
    }

    @Test
    void payerAndPayeeMustDiffer() {
        assertThatThrownBy(() -> service.authorize(ADMIN, new HoldRequest(1L, 1L, 100L, null, null)))
                .isInstanceOf(InvalidHoldException.class);
        verify(accountRepository, never()).findByIdForUpdate(any(Long.class));
    }
}
