package com.zhuoyu.delivery.collaboration.business;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.membership.application.ProjectOwnerActionGuard;
import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.shared.contract.collaboration.CollaborationBimDtos.ProjectBusinessProfile;
import com.zhuoyu.delivery.shared.contract.collaboration.CollaborationBimDtos.UpdateProjectBusinessProfileRequest;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.http.HttpStatus;

class CollaborationBusinessProfileServiceTest {

    private static final Long PROJECT_ID = 503L;
    private static final String WORKSPACE_TOKEN = "workspace-token";
    private static final ProjectPermission BUSINESS_VIEW =
        new ProjectPermission("BUSINESS", "VIEW", DataScope.PROJECT);
    private static final ProjectPermission BUSINESS_EDIT =
        new ProjectPermission("BUSINESS", "EDIT", DataScope.PROJECT);

    private WorkspaceAccessService workspaceAccess;
    private ProjectOwnerActionGuard ownerGuard;
    private BusinessProfileGateway gateway;
    private CollaborationBusinessProfileService service;
    private WorkspaceAccessContext context;

    @BeforeEach
    void setUp() {
        workspaceAccess = mock(WorkspaceAccessService.class);
        ownerGuard = mock(ProjectOwnerActionGuard.class);
        gateway = mock(BusinessProfileGateway.class);
        service = new CollaborationBusinessProfileService(workspaceAccess, ownerGuard, gateway);
        context = new WorkspaceAccessContext(
            101L,
            7L,
            PROJECT_ID,
            81L,
            ProjectMembership.MemberType.INTERNAL,
            4L,
            Instant.parse("2026-07-21T08:00:00Z")
        );
        when(workspaceAccess.requireAccess(PROJECT_ID, WORKSPACE_TOKEN, BUSINESS_VIEW)).thenReturn(context);
        when(workspaceAccess.requireAccess(PROJECT_ID, WORKSPACE_TOKEN, BUSINESS_EDIT)).thenReturn(context);
        when(ownerGuard.requireOwner(context)).thenReturn(context);
    }

    @Test
    void getChecksWorkspaceThenLiveOwnerBeforeReadingAndDerivesOutstandingAmount() {
        when(gateway.getProfile(7L, PROJECT_ID)).thenReturn(profile(
            PROJECT_ID,
            "1200000.00",
            "1000000.00",
            "400000.00",
            "40.00",
            8L
        ));

        ProjectBusinessProfile result = service.getProfile(PROJECT_ID, WORKSPACE_TOKEN);

        assertThat(result.projectId()).isEqualTo(PROJECT_ID);
        assertThat(result.outstandingAmount()).isEqualByComparingTo("600000.00");
        assertThat(result.paymentProgressPercent()).isEqualByComparingTo("40.00");
        assertThat(result.rowVersion()).isEqualTo(8L);
        InOrder order = inOrder(workspaceAccess, ownerGuard, gateway);
        order.verify(workspaceAccess).requireAccess(PROJECT_ID, WORKSPACE_TOKEN, BUSINESS_VIEW);
        order.verify(ownerGuard).requireOwner(context);
        order.verify(gateway).getProfile(7L, PROJECT_ID);
        order.verify(workspaceAccess).requireResourceProject(context, PROJECT_ID);
        order.verifyNoMoreInteractions();
    }

    @Test
    void getDoesNotCallAuthoritativeLedgerWhenCoreOwnerQualificationWasLost() {
        when(ownerGuard.requireOwner(context)).thenThrow(new BusinessException(
            "COLLAB_PROJECT_OWNER_REQUIRED",
            "只有当前项目负责人可以执行此操作",
            HttpStatus.FORBIDDEN
        ));

        assertThatThrownBy(() -> service.getProfile(PROJECT_ID, WORKSPACE_TOKEN))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLAB_PROJECT_OWNER_REQUIRED");

        verify(gateway, never()).getProfile(any(), any());
    }

    @Test
    void ordinaryEmployeeIsRejectedBeforeAnyBusinessFieldIsRead() {
        when(workspaceAccess.requireAccess(PROJECT_ID, WORKSPACE_TOKEN, BUSINESS_VIEW))
            .thenThrow(new BusinessException(
                "COLLAB_ACTION_FORBIDDEN",
                "当前项目角色无权执行此操作，请联系项目负责人",
                HttpStatus.FORBIDDEN
            ));

        assertThatThrownBy(() -> service.getProfile(PROJECT_ID, WORKSPACE_TOKEN))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLAB_ACTION_FORBIDDEN");

        verify(ownerGuard, never()).requireOwner(any());
        verify(gateway, never()).getProfile(any(), any());
    }

