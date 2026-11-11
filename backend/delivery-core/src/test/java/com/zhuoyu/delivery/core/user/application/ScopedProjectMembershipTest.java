package com.zhuoyu.delivery.core.user.application;

import static org.mockito.Mockito.*;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.auth.application.AuthorizationMutationLockService;
import com.zhuoyu.delivery.core.auth.application.UnifiedSessionRevocationService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.core.user.repository.EmployeeManagementRepository;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

class ScopedProjectMembershipTest {
    @Test
    void invitationChangesOnlyOneProjectAndRevokesOldSessions() {
        var repository = mock(EmployeeManagementRepository.class);
        var roles = mock(SystemRoleApplicationService.class);
        var audit = mock(AuditLogApplicationService.class);
        var locks = mock(AuthorizationMutationLockService.class);
        var service = new EmployeeManagementApplicationService(repository, audit,
            mock(PasswordEncoder.class), roles, mock(UnifiedSessionRevocationService.class), locks);
        ReflectionTestUtils.setField(service, "simpleProjectMembership", true);
        when(repository.findEmployeeBase(8L)).thenReturn(Optional.of(
            new EmployeeManagementRepository.EmployeeBaseRecord(8L, "fixture", null, "Employee", null,
                "ACTIVE", null, null, null, 1L)));
        when(repository.resolveActiveTemplateRoleIds(List.of("DELIVERY_MEMBER")))
            .thenReturn(Map.of("DELIVERY_MEMBER", 4L));
        when(repository.findProjectRoleAssignments(8L)).thenReturn(List.of());

        service.setProjectMembership(7L, 8L, 503L, true);

        verify(repository).replaceSingleProjectMembership(8L, 503L, 4L, true, 7L);
        verify(repository, never()).replaceProjectRoles(any(), any(), any(), any());
        verify(roles).invalidateAuthorizationSessions(8L, 7L);
        verify(locks).lockProjectRoleChange(8L, List.of(503L), List.of(4L));
    }
}
