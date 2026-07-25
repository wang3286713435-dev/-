package com.zhuoyu.delivery.mobile.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

class MobilePrincipalAccessorTest {

    private UserAccountRepository userAccounts;
    private MobilePrincipalAccessor accessor;

    @BeforeEach
    void setUp() {
        userAccounts = mock(UserAccountRepository.class);
        accessor = new MobilePrincipalAccessor(userAccounts);
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void readsOnlyMobileNativePrincipalAndSessionDetails() {
        var principal = new AuthenticatedPrincipal(42L, "employee", 503L, 7L);
        when(userAccounts.findById(42L)).thenReturn(Optional.of(activeUser(7L)));
        var authentication = UsernamePasswordAuthenticationToken.authenticated(
            principal,
            null,
            java.util.List.of()
        );
        authentication.setDetails(new MobileSessionIdentity(17L, "mobile-device"));
        SecurityContextHolder.getContext().setAuthentication(authentication);

        var current = accessor.requireCurrent();

        assertThat(current.principal()).isEqualTo(principal);
        assertThat(current.session()).isEqualTo(new MobileSessionIdentity(17L, "mobile-device"));
    }

    @Test
    void rejectsWebOrAnonymousAuthenticationWithoutMobileSessionDetails() {
        var principal = new AuthenticatedPrincipal(42L, "employee", 503L);
        SecurityContextHolder.getContext().setAuthentication(
            UsernamePasswordAuthenticationToken.authenticated(
                principal,
                null,
                java.util.List.of()
            )
        );

        assertThatThrownBy(accessor::requireCurrent)
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("MOBILE_AUTH_SESSION_EXPIRED");
    }

    @Test
    void distinguishesDisabledAccountFromExpiredSession() {
        var principal = new AuthenticatedPrincipal(42L, "employee", 503L, 7L);
        when(userAccounts.findById(42L)).thenReturn(Optional.of(new UserAccount(
            42L,
            "employee",
            "hash",
            "员工",
            "DISABLED",
            UserAccountType.COMPANY,
            null,
            null,
            null,
            7L
        )));
        authenticate(principal);

        assertThatThrownBy(accessor::requireCurrent)
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("MOBILE_AUTH_ACCOUNT_DISABLED");
    }

    @Test
    void rejectsOldSessionAfterAuthorizationVersionChanges() {
        var principal = new AuthenticatedPrincipal(42L, "employee", 503L, 6L);
        when(userAccounts.findById(42L)).thenReturn(Optional.of(activeUser(7L)));
        authenticate(principal);

        assertThatThrownBy(accessor::requireCurrent)
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("MOBILE_AUTH_SESSION_EXPIRED");
    }

    private void authenticate(AuthenticatedPrincipal principal) {
        var authentication = UsernamePasswordAuthenticationToken.authenticated(
            principal,
            null,
            java.util.List.of()
        );
        authentication.setDetails(new MobileSessionIdentity(17L, "mobile-device"));
        SecurityContextHolder.getContext().setAuthentication(authentication);
    }

    private UserAccount activeUser(Long authVersion) {
        return new UserAccount(
            42L,
            "employee",
            "hash",
            "员工",
            "ACTIVE",
            UserAccountType.COMPANY,
            null,
            null,
            null,
            authVersion
        );
    }
}
