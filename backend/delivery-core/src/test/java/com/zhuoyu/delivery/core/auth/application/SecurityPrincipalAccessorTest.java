package com.zhuoyu.delivery.core.auth.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

class SecurityPrincipalAccessorTest {

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void corePrincipalBoundaryRejectsCollaborationExternalAccount() {
        UserAccountRepository userAccounts = mock(UserAccountRepository.class);
        UserAccount external = externalAccount();
        when(userAccounts.findById(external.id())).thenReturn(Optional.of(external));
        authenticate(external);

        BusinessException exception = catchThrowableOfType(
            () -> new SecurityPrincipalAccessor(userAccounts).requireCurrentPrincipal(),
            BusinessException.class
        );

        assertThat(exception.getCode()).isEqualTo("CORE_AUTH_ACCOUNT_TYPE_FORBIDDEN");
        assertThat(exception.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void activePrincipalBoundaryRemainsAvailableToCollaborationExternalAccounts() {
        UserAccountRepository userAccounts = mock(UserAccountRepository.class);
        UserAccount external = externalAccount();
        when(userAccounts.findById(external.id())).thenReturn(Optional.of(external));
        authenticate(external);

        AuthenticatedPrincipal principal = new SecurityPrincipalAccessor(userAccounts)
            .requireCurrentActivePrincipal();

        assertThat(principal.userId()).isEqualTo(external.id());
        assertThat(principal.username()).isEqualTo(external.username());
    }

    private void authenticate(UserAccount account) {
        AuthenticatedPrincipal principal = new AuthenticatedPrincipal(account.id(), account.username(), 21L);
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(principal, "token", List.of())
        );
    }

    private UserAccount externalAccount() {
        return new UserAccount(
            9L,
            "visitor",
            "hash",
            "外部参与方",
            "ACTIVE",
            UserAccountType.COLLAB_EXTERNAL,
            "13800138000",
            "外部单位",
            null
        );
    }
}
