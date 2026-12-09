package io.ledger.service;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;

import io.ledger.exception.ForbiddenException;
import io.ledger.model.Caller;
import io.ledger.model.ClientRole;
import io.ledger.repository.AccountRepository;
import io.ledger.repository.AccountRepository.AccountOwner;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Accounts: 10 owned by client 1, 20 owned by client 2, 30 created before auth (no owner). */
class AccessPolicyTest {

    private static final Caller ALICE = new Caller(1L, ClientRole.CLIENT);
    private static final Caller ADMIN = new Caller(99L, ClientRole.ADMIN);

    private final AccountRepository accounts = mock(AccountRepository.class);
    private final AccessPolicy policy = new AccessPolicy(accounts);

    @BeforeEach
    void setUp() {
        when(accounts.findOwners(anyCollection())).thenAnswer(inv -> {
            List<Long> ids = List.copyOf(inv.<java.util.Collection<Long>>getArgument(0));
            return ids.stream().filter(id -> id == 10L || id == 20L || id == 30L)
                    .map(id -> owner(id, ownerOf(id))).toList();
        });
    }

    @Test
    void clientMayUseOnlyItsOwnAccounts() {
        assertThatCode(() -> policy.requireCanRead(ALICE, 10L)).doesNotThrowAnyException();
        assertThatThrownBy(() -> policy.requireCanRead(ALICE, 20L)).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> policy.requireCanDebit(ALICE, List.of(10L, 20L))).isInstanceOf(ForbiddenException.class);
    }

    @Test
    void accountsWithoutOwnerAreAdminOnly() {
        assertThatThrownBy(() -> policy.requireCanRead(ALICE, 30L)).isInstanceOf(ForbiddenException.class);
        assertThatCode(() -> policy.requireCanRead(ADMIN, 30L)).doesNotThrowAnyException();
    }

    @Test
    void owningEitherSideIsEnoughForSharedThings() {
        assertThatCode(() -> policy.requireOwnsAny(ALICE, List.of(20L, 10L))).doesNotThrowAnyException();
        assertThatThrownBy(() -> policy.requireOwnsAny(ALICE, List.of(20L, 30L))).isInstanceOf(ForbiddenException.class);
    }

    @Test
    void unknownAccountsPassSoTheCallerCanAnswer404() {
        assertThatCode(() -> policy.requireCanRead(ALICE, 404L)).doesNotThrowAnyException();
        assertThatCode(() -> policy.requireOwnsAny(ALICE, List.of(404L))).doesNotThrowAnyException();
    }

    // Not a ternary: "id == 10 ? 1L : null" has type long and would unbox the null (NPE).
    private static Long ownerOf(long id) {
        if (id == 10L) {
            return 1L;
        }
        if (id == 20L) {
            return 2L;
        }
        return null;
    }

    private static AccountOwner owner(long id, Long ownerClientId) {
        return new AccountOwner() {
            @Override
            public Long getId() {
                return id;
            }

            @Override
            public Long getOwnerClientId() {
                return ownerClientId;
            }
        };
    }
}
