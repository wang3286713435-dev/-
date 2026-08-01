package com.zhuoyu.delivery.mobile.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.identity.CollaborationIdentityProvider;
import com.zhuoyu.delivery.collaboration.identity.repository.ProviderIdentityBindingRepository;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class CollaborationMobileIdentityStoreTest {

    @Test
    void resolvesMobileEmployeeFromTheExistingCollaborationBindingTable() {
        ProviderIdentityBindingRepository bindings = mock(ProviderIdentityBindingRepository.class);
        UserAccountRepository users = mock(UserAccountRepository.class);
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        Instant now = Instant.parse("2026-07-20T04:00:00Z");
        when(bindings.find(CollaborationIdentityProvider.WECHAT_MINIPROGRAM, "wx-app-1", "a".repeat(64)))
            .thenReturn(Optional.of(new ProviderIdentityBindingRepository.IdentityBinding(
                9L,
                CollaborationIdentityProvider.WECHAT_MINIPROGRAM,
                "wx-app-1",
                "a".repeat(64),
                42L,
                "PHONE_MATCH",
                "ACTIVE",
                now,
                42L
            )));
        when(users.findById(42L)).thenReturn(Optional.of(new UserAccount(
            42L,
            "zhangsan",
            "{bcrypt}hash",
            "张三",
            "ACTIVE",
            UserAccountType.COMPANY,
            "13800138000",
            "工程管理部",
            null
        )));
        CollaborationMobileIdentityStore store = new CollaborationMobileIdentityStore(
            bindings,
            users,
            jdbc,
            Clock.fixed(now, ZoneOffset.UTC)
        );

        assertThat(store.findBySubject("wx-app-1", "a".repeat(64)))
            .hasValueSatisfying(employee -> {
                assertThat(employee.bindingId()).isEqualTo(9L);
                assertThat(employee.userId()).isEqualTo(42L);
                assertThat(employee.accountType()).isEqualTo("COMPANY");
            });
    }

    @Test
    void disabledWechatBindingCannotResolveAnAuthenticatedEmployee() {
        ProviderIdentityBindingRepository bindings = mock(ProviderIdentityBindingRepository.class);
        UserAccountRepository users = mock(UserAccountRepository.class);
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        Instant now = Instant.parse("2026-07-20T04:00:00Z");
        when(bindings.find(CollaborationIdentityProvider.WECHAT_MINIPROGRAM, "wx-app-1", "b".repeat(64)))
            .thenReturn(Optional.of(new ProviderIdentityBindingRepository.IdentityBinding(
                10L,
                CollaborationIdentityProvider.WECHAT_MINIPROGRAM,
                "wx-app-1",
                "b".repeat(64),
                42L,
                "PHONE_MATCH",
                "DISABLED",
                now,
                42L
            )));
        when(users.findById(42L)).thenReturn(Optional.of(employee(42L, "13800138000")));
        CollaborationMobileIdentityStore store = new CollaborationMobileIdentityStore(
            bindings,
            users,
            jdbc,
            Clock.fixed(now, ZoneOffset.UTC)
        );

        assertThat(store.findBySubject("wx-app-1", "b".repeat(64))).isEmpty();
    }

    @Test
    void resolvesTheOnlyCurrentActiveEmployeeWhenHistoricalRowsShareThePhone() {
        ProviderIdentityBindingRepository bindings = mock(ProviderIdentityBindingRepository.class);
        UserAccountRepository users = mock(UserAccountRepository.class);
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(users.findActiveByPhoneNumbers(List.of(
            "+8613800138000",
            "13800138000",
            "8613800138000"
        ))).thenReturn(List.of(employee(488L, "13800138000")));
        CollaborationMobileIdentityStore store = new CollaborationMobileIdentityStore(
            bindings,
            users,
            jdbc,
            Clock.systemUTC()
        );

        assertThat(store.findByEquivalentPhone("+8613800138000"))
            .hasValueSatisfying(employee -> assertThat(employee.userId()).isEqualTo(488L));
    }

    @Test
    void rejectsDuplicateCurrentActiveEmployeesInsteadOfSelectingTheFirstMatch() {
        ProviderIdentityBindingRepository bindings = mock(ProviderIdentityBindingRepository.class);
        UserAccountRepository users = mock(UserAccountRepository.class);
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(users.findActiveByPhoneNumbers(List.of(
            "+8613800138000",
            "13800138000",
            "8613800138000"
        ))).thenReturn(List.of(
            employee(42L, "13800138000"),
            employee(43L, "13800138000")
        ));
        CollaborationMobileIdentityStore store = new CollaborationMobileIdentityStore(
            bindings,
            users,
            jdbc,
            Clock.systemUTC()
        );

        assertThatThrownBy(() -> store.findByEquivalentPhone("+8613800138000"))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode()).isEqualTo("MOBILE_IDENTITY_PHONE_CONFLICT")
            );
    }

    private UserAccount employee(Long id, String phone) {
        return new UserAccount(
            id,
            "employee" + id,
            "{bcrypt}hash",
            "员工" + id,
            "ACTIVE",
            UserAccountType.COMPANY,
            phone,
            "工程管理部",
            null
        );
    }
}
