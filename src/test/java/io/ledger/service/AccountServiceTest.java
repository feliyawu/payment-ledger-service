package io.ledger.service;

import static io.ledger.TestCallers.ADMIN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;

import io.ledger.dto.AccountResponse;
import io.ledger.dto.CreateAccountRequest;
import io.ledger.exception.NotFoundException;
import io.ledger.model.Account;
import io.ledger.model.AccountType;
import io.ledger.repository.AccountRepository;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class AccountServiceTest {

    @Mock
    private AccountRepository accountRepository;

    @InjectMocks
    private AccountService accountService;

    @Test
    void createSavesAccountWithRequestedFields() {
        when(accountRepository.save(any(Account.class))).thenAnswer(invocation -> invocation.getArgument(0));

        AccountResponse response = accountService.create(ADMIN,
new CreateAccountRequest("Alice wallet", AccountType.CUSTOMER, "IDR"));

        ArgumentCaptor<Account> saved = ArgumentCaptor.forClass(Account.class);
        verify(accountRepository).save(saved.capture());
        assertThat(saved.getValue().getName()).isEqualTo("Alice wallet");
        assertThat(saved.getValue().getType()).isEqualTo(AccountType.CUSTOMER);
        assertThat(saved.getValue().getCurrency()).isEqualTo("IDR");
        assertThat(response.createdAt()).isNotNull();
    }

    @Test
    void getUnknownAccountThrowsNotFound() {
        when(accountRepository.findById(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> accountService.get(ADMIN, 99L))
                .isInstanceOf(NotFoundException.class)
                .hasMessage("Account 99 not found");
    }
}