    @Test
    void updateChecksEditPermissionAndOwnerBeforePassingExpectedVersion() {
        UpdateProjectBusinessProfileRequest request = new UpdateProjectBusinessProfileRequest(
            8L,
            new BigDecimal("1200000.00"),
            new BigDecimal("1000000.00"),
            new BigDecimal("500000.00"),
            "IN_PROGRESS",
            LocalDate.parse("2026-08-31"),
            "建设单位",
            new BigDecimal("70.00"),
            LocalDate.parse("2026-12-31"),
            "更新回款"
        );
        when(gateway.updateProfile(7L, PROJECT_ID, request)).thenReturn(profile(
            PROJECT_ID,
            "1200000.00",
            "1000000.00",
            "500000.00",
            "50.00",
            9L
        ));

        ProjectBusinessProfile result = service.updateProfile(PROJECT_ID, WORKSPACE_TOKEN, request);

        assertThat(result.outstandingAmount()).isEqualByComparingTo("500000.00");
        assertThat(result.rowVersion()).isEqualTo(9L);
        InOrder order = inOrder(workspaceAccess, ownerGuard, gateway);
        order.verify(workspaceAccess).requireAccess(PROJECT_ID, WORKSPACE_TOKEN, BUSINESS_EDIT);
        order.verify(ownerGuard).requireOwner(context);
        order.verify(gateway).updateProfile(7L, PROJECT_ID, request);
        order.verify(workspaceAccess).requireResourceProject(context, PROJECT_ID);
        order.verifyNoMoreInteractions();
    }

    @Test
    void nullUpdateBodyIsRejectedAfterAuthorizationWithoutCallingTheLedger() {
        assertThatThrownBy(() -> service.updateProfile(PROJECT_ID, WORKSPACE_TOKEN, null))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLAB_BUSINESS_REQUEST_REQUIRED");

        verify(ownerGuard).requireOwner(context);
        verify(gateway, never()).updateProfile(any(), any(), any());
    }

    @Test
    void crossProjectLedgerResponseFailsClosed() {
        when(gateway.getProfile(7L, PROJECT_ID)).thenReturn(profile(
            999L,
            "1200000.00",
            "1000000.00",
            "400000.00",
            "40.00",
            8L
        ));
        when(workspaceAccess.requireResourceProject(context, 999L)).thenThrow(new BusinessException(
            "COLLAB_RESOURCE_NOT_FOUND",
            "目标资源不存在或已无权访问",
            HttpStatus.NOT_FOUND
        ));

        assertThatThrownBy(() -> service.getProfile(PROJECT_ID, WORKSPACE_TOKEN))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLAB_RESOURCE_NOT_FOUND");
    }

    @Test
    void versionConflictCarriesOnlyAVerifiedLatestCollaborationProfile() {
        UpdateProjectBusinessProfileRequest request = new UpdateProjectBusinessProfileRequest(
            8L,
            new BigDecimal("1200000.00"),
            new BigDecimal("1000000.00"),
            new BigDecimal("500000.00"),
            "IN_PROGRESS",
            LocalDate.parse("2026-08-31"),
            "建设单位",
            new BigDecimal("70.00"),
            LocalDate.parse("2026-12-31"),
            "更新回款"
        );
        when(gateway.updateProfile(7L, PROJECT_ID, request)).thenThrow(
            new BusinessProfileGateway.VersionConflict(profile(
                PROJECT_ID,
                "1200000.00",
                "1000000.00",
                "600000.00",
                "60.00",
                10L
            ))
        );

        assertThatThrownBy(() -> service.updateProfile(PROJECT_ID, WORKSPACE_TOKEN, request))
            .isInstanceOf(CollaborationBusinessVersionConflictException.class)
            .satisfies(error -> {
                CollaborationBusinessVersionConflictException conflict =
                    (CollaborationBusinessVersionConflictException) error;
                assertThat(conflict.latestProfile().projectId()).isEqualTo(PROJECT_ID);
                assertThat(conflict.latestProfile().outstandingAmount()).isEqualByComparingTo("400000.00");
                assertThat(conflict.latestProfile().rowVersion()).isEqualTo(10L);
            });
    }

    @Test
    void crossProjectLatestConflictProfileIsRejectedInsteadOfReturnedIn409Data() {
        UpdateProjectBusinessProfileRequest request = new UpdateProjectBusinessProfileRequest(
            8L,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null
        );
        when(gateway.updateProfile(7L, PROJECT_ID, request)).thenThrow(
            new BusinessProfileGateway.VersionConflict(profile(
                999L,
                "1200000.00",
                "1000000.00",
                "600000.00",
                "60.00",
                10L
            ))
        );
        when(workspaceAccess.requireResourceProject(context, 999L)).thenThrow(new BusinessException(
            "COLLAB_RESOURCE_NOT_FOUND",
            "目标资源不存在或已无权访问",
            HttpStatus.NOT_FOUND
        ));

        assertThatThrownBy(() -> service.updateProfile(PROJECT_ID, WORKSPACE_TOKEN, request))
            .isInstanceOf(BusinessException.class)
            .isNotInstanceOf(CollaborationBusinessVersionConflictException.class)
            .extracting("code")
            .isEqualTo("COLLAB_RESOURCE_NOT_FOUND");
    }

    private static BusinessProfileGateway.Profile profile(
        Long projectId,
        String budgetAmount,
        String contractAmount,
        String receivedAmount,
        String paymentProgressPercent,
        long rowVersion
    ) {
        return new BusinessProfileGateway.Profile(
            projectId,
            new BigDecimal(budgetAmount),
            new BigDecimal(contractAmount),
            new BigDecimal(receivedAmount),
            new BigDecimal(paymentProgressPercent),
            "IN_PROGRESS",
            LocalDate.parse("2026-08-31"),
            "建设单位",
            new BigDecimal("65.00"),
            LocalDate.parse("2026-12-31"),
            "按计划推进",
            rowVersion
        );
    }
}
