package com.zhuoyu.delivery.core.user.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class UserAccountTest {

    @Test
    void legacyConstructorKeepsExistingAccountsAsCompanyAccounts() {
        UserAccount account = new UserAccount(
            7L,
            "manager",
            "hash",
            "张经理",
            "ACTIVE",
            "13800000000",
            "项目部",
            null
        );

        assertThat(account.accountType()).isEqualTo(UserAccountType.COMPANY);
    }
}
