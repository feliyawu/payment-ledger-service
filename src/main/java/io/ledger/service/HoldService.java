package io.ledger.service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import io.ledger.dto.CaptureRequest;
import io.ledger.dto.HoldEvents.HoldAuthorized;
import io.ledger.dto.HoldEvents.HoldCaptured;
import io.ledger.dto.HoldEvents.HoldExpired;
import io.ledger.dto.HoldEvents.HoldVoided;
import io.ledger.dto.HoldRequest;
import io.ledger.dto.HoldResponse;
import io.ledger.exception.ForbiddenException;
import io.ledger.exception.HoldNotActiveException;
import io.ledger.exception.InvalidHoldException;
import io.ledger.exception.NotFoundException;
import io.ledger.model.Account;
import io.ledger.model.AccountType;
import io.ledger.model.Caller;
import io.ledger.model.Hold;
import io.ledger.model.HoldAccount;
import io.ledger.model.HoldStatus;
import io.ledger.model.JournalEntry;
import io.ledger.model.PostingLine;
import io.ledger.repository.AccountRepository;
import io.ledger.repository.HoldAccountRepository;
import io.ledger.repository.HoldRepository;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Authorize, capture, void and expire holds (ADR 0019). Every money movement is a normal journal
 * entry through {@link LedgerService#post}, so the usual rules (balanced, locked in id order, no
 * negative customer balance, cached balance updated) apply unchanged.
 *
 * <pre>
 * authorize A:        payer -A,  payerHOLD +A
 * capture C (C <= A): payerHOLD -A,  payee +C,  payer +(A-C)   (last line only if A > C)
 * void / expire:      payerHOLD -A,  payer +A
 * </pre>
 *
 * Lock order: the hold row (or, for authorize, the payer account) first, then the accounts inside
 * {@code LedgerService.post} in ascending id order. Nothing locks accounts first and a hold second,
 * so these never deadlock with each other or with transfers.
 */
@Service
@Transactional(readOnly = true)
public class HoldService {

    private final LedgerService ledgerService;
    private final OutboxService outboxService;
    private final AccountRepository accountRepository;
    private final HoldAccountRepository holdAccountRepository;
    private final HoldRepository holdRepository;
    private final AccessPolicy accessPolicy;
    private final Duration defaultExpiry;

    public HoldService(
            LedgerService ledgerService,
            OutboxService outboxService,
            AccountRepository accountRepository,
            HoldAccountRepository holdAccountRepository,
            HoldRepository holdRepository,
            AccessPolicy accessPolicy,
            @Value("${ledger.holds.default-expiry:7d}") Duration defaultExpiry) {
        this.ledgerService = ledgerService;
        this.outboxService = outboxService;
        this.accountRepository = accountRepository;
        this.holdAccountRepository = holdAccountRepository;
        this.holdRepository = holdRepository;
        this.accessPolicy = accessPolicy;
        this.defaultExpiry = defaultExpiry;
    }

    @Transactional
    public HoldResponse authorize(Caller caller, HoldRequest request) {
        long from = request.fromAccountId();
        long to = request.toAccountId();
        long amount = request.amount();
        if (from == to) {
            throw new InvalidHoldException("Payer and payee must be different accounts");
        }

        // 1. Lock the payer first. This serializes the payer's holds, so two "first holds" cannot
        //    both create a HOLD sub-account (step 3). Its id is lower than its HOLD sub-account's
        //    (created later), so this keeps the ascending lock order that LedgerService uses.
        Account payer = accountRepository.findByIdForUpdate(from)
                .orElseThrow(() -> new NotFoundException("Account", from));
        // 2. Check the payee now, so a hold that could never be captured is refused up front.
        Account payee = accountRepository.findById(to).orElseThrow(() -> new NotFoundException("Account", to));
        // Only the payer's owner may reserve the payer's money. Checked on the entity we just
        // locked (fresh), not via a separate query.
        if (!caller.isAdmin() && !caller.owns(payer.getOwnerClientId())) {
            throw new ForbiddenException("You may not take money from account " + from);
        }
        requireNotHoldAccount(payer);
        requireNotHoldAccount(payee);
        if (!payer.getCurrency().equals(payee.getCurrency())) {
            throw new InvalidHoldException("Payer and payee must use the same currency, got "
                    + payer.getCurrency() + " and " + payee.getCurrency());
        }

        // 3. The payer's HOLD sub-account, created on the first hold.
        long holdAccountId = holdAccountFor(payer);

        // 4. Move the money aside. Fails with 422 if the payer cannot afford it.
        String description = request.description() != null && !request.description().isBlank()
                ? request.description()
                : "Hold from account " + from + " for account " + to;
        JournalEntry entry = ledgerService.post("Authorize: " + description, List.of(
                new PostingLine(from, -amount),
                new PostingLine(holdAccountId, amount)));

        long seconds = request.expiresInSeconds() != null ? request.expiresInSeconds() : defaultExpiry.toSeconds();
        Hold hold = holdRepository.save(new Hold(from, to, holdAccountId, amount, description,
                Instant.now().plusSeconds(seconds), entry.getId()));

        outboxService.record(HoldAuthorized.TYPE, String.valueOf(from), new HoldAuthorized(
                hold.getId(), from, to, amount, hold.getExpiresAt(), entry.getId()));
        return HoldResponse.from(hold);
    }

