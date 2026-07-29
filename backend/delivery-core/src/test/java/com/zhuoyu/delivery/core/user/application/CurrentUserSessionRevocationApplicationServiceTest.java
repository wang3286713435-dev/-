package com.zhuoyu.delivery.core.user.application;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.auth.application.UnifiedSessionRevocationService;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.rbac.application.PermissionApplicationService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.core.user.dto.UserPasswordChangeRequest;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

class CurrentUserSessionRevocationApplicationServiceTest {

    @Test
    void passwordChangeRevokesEveryTerminalAfterPersistingTheNewHash() {
        UserAccountRepository users = mock(UserAccountRepository.class);
        PasswordEncoder passwords = mock(PasswordEncoder.class);
        UnifiedSessionRevocationService revocations =
            mock(UnifiedSessionRevocationService.class);
        UserAccount user = activeUser();
        when(users.findById(user.id())).thenReturn(Optional.of(user));
        when(passwords.matches("old-secret", user.passwordHash())).thenReturn(true);
        when(passwords.encode("new-secret")).thenReturn("new-password-hash");
        CurrentUserApplicationService service = new CurrentUserApplicationService(
            users,
            mock(ProjectAccessApplicationService.class),
            mock(PermissionApplicationService.class),
            passwords,
            mock(AuditLogApplicationService.class),
            mock(SystemRoleApplicationService.class),
            revocations
        );

        service.changePassword(
            user.id(),
            503L,
            new UserPasswordChangeRequest("old-secret", "new-secret")
        );

        var ordered = org.mockito.Mockito.inOrder(users, revocations);
        ordered.verify(users).updatePasswordHash(user.id(), "new-password-hash");
        ordered.verify(revocations).revokeAllTerminals(
            user.id(),
            user.id(),
            "PASSWORD_CHANGED"
        );
    }

    @Test
    void currentEmployeeCanRevokeEveryTerminalWithAnAuditedAccountEvent() {
        UserAccountRepository users = mock(UserAccountRepository.class);
        AuditLogApplicationService audit = mock(AuditLogApplicationService.class);
        UnifiedSessionRevocationService revocations =
            mock(UnifiedSessionRevocationService.class);
        UserAccount user = activeUser();
        when(users.findById(user.id())).thenReturn(Optional.of(user));
        CurrentUserApplicationService service = new CurrentUserApplicationService(
            users,
            mock(ProjectAccessApplicationService.class),
            mock(PermissionApplicationService.class),
            mock(PasswordEncoder.class),
            audit,
            mock(SystemRoleApplicationService.class),
            revocations
        );

        service.revokeAllSessions(user.id(), 503L);

        verify(revocations).revokeAllTerminals(
            user.id(),
            user.id(),
            "USER_REVOKE_ALL"
        );
        verify(audit).record(
            503L,
            "core.auth.sessions.revoke_all",
            "USER",
            String.valueOf(user.id()),
            user.id(),
            Map.of("reason", "USER_REVOKE_ALL")
        );
    }

    private static UserAccount activeUser() {
        return new UserAccount(
            9L,
            "employee",
            "stored-password-hash",
            "员工",
            "ACTIVE",
            UserAccountType.COMPANY,
            "13800138000",
            "项目部",
            null,
            7L
        );
    }
}
