package com.zhuoyu.delivery.collaboration.file;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.FileDirectoryIdentityMode;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.http.HttpStatus;

class UnifiedFileQueryServiceTest {

    private static final Long PROJECT_ID = 503L;
    private static final String WORKSPACE_TOKEN = "workspace-token";
    private static final ProjectPermission FILE_VIEW =
        new ProjectPermission("FILE", "VIEW", DataScope.PROJECT);

    private WorkspaceAccessService workspaceAccess;
    private UnifiedFileQueryGateway gateway;
    private UnifiedFileQueryService service;
    private WorkspaceAccessContext context;

    @BeforeEach
    void setUp() {
        workspaceAccess = mock(WorkspaceAccessService.class);
        gateway = mock(UnifiedFileQueryGateway.class);
        service = new UnifiedFileQueryService(workspaceAccess, gateway);
        context = new WorkspaceAccessContext(
            101L,
            7L,
            PROJECT_ID,
            81L,
            ProjectMembership.MemberType.INTERNAL,
            4L,
            Instant.parse("2026-07-24T08:00:00Z")
        );
        when(workspaceAccess.requireAccess(PROJECT_ID, WORKSPACE_TOKEN, FILE_VIEW))
            .thenReturn(context);
    }

    @Test
    void authorizesBeforeReadingRootAndRechecksEveryReturnedResourceProject() {
        UnifiedFileDtos.BrowserPage page = page(PROJECT_ID, PROJECT_ID);
        when(gateway.root(PROJECT_ID, 50, null)).thenReturn(page);

        assertThat(service.root(PROJECT_ID, WORKSPACE_TOKEN, 0, null)).isEqualTo(page);

        InOrder order = inOrder(workspaceAccess, gateway);
        order.verify(workspaceAccess).requireAccess(PROJECT_ID, WORKSPACE_TOKEN, FILE_VIEW);
        order.verify(gateway).root(PROJECT_ID, 50, null);
        order.verify(workspaceAccess, times(2)).requireResourceProject(context, PROJECT_ID);
        order.verifyNoMoreInteractions();
    }

    @Test
    void oneCrossProjectEntryFailsTheWholePageClosed() {
        when(gateway.root(PROJECT_ID, 50, null)).thenReturn(page(PROJECT_ID, 999L));
        when(workspaceAccess.requireResourceProject(context, 999L)).thenThrow(
            new BusinessException(
                "COLLAB_RESOURCE_NOT_FOUND",
                "目标资源不存在或已无权访问",
                HttpStatus.NOT_FOUND
            )
        );

        assertThatThrownBy(() -> service.root(PROJECT_ID, WORKSPACE_TOKEN, 50, null))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLAB_RESOURCE_NOT_FOUND");
    }

    @Test
    void detailRejectsAResourceWhoseOpaqueIdentityDoesNotMatchTheRequest() {
        when(gateway.detail(PROJECT_ID, "lfh_expected")).thenReturn(
            detail(PROJECT_ID, "lfh_other")
        );

        assertThatThrownBy(() ->
            service.detail(PROJECT_ID, WORKSPACE_TOKEN, "lfh_expected")
        )
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLAB_RESOURCE_NOT_FOUND");
    }

    private static UnifiedFileDtos.BrowserPage page(Long pageProjectId, Long itemProjectId) {
        return new UnifiedFileDtos.BrowserPage(
            pageProjectId.toString(),
            "ldh_root",
            FileDirectoryIdentityMode.LEGACY_HYBRID,
            List.of(new UnifiedFileDtos.Breadcrumb("ldh_root", "启航华居项目")),
            List.of(new UnifiedFileDtos.BrowserEntry(
                new UnifiedFileDtos.ResourceAccess(
                    itemProjectId.toString(),
                    new UnifiedFileDtos.ResourceIdentity(
                        "ldh_child",
                        "ldh_root",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null
                    ),
                    "DIRECTORY",
                    "ACTIVE",
                    "NOT_APPLICABLE",
                    Set.of(FileAction.VIEW)
                ),
                "标准层",
                null,
                null,
                null,
                null,
                "2026-07-24T08:00:00Z",
                true,
                "启航华居项目 / 标准层"
            )),
            null,
            false,
            1L
        );
    }

    private static UnifiedFileDtos.FileDetail detail(Long projectId, String fileId) {
        return new UnifiedFileDtos.FileDetail(
            new UnifiedFileDtos.ResourceAccess(
                projectId.toString(),
                new UnifiedFileDtos.ResourceIdentity(
                    "ldh_root",
                    null,
                    fileId,
                    null,
                    null,
                    null,
                    null,
                    null
                ),
                "FILE",
                "ACTIVE",
                "OBJECT_STORED",
                Set.of(FileAction.VIEW)
            ),
            "结构模型.rvt",
            "rvt",
            "application/octet-stream",
            "MODEL",
            4096L,
            1,
            "V1",
            "STRUCTURE",
            null,
            "2026-07-24T08:00:00Z",
            "2026-07-24T08:00:00Z",
            "张工",
            "张工",
            "启航华居项目",
            "AVAILABLE",
            "READY"
        );
    }
}
