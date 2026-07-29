package com.zhuoyu.delivery.core.auth.application;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.auth.repository.JdbcUnifiedSessionRevocationRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.junit.jupiter.api.Test;

class UnifiedSessionRevocationServiceTest {

    @Test
    void accountRevocationDelegatesToTheUnifiedRepository() {
        JdbcUnifiedSessionRevocationRepository repository =
            mock(JdbcUnifiedSessionRevocationRepository.class);
        when(repository.revokeAllForUser(
            eq(9L),
            eq(1L),
            any(),
            eq("ACCOUNT_DISABLED")
        )).thenReturn(true);
        var service = new UnifiedSessionRevocationService(repository);

        service.revokeAllTerminals(9L, 1L, "ACCOUNT_DISABLED");

        verify(repository).revokeAllForUser(
            eq(9L),
            eq(1L),
            any(),
            eq("ACCOUNT_DISABLED")
        );
    }

    @Test
    void missingAccountFailsSoTheSurroundingTransactionCanRollBack() {
        JdbcUnifiedSessionRevocationRepository repository =
            mock(JdbcUnifiedSessionRevocationRepository.class);
        when(repository.revokeAllForUser(
            eq(404L),
            eq(1L),
            any(),
            eq("ACCOUNT_DELETED")
        )).thenReturn(false);
        var service = new UnifiedSessionRevocationService(repository);

        assertThatThrownBy(() -> service.revokeAllTerminals(
            404L,
            1L,
            "ACCOUNT_DELETED"
        ))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("员工账号不存在");
    }
}
