package io.ledger.service;

import io.ledger.dto.AccountResponse;
import io.ledger.dto.CreateAccountRequest;
import io.ledger.exception.NotFoundException;
import io.ledger.model.Account;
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
    public AccountResponse create(CreateAccountRequest request) {
        Account account = new Account(request.name(), request.type(), request.currency());
        return AccountResponse.from(accountRepository.save(account));
    }

    public AccountResponse get(long id) {
        return accountRepository.findById(id)
                .map(AccountResponse::from)
                .orElseThrow(() -> new NotFoundException("Account", id));
    }
}
