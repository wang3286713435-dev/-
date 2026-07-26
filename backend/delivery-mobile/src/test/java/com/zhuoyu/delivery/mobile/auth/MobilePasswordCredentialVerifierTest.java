package com.zhuoyu.delivery.mobile.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;

class MobilePasswordCredentialVerifierTest {

    private static final String REQUEST_PASSWORD = "request-only-value";

    @Test
    void verifiesAnActiveCompanyAccountWithExactlyOnePasswordMatch() {
        UserAccountRepository accounts = mock(UserAccountRepository.class);
        PasswordEncoder passwords = mock(PasswordEncoder.class);
        UserAccount employee = account("ACTIVE", UserAccountType.COMPANY);
        when(accounts.findByUsernameOrPhoneNumber("admin"))
            .thenReturn(Optional.of(employee));
        when(passwords.matches(REQUEST_PASSWORD, employee.passwordHash()))
            .thenReturn(true);

        UserAccount result = new MobilePasswordCredentialVerifier(accounts, passwords)
            .verify("  admin  ", REQUEST_PASSWORD);

        assertThat(result).isSameAs(employee);
        verify(accounts).findByUsernameOrPhoneNumber("admin");
        verify(passwords, times(1)).matches(REQUEST_PASSWORD, employee.passwordHash());
        verifyNoMoreInteractions(passwords);
    }

    @Test
    void fixedUnknownAccountHashIsAcceptedByTheProductionDelegatingEncoder() {
        UserAccountRepository accounts = mock(UserAccountRepository.class);
        when(accounts.findByUsernameOrPhoneNumber("missing"))
            .thenReturn(Optional.empty());
        PasswordEncoder passwords = PasswordEncoderFactories.createDelegatingPasswordEncoder();

        BusinessException failure = catchThrowableOfType(
            () -> new MobilePasswordCredentialVerifier(accounts, passwords)
                .verify("missing", REQUEST_PASSWORD),
            BusinessException.class
        );

        assertRejected(failure);
    }

    @ParameterizedTest
    @EnumSource(Rejection.class)
    void everyAccountRejectionUsesOnePasswordMatchAndTheSamePublicFailure(Rejection rejection) {
        UserAccountRepository accounts = mock(UserAccountRepository.class);
        PasswordEncoder passwords = mock(PasswordEncoder.class);
        UserAccount employee = switch (rejection) {
            case UNKNOWN -> null;
            case WRONG_PASSWORD -> account("ACTIVE", UserAccountType.COMPANY);
            case INACTIVE -> account("DISABLED", UserAccountType.COMPANY);
            case EXTERNAL -> account("ACTIVE", UserAccountType.COLLAB_EXTERNAL);
            case LEGACY_NOOP -> new UserAccount(
                1L,
                "admin",
                "{noop}legacy-password",
                "管理员",
                "ACTIVE",
                UserAccountType.COMPANY,
                "13800138000",
                "数字交付部",
                null
            );
        };
        when(accounts.findByUsernameOrPhoneNumber("admin"))
            .thenReturn(Optional.ofNullable(employee));
        when(passwords.matches(eq(REQUEST_PASSWORD), anyString()))
            .thenReturn(rejection == Rejection.INACTIVE
                || rejection == Rejection.EXTERNAL
                || rejection == Rejection.LEGACY_NOOP);
        MobilePasswordCredentialVerifier verifier =
            new MobilePasswordCredentialVerifier(accounts, passwords);

        BusinessException failure = catchThrowableOfType(
            () -> verifier.verify("admin", REQUEST_PASSWORD),
            BusinessException.class
        );

        assertRejected(failure);
        ArgumentCaptor<String> hash = ArgumentCaptor.forClass(String.class);
        verify(passwords, times(1)).matches(eq(REQUEST_PASSWORD), hash.capture());
        if (rejection == Rejection.UNKNOWN || rejection == Rejection.LEGACY_NOOP) {
            assertThat(hash.getValue())
                .startsWith("{bcrypt}$2y$10$")
                .doesNotContain(REQUEST_PASSWORD);
        } else {
            assertThat(hash.getValue()).isEqualTo(employee.passwordHash());
        }
        verifyNoMoreInteractions(passwords);
    }

    private void assertRejected(BusinessException failure) {
        assertThat(failure.getCode()).isEqualTo(MobilePasswordLoginFailure.CODE);
        assertThat(failure.getMessage()).isEqualTo(MobilePasswordLoginFailure.MESSAGE);
        assertThat(failure.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    private UserAccount account(String status, UserAccountType accountType) {
        return new UserAccount(
            1L,
            "admin",
            "{bcrypt}$2y$10$Vh/6wOmUYDab00uACfkILOM8wepu/B7eUgEFRhFbtTFtB.99wlo/G",
            "管理员",
            status,
            accountType,
            "13800138000",
            "数字交付部",
            null
        );
    }

    private enum Rejection {
        UNKNOWN,
        WRONG_PASSWORD,
        INACTIVE,
        EXTERNAL,
        LEGACY_NOOP
    }
}
