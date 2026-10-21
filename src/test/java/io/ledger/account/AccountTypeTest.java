package io.ledger.account;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class AccountTypeTest {

    @Test
    void customerAccountMustNotGoNegative() {
        assertThat(AccountType.CUSTOMER.allowsNegativeBalance()).isFalse();
    }

    @Test
    void systemAccountMayGoNegative() {
        assertThat(AccountType.SYSTEM.allowsNegativeBalance()).isTrue();
    }
}
