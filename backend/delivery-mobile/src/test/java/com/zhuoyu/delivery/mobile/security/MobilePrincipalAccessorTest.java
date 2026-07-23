package com.zhuoyu.delivery.mobile.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

class MobilePrincipalAccessorTest {

    private final MobilePrincipalAccessor accessor = new MobilePrincipalAccessor();

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void readsOnlyMobileNativePrincipalAndSessionDetails() {
        var principal = new AuthenticatedPrincipal(42L, "employee", 503L);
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
            .isEqualTo("MOBILE_AUTH_REQUIRED");
    }
}
