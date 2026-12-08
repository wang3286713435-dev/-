package com.zhuoyu.delivery.collaboration.file;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.application.ProjectOwnerActionGuard;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Set;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.http.HttpStatus;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class CollaborationFileModelPreviewServiceTest {

    private static final ProjectPermission BIM_VIEW =
        new ProjectPermission("BIM", "VIEW", DataScope.PROJECT);

    @Mock private WorkspaceAccessService workspaces;
    @Mock private CollaborationFileModelPreviewGateway gateway;
    @Mock private ProjectOwnerActionGuard ownerGuard;

    private CollaborationFileModelPreviewService service;

    @BeforeEach
    void setUp() {
        service = new CollaborationFileModelPreviewService(workspaces, gateway, ownerGuard);
        when(workspaces.requireAccess(505L, "workspace", BIM_VIEW))
            .thenReturn(new WorkspaceAccessContext(
                17L,
                7L,
                505L,
                9L,
                ProjectMembership.MemberType.INTERNAL,
                3L,
                Instant.parse("2026-08-19T23:00:00Z")
            ));
    }

    @Test
    void mapsExistingBimViewPermissionToTheThreeIndependentPreviewActions() {
        BimLwDtos.FileModelPreviewResult expected = result();
        when(gateway.open(7L, 505L, fileId(), allActions(), null)).thenReturn(expected);

        assertThat(service.open(505L, fileId(), "workspace", null)).isSameAs(expected);

        verify(workspaces).requireAccess(505L, "workspace", BIM_VIEW);
        verify(gateway).open(7L, 505L, fileId(), allActions(), null);
    }

    @Test
    void statusAndRetryRepeatWorkspaceValidationInsteadOfTrustingAFileHandle() {
        when(gateway.status(7L, 505L, fileId(), allActions(), null)).thenReturn(result());
        when(gateway.retry(7L, 505L, fileId(), allActions(), null)).thenReturn(result());

        service.status(505L, fileId(), "workspace", null);
        service.retry(505L, fileId(), "workspace", null);

        verify(workspaces, org.mockito.Mockito.times(2))
            .requireAccess(505L, "workspace", BIM_VIEW);
        verify(gateway).status(7L, 505L, fileId(), allActions(), null);
        verify(gateway).retry(7L, 505L, fileId(), allActions(), null);
    }

    @Test
    void dashboardRepeatsWorkspaceAndBimViewValidation() {
        BimLwDtos.ProjectBimLwDashboard expected = dashboard();
        when(ownerGuard.requireOwner(any())).thenThrow(new BusinessException(
            "COLLAB_PROJECT_OWNER_REQUIRED", "只有项目负责人可以修改策略", HttpStatus.FORBIDDEN
        ));
        when(gateway.dashboard(7L, 505L, null, 50, allActions(), false))
            .thenReturn(expected);

        assertThat(service.dashboard(505L, null, 50, "workspace"))
            .isSameAs(expected);

        verify(workspaces).requireAccess(505L, "workspace", BIM_VIEW);
        verify(gateway).dashboard(7L, 505L, null, 50, allActions(), false);
    }

    private static Set<BimLwDtos.ModelPreviewAction> allActions() {
        return Set.of(BimLwDtos.ModelPreviewAction.values());
    }

    private static BimLwDtos.FileModelPreviewResult result() {
        return new BimLwDtos.FileModelPreviewResult(
            "505",
            fileId(),
            null,
            BimLwDtos.ModelPreviewState.SOURCE_NOT_READY,
            Set.of(BimLwDtos.ModelPreviewAction.VIEW_MODEL),
            null,
            null,
            null,
            null,
            null,
            null,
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
    }

    private static BimLwDtos.ProjectBimLwDashboard dashboard() {
        return new BimLwDtos.ProjectBimLwDashboard(
            "505",
            new BimLwDtos.ProjectBimLwSummary(0, 0, 0, 0, 0, 0, 0, 0),
            java.util.List.of(),
            null,
            false
        );
    }

    private static String fileId() {
        return "cfh_123e4567-e89b-12d3-a456-426614174000";
    }
}
