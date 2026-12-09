package io.ledger.service;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import io.ledger.exception.ForbiddenException;
import io.ledger.model.Caller;
import io.ledger.repository.AccountRepository;
import io.ledger.repository.AccountRepository.AccountOwner;

import org.springframework.stereotype.Component;

/**
 * Per-account authorization (ADR 0020). ADMIN may do everything; a CLIENT only what concerns
 * accounts it owns. Unknown account ids pass here, so the caller's normal 404 handling reports them.
 *
 * <p>Reads owners as scalars ({@link AccountRepository#findOwners}), never as Account entities:
 * an entity loaded here would be returned stale by {@code LedgerService}'s locking query later in
 * the same transaction (see ADR 0019, "lesson").
 */
@Component
public class AccessPolicy {

    private final AccountRepository accountRepository;

    public AccessPolicy(AccountRepository accountRepository) {
        this.accountRepository = accountRepository;
    }

    /** Read an account (details, balance, statement, notifications). */
    public void requireCanRead(Caller caller, long accountId) {
        requireOwnsAll(caller, List.of(accountId), "read");
    }

    /** Take money out of every one of these accounts. */
    public void requireCanDebit(Caller caller, Collection<Long> accountIds) {
        requireOwnsAll(caller, accountIds, "take money from");
    }

    /** Act on something shared by two parties, e.g. a hold: owning either side is enough. */
    public void requireOwnsAny(Caller caller, Collection<Long> accountIds) {
        if (caller.isAdmin()) {
            return;
        }
        Map<Long, Long> owners = owners(accountIds);
        if (owners.isEmpty()) {
            return;   // none exist: let the caller report 404
        }
        if (owners.values().stream().noneMatch(caller::owns)) {
            throw new ForbiddenException("You do not own any of accounts " + owners.keySet());
        }
    }

    private void requireOwnsAll(Caller caller, Collection<Long> accountIds, String action) {
        if (caller.isAdmin()) {
            return;
        }
        owners(accountIds).forEach((accountId, owner) -> {
            if (!caller.owns(owner)) {
                throw new ForbiddenException("You may not " + action + " account " + accountId);
            }
        });
    }

    private Map<Long, Long> owners(Collection<Long> accountIds) {
        // No owner (account created before auth) becomes -1, which no client id matches: admin only.
        return accountRepository.findOwners(accountIds).stream()
                .collect(Collectors.toMap(AccountOwner::getId, o -> o.getOwnerClientId() == null ? -1L : o.getOwnerClientId()));
    }
}
