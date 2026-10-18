package com.zhuoyu.delivery.collaboration.projectcontract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.shared.contract.project.ProjectContractQueryDtos;
import com.zhuoyu.delivery.shared.contract.project.ProjectContractQueryDtos.ProjectContractAction;
import com.zhuoyu.delivery.shared.contract.project.ProjectContractQueryDtos.ProjectContractProfile;
import com.zhuoyu.delivery.shared.contract.project.ProjectContractQueryGateway;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class CollaborationProjectContractQueryServiceTest {

    @Test
    void internalMemberReadsTheDataHubSnapshotAfterWorkspaceAndLivePermissionChecks() {
        WorkspaceAccessService workspaceAccess = mock(WorkspaceAccessService.class);
        AuthorizationGateway authorization = mock(AuthorizationGateway.class);
        ProjectContractQueryGateway queries = mock(ProjectContractQueryGateway.class);
        WorkspaceAccessContext context = context(ProjectMembership.MemberType.INTERNAL);
        when(workspaceAccess.requireProjectAccess(503L, "workspace-token")).thenReturn(context);
        when(authorization.isAllowed(
            7L, 503L, "PROJECT_CONTRACT:MANAGE", "PROJECT"
        )).thenReturn(false);
        when(queries.findByProjectId(503L, false)).thenReturn(profile(503L, false));
        var service = new CollaborationProjectContractQueryService(
            workspaceAccess,
            authorization,
            queries
        );

        ProjectContractProfile result = service.get(503L, "workspace-token");

        verify(authorization).requireAllowed(
            7L, 503L, "PROJECT_CONTRACT:VIEW", "PROJECT"
        );
        verify(workspaceAccess).requireResourceProject(context, 503L);
        assertThat(result.contractVersion())
            .isEqualTo(ProjectContractQueryDtos.CONTRACT_VERSION);
        assertThat(result.availableActions()).containsExactly(ProjectContractAction.VIEW);
    }

    @Test
    void externalMemberIsRejectedBeforeTheDataHubContractGatewayIsCalled() {
        WorkspaceAccessService workspaceAccess = mock(WorkspaceAccessService.class);
        AuthorizationGateway authorization = mock(AuthorizationGateway.class);
        ProjectContractQueryGateway queries = mock(ProjectContractQueryGateway.class);
        when(workspaceAccess.requireProjectAccess(503L, "workspace-token"))
            .thenReturn(context(ProjectMembership.MemberType.EXTERNAL));
        var service = new CollaborationProjectContractQueryService(
            workspaceAccess,
            authorization,
            queries
        );

        assertThatThrownBy(() -> service.get(503L, "workspace-token"))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("PROJECT_CONTRACT_FORBIDDEN");
        verify(authorization, never()).requireAllowed(
            7L, 503L, "PROJECT_CONTRACT:VIEW", "PROJECT"
        );
        verify(queries, never()).findByProjectId(503L, false);
    }

    @Test
    void rejectsAContractSnapshotThatDoesNotBelongToTheLockedWorkspaceProject() {
        WorkspaceAccessService workspaceAccess = mock(WorkspaceAccessService.class);
        AuthorizationGateway authorization = mock(AuthorizationGateway.class);
        ProjectContractQueryGateway queries = mock(ProjectContractQueryGateway.class);
        WorkspaceAccessContext context = context(ProjectMembership.MemberType.INTERNAL);
        when(workspaceAccess.requireProjectAccess(503L, "workspace-token")).thenReturn(context);
        when(queries.findByProjectId(503L, false)).thenReturn(profile(504L, false));
        doThrow(new BusinessException(
            "COLLAB_PROJECT_CONTEXT_MISMATCH",
            "project mismatch",
            HttpStatus.FORBIDDEN
        )).when(workspaceAccess).requireResourceProject(context, 504L);
        var service = new CollaborationProjectContractQueryService(
            workspaceAccess,
            authorization,
            queries
        );

        assertThatThrownBy(() -> service.get(503L, "workspace-token"))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLAB_PROJECT_CONTEXT_MISMATCH");
    }

    @Test
    void personalDenyReturnsAStableForbiddenCodeWithoutReadingTheContractLedger() {
        WorkspaceAccessService workspaceAccess = mock(WorkspaceAccessService.class);
        AuthorizationGateway authorization = mock(AuthorizationGateway.class);
        ProjectContractQueryGateway queries = mock(ProjectContractQueryGateway.class);
        when(workspaceAccess.requireProjectAccess(503L, "workspace-token"))
            .thenReturn(context(ProjectMembership.MemberType.INTERNAL));
        doThrow(new BusinessException(
            "AUTH_PERMISSION_DENIED",
            "forbidden",
            HttpStatus.FORBIDDEN
        ))
            .when(authorization)
            .requireAllowed(7L, 503L, "PROJECT_CONTRACT:VIEW", "PROJECT");
        var service = new CollaborationProjectContractQueryService(
            workspaceAccess,
            authorization,
            queries
        );

        assertThatThrownBy(() -> service.get(503L, "workspace-token"))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("PROJECT_CONTRACT_FORBIDDEN");
        verify(queries, never()).findByProjectId(503L, false);
    }

    private static WorkspaceAccessContext context(ProjectMembership.MemberType memberType) {
        return new WorkspaceAccessContext(
            101L,
            7L,
            503L,
            81L,
            memberType,
            4L,
            Instant.parse("2026-08-06T12:00:00Z")
        );
    }

    private static ProjectContractProfile profile(Long projectId, boolean editable) {
        return new ProjectContractProfile(
            ProjectContractQueryDtos.CONTRACT_VERSION,
            projectId,
            "P-" + projectId,
            projectId == 503L ? "启航华居项目" : "其他项目",
            null,
            null,
            BigDecimal.ZERO,
            null,
            BigDecimal.ZERO,
            "UNSET",
            null,
            3,
            null,
            List.of(),
            null,
            null,
            null,
            editable,
            List.of(ProjectContractAction.VIEW),
            0L
        );
    }
}