    @Transactional
    public HoldResponse capture(Caller caller, long holdId, CaptureRequest request) {
        // 1. Lock the hold. A concurrent capture/void/expiry waits here, then sees the new status.
        Hold hold = lockOpenHold(caller, holdId);
        if (Instant.now().isAfter(hold.getExpiresAt())) {
            throw new HoldNotActiveException(holdId, "expired at " + hold.getExpiresAt());
        }

        long held = hold.getAmount();
        long captured = request.amount() != null ? request.amount() : held;
        if (captured > held) {
            throw new InvalidHoldException("Cannot capture " + captured + ", hold " + holdId + " is for " + held);
        }

        // 2. One entry: empty the hold, pay the payee, return any rest to the payer.
        List<PostingLine> lines = new ArrayList<>();
        lines.add(new PostingLine(hold.getHoldAccountId(), -held));
        lines.add(new PostingLine(hold.getToAccountId(), captured));
        long released = held - captured;
        if (released > 0) {
            lines.add(new PostingLine(hold.getFromAccountId(), released));
        }
        JournalEntry entry = ledgerService.post("Capture: " + hold.getDescription(), lines);

        // 3. Record the transition. Saved at commit, together with the entry.
        hold.markCaptured(captured, entry.getId(), Instant.now());
        outboxService.record(HoldCaptured.TYPE, String.valueOf(hold.getFromAccountId()), new HoldCaptured(
                holdId, hold.getFromAccountId(), hold.getToAccountId(), captured, released, entry.getId()));
        return HoldResponse.from(hold);
    }

    @Transactional
    public HoldResponse voidHold(Caller caller, long holdId) {
        Hold hold = lockOpenHold(caller, holdId);
        JournalEntry entry = release(hold, HoldStatus.VOIDED, "Void: ");
        outboxService.record(HoldVoided.TYPE, String.valueOf(hold.getFromAccountId()),
                new HoldVoided(holdId, hold.getFromAccountId(), hold.getAmount(), entry.getId()));
        return HoldResponse.from(hold);
    }

    /**
     * Releases one hold if it is still open and past its deadline; called by {@link HoldExpiryJob},
     * one transaction per hold.
     *
     * @return {@code true} if this call expired it
     */
    @Transactional
    public boolean expireIfDue(long holdId, Instant now) {
        Hold hold = holdRepository.findByIdForUpdate(holdId).orElse(null);
        // Re-check under the lock: a capture or void may have won the race since the job listed it.
        if (hold == null || hold.getStatus() != HoldStatus.AUTHORIZED || !now.isAfter(hold.getExpiresAt())) {
            return false;
        }
        JournalEntry entry = release(hold, HoldStatus.EXPIRED, "Expire: ");
        outboxService.record(HoldExpired.TYPE, String.valueOf(hold.getFromAccountId()),
                new HoldExpired(holdId, hold.getFromAccountId(), hold.getAmount(), entry.getId()));
        return true;
    }

    public HoldResponse get(Caller caller, long holdId) {
        Hold hold = holdRepository.findById(holdId).orElseThrow(() -> new NotFoundException("Hold", holdId));
        accessPolicy.requireOwnsAny(caller, List.of(hold.getFromAccountId(), hold.getToAccountId()));
        return HoldResponse.from(hold);
    }

    /** Void or expiry: the whole amount goes back to the payer. Caller holds the hold's row lock. */
    private JournalEntry release(Hold hold, HoldStatus finalStatus, String prefix) {
        JournalEntry entry = ledgerService.post(prefix + hold.getDescription(), List.of(
                new PostingLine(hold.getHoldAccountId(), -hold.getAmount()),
                new PostingLine(hold.getFromAccountId(), hold.getAmount())));
        hold.markReleased(finalStatus, entry.getId(), Instant.now());
        return entry;
    }

    private Hold lockOpenHold(Caller caller, long holdId) {
        Hold hold = holdRepository.findByIdForUpdate(holdId)
                .orElseThrow(() -> new NotFoundException("Hold", holdId));
        // Payer or payee: the shop captures, either side may cancel (ADR 0020). Checked before the
        // status, so strangers learn nothing about the hold's state.
        accessPolicy.requireOwnsAny(caller, List.of(hold.getFromAccountId(), hold.getToAccountId()));
        if (hold.getStatus() != HoldStatus.AUTHORIZED) {
            throw new HoldNotActiveException(holdId, hold.getStatus());
        }
        return hold;
    }

    /** Caller holds the payer's row lock, so at most one transaction can create the sub-account. */
    private long holdAccountFor(Account payer) {
        return holdAccountRepository.findById(payer.getId())
                .map(HoldAccount::getHoldAccountId)
                .orElseGet(() -> {
                    Account holdAccount = accountRepository.save(new Account("Holds of account " + payer.getId(),
                            AccountType.HOLD, payer.getCurrency(), payer.getOwnerClientId()));
                    holdAccountRepository.save(new HoldAccount(payer.getId(), holdAccount.getId()));
                    return holdAccount.getId();
                });
    }

    private static void requireNotHoldAccount(Account account) {
        if (account.getType() == AccountType.HOLD) {
            throw new InvalidHoldException("Account " + account.getId() + " is a HOLD account");
        }
    }
}
