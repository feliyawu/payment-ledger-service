package io.ledger.service;

import io.ledger.dto.AccountResponse;
import io.ledger.dto.CreateAccountRequest;
import io.ledger.exception.ForbiddenException;
import io.ledger.exception.InvalidRequestException;
import io.ledger.exception.NotFoundException;
import io.ledger.model.Account;
import io.ledger.model.AccountType;
import io.ledger.model.Caller;
import io.ledger.repository.AccountRepository;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class AccountService {

    private final AccountRepository accountRepository;

    public AccountService(AccountRepository accountRepository) {
        this.accountRepository = accountRepository;
    }

    @Transactional
    public AccountResponse create(Caller caller, CreateAccountRequest request) {
        if (request.type() == AccountType.HOLD) {
            // HOLD sub-accounts belong to HoldService, which creates them on a payer's first hold.
            throw new InvalidRequestException("HOLD accounts are created automatically and cannot be created directly");
        }
        if (request.type() == AccountType.SYSTEM && !caller.isAdmin()) {
            // SYSTEM accounts may go negative, i.e. create money. Only the platform may own one.
            throw new ForbiddenException("Only ADMIN clients may create SYSTEM accounts");
        }
        Account account = new Account(request.name(), request.type(), request.currency(), caller.clientId());
        return AccountResponse.from(accountRepository.save(account));
    }

    public AccountResponse get(Caller caller, long id) {
        Account account = accountRepository.findById(id).orElseThrow(() -> new NotFoundException("Account", id));
        if (!caller.isAdmin() && !caller.owns(account.getOwnerClientId())) {
            throw new ForbiddenException("You may not read account " + id);
        }
        return AccountResponse.from(account);
    }
}
