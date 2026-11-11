package com.zhuoyu.delivery.collaboration.workspace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.zhuoyu.delivery.collaboration.webauth.CollaborationWebAuthService;
import com.zhuoyu.delivery.collaboration.webauth.CollaborationWebAuthDtos;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.shared.contract.workspace.TemporaryWorkspaceDtos;
import org.junit.jupiter.api.Test;

class TemporaryWorkspaceServiceTest {
    @Test
    void employeeCannotCreateOrInviteEvenWhenItSuppliesAValidLobbyCookie() {
        var auth = mock(CollaborationWebAuthService.class);
        var roles = mock(SystemRoleApplicationService.class);
        var authorization = mock(AuthorizationGateway.class);
        var gateway = mock(TemporaryWorkspaceGateway.class);
        var actor = new CollaborationWebAuthDtos.LobbyUser(8L,
            com.zhuoyu.delivery.core.user.domain.UserAccountType.COMPANY);
        when(auth.requireLobbyUserAndCsrf("cookie", "csrf")).thenReturn(actor);
        doThrow(new com.zhuoyu.delivery.shared.exception.BusinessException("CORE_SYSTEM_ROLE_MANAGE_FORBIDDEN",
            "Forbidden", org.springframework.http.HttpStatus.FORBIDDEN)).when(roles).requireSuperAdmin(8L);
        var service = new TemporaryWorkspaceService(auth, roles, authorization, gateway);
        assertThatThrownBy(() -> service.create("cookie", "csrf", "request-1", new TemporaryWorkspaceDtos.TemporaryWorkspaceCreateRequest("Name")))
            .extracting("code").isEqualTo("CORE_SYSTEM_ROLE_MANAGE_FORBIDDEN");
        assertThatThrownBy(() -> service.setMember("cookie", "csrf", 503L, 9L, true))
            .extracting("code").isEqualTo("CORE_SYSTEM_ROLE_MANAGE_FORBIDDEN");
        verifyNoInteractions(gateway);
    }

    @Test
    void administratorWithoutAnyProjectCanCreateUsingLobbyIdentity() {
        var auth = mock(CollaborationWebAuthService.class);
        var roles = mock(SystemRoleApplicationService.class);
        var authorization = mock(AuthorizationGateway.class);
        var gateway = mock(TemporaryWorkspaceGateway.class);
        var actor = mock(CollaborationWebAuthDtos.LobbyUser.class);
        when(actor.userId()).thenReturn(7L);
        when(auth.requireLobbyUserAndCsrf("cookie", "csrf")).thenReturn(actor);
        when(authorization.usesSimpleProjectMembership()).thenReturn(true);
        var result = new TemporaryWorkspaceDtos.TemporaryWorkspaceCreateResult(
            new TemporaryWorkspaceDtos.TemporaryWorkspace(503L, "TEMPORARY", "Design", "READY"), false);
        when(gateway.create(7L, "request-1", "Design")).thenReturn(result);
        var service = new TemporaryWorkspaceService(auth, roles, authorization, gateway);

        assertThat(service.create("cookie", "csrf", "request-1",
            new TemporaryWorkspaceDtos.TemporaryWorkspaceCreateRequest(" Design "))).isEqualTo(result);
        verify(roles).requireSuperAdmin(7L);
        verify(gateway).create(7L, "request-1", "Design");
        verifyNoMoreInteractions(gateway);
    }
}
