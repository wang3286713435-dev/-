package com.zhuoyu.delivery.collaboration.file;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectRoleRepository;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.FileDirectoryIdentityMode;
import com.zhuoyu.delivery.shared.contract.file.FileSearchScope;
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

    @Test
    void permissionDecorationPreservesNotScannedEvidenceAndInternalActions() {
        var safety=new UnifiedFileDtos.ContentSafety(UnifiedFileDtos.IntegrityState.VERIFIED,
            UnifiedFileDtos.ScanState.NOT_SCANNED,null);
        var access=new UnifiedFileDtos.ResourceAccess("503",null,"FILE","ACTIVE","OBJECT_STORED",
            com.zhuoyu.delivery.shared.contract.file.FileAvailabilityReason.AVAILABLE,
            Set.of(FileAction.PREVIEW,FileAction.DOWNLOAD,FileAction.SHARE),3L,safety);
        UnifiedFileDtos.ResourceAccess decorated=org.springframework.test.util.ReflectionTestUtils.invokeMethod(
            UnifiedFileQueryService.class,"decorateAccess",access,Set.of(FileAction.values()));
        assertThat(decorated.contentSafety()).isSameAs(safety);
        assertThat(decorated.allowedActions()).contains(FileAction.PREVIEW,FileAction.DOWNLOAD).doesNotContain(FileAction.SHARE);
    }

    private static final Long PROJECT_ID = 503L;
    private static final String WORKSPACE_TOKEN = "workspace-token";
    private static final ProjectPermission FILE_VIEW =
        new ProjectPermission("FILE", "VIEW", DataScope.PROJECT);

    private WorkspaceAccessService workspaceAccess;
    private UnifiedFileQueryGateway gateway;
    private ProjectRoleRepository projectRoles;
    private UnifiedFileQueryService service;
    private WorkspaceAccessContext context;

    @BeforeEach
    void setUp() {
        workspaceAccess = mock(WorkspaceAccessService.class);
        gateway = mock(UnifiedFileQueryGateway.class);
        projectRoles = mock(ProjectRoleRepository.class);
        service = new UnifiedFileQueryService(workspaceAccess, gateway, projectRoles);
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
        order.verify(workspaceAccess, times(3)).requireResourceProject(context, PROJECT_ID);
        order.verifyNoMoreInteractions();
    }

    @Test
    void temporaryModelInventoryKeepsScanEvidenceAndDoesNotRegainSharing() {
        when(projectRoles.findEffectivePermissions(PROJECT_ID, context.memberId())).thenReturn(List.of(
            new ProjectPermission("FILE", "PREVIEW", DataScope.PROJECT),
            new ProjectPermission("FILE", "DOWNLOAD", DataScope.PROJECT),
            new ProjectPermission("FILE", "SHARE", DataScope.PROJECT)
        ));
        var safety = new UnifiedFileDtos.ContentSafety(UnifiedFileDtos.IntegrityState.VERIFIED,
            UnifiedFileDtos.ScanState.NOT_SCANNED, null);
        var access = new UnifiedFileDtos.ResourceAccess("503", null, "FILE", "ACTIVE", "OBJECT_STORED",
            com.zhuoyu.delivery.shared.contract.file.FileAvailabilityReason.AVAILABLE,
            Set.of(FileAction.PREVIEW, FileAction.DOWNLOAD, FileAction.SHARE), 3L, safety);
        var entry = new UnifiedFileDtos.BrowserEntry(access, "model.ifc", "ifc", "application/ifc",
            12L, 1, null, false, "项目根目录", "FILE-001", null, null, List.of());

        var result = service.decorateInventoryEntry(context, entry);

        assertThat(result.access().contentSafety()).isSameAs(safety);
        assertThat(result.access().allowedActions()).contains(FileAction.PREVIEW, FileAction.DOWNLOAD)
            .doesNotContain(FileAction.SHARE);
        assertThat(result.platformAssetCode()).isEqualTo("FILE-001");
    }

    @Test
    void rootReturnsCurrentDirectoryAccessWithRealtimeVersionAndEffectiveActions() {
        when(projectRoles.findEffectivePermissions(PROJECT_ID, context.memberId())).thenReturn(
            List.of(
                new ProjectPermission("FILE", "CREATE_DIR", DataScope.PROJECT),
                new ProjectPermission("FILE", "UPLOAD", DataScope.PROJECT)
            )
        );
        when(gateway.root(PROJECT_ID, 50, null)).thenReturn(page(PROJECT_ID, PROJECT_ID));

        UnifiedFileDtos.BrowserPage result = service.root(
            PROJECT_ID, WORKSPACE_TOKEN, 50, null
        );

        assertThat(result.currentDirectoryAccess().projectId()).isEqualTo("503");
        assertThat(result.currentDirectoryAccess().resourceType()).isEqualTo("DIRECTORY");
        assertThat(result.currentDirectoryAccess().identity().directoryId())
            .isEqualTo(result.directoryId());
        assertThat(result.currentDirectoryAccess().rowVersion()).isEqualTo(7L);
        assertThat(result.currentDirectoryAccess().allowedActions()).containsExactlyInAnyOrder(
            FileAction.VIEW,
            FileAction.CREATE_DIR,
            FileAction.UPLOAD
        );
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
    void crossProjectCurrentDirectoryFailsTheWholePageClosed() {
        UnifiedFileDtos.BrowserPage page = page(PROJECT_ID, PROJECT_ID);
        UnifiedFileDtos.ResourceAccess current = page.currentDirectoryAccess();
        when(gateway.root(PROJECT_ID, 50, null)).thenReturn(new UnifiedFileDtos.BrowserPage(
            page.projectId(),
            page.directoryId(),
            new UnifiedFileDtos.ResourceAccess(
                "999", current.identity(), current.resourceType(), current.lifecycleState(),
                current.storageState(), current.availabilityReason(), current.allowedActions(),
                current.rowVersion()
            ),
            page.identityMode(), page.breadcrumbs(), page.items(), page.nextCursor(),
            page.hasMore(), page.total()
        ));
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
    void entriesRejectsCurrentDirectoryWhoseOpaqueIdentityDoesNotMatchPage() {
        UnifiedFileDtos.BrowserPage page = page(PROJECT_ID, PROJECT_ID);
        UnifiedFileDtos.ResourceAccess current = page.currentDirectoryAccess();
        when(gateway.entries(PROJECT_ID, "ldh_root", 50, null)).thenReturn(
            new UnifiedFileDtos.BrowserPage(
                page.projectId(),
                page.directoryId(),
                new UnifiedFileDtos.ResourceAccess(
                    current.projectId(),
                    new UnifiedFileDtos.ResourceIdentity(
                        "ldh_other", null, null, null, null, null, null, null
                    ),
                    current.resourceType(), current.lifecycleState(), current.storageState(),
                    current.availabilityReason(), current.allowedActions(), current.rowVersion()
                ),
                page.identityMode(), page.breadcrumbs(), page.items(), page.nextCursor(),
                page.hasMore(), page.total()
            )
        );

        assertThatThrownBy(() -> service.entries(
            PROJECT_ID, WORKSPACE_TOKEN, "ldh_root", 50, null
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLAB_RESOURCE_NOT_FOUND");
    }

    @Test
    void projectSearchAlwaysReturnsTheProjectRootDirectoryContext() {
        UnifiedFileDtos.BrowserPage rootPage = page(PROJECT_ID, PROJECT_ID);
        when(gateway.search(
            PROJECT_ID, "结构", FileSearchScope.PROJECT, null, 50, null
        )).thenReturn(rootPage);

        UnifiedFileDtos.BrowserPage result = service.search(
            PROJECT_ID,
            WORKSPACE_TOKEN,
            "结构",
            FileSearchScope.PROJECT,
            "ldh_floor_from_client",
            50,
            null
        );

        assertThat(result.directoryId()).isEqualTo("ldh_root");
        assertThat(result.currentDirectoryAccess().identity().directoryId())
            .isEqualTo("ldh_root");
        verify(gateway).search(
            PROJECT_ID, "结构", FileSearchScope.PROJECT, null, 50, null
        );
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

    @Test
    void internalMemberGetsOnlyApplicableEffectiveM1ActionsOnObjectifiedFile() {
        when(projectRoles.findEffectivePermissions(PROJECT_ID, context.memberId())).thenReturn(
            List.of(
                new ProjectPermission("FILE", "CREATE_DIR", DataScope.PROJECT),
                new ProjectPermission("FILE", "RENAME", DataScope.PROJECT),
                new ProjectPermission("FILE", "MOVE", DataScope.PROJECT),
                new ProjectPermission("FILE", "COPY", DataScope.PROJECT),
                new ProjectPermission("FILE", "TRASH", DataScope.PROJECT)
            )
        );
        when(gateway.detail(PROJECT_ID, "lfh_file"))
            .thenReturn(detail(PROJECT_ID, "lfh_file"));

        UnifiedFileDtos.FileDetail result = service.detail(
            PROJECT_ID, WORKSPACE_TOKEN, "lfh_file"
        );

        assertThat(result.access().allowedActions()).containsExactlyInAnyOrder(
            FileAction.VIEW,
            FileAction.RENAME,
            FileAction.MOVE,
            FileAction.COPY,
            FileAction.TRASH
        );
        assertThat(result.access().allowedActions()).doesNotContain(FileAction.CREATE_DIR);
    }

    @Test
    void unsupportedPreviewDoesNotHideFileManagementActions() {
        when(projectRoles.findEffectivePermissions(PROJECT_ID, context.memberId())).thenReturn(
            List.of(
                new ProjectPermission("FILE", "RENAME", DataScope.PROJECT),
                new ProjectPermission("FILE", "MOVE", DataScope.PROJECT),
                new ProjectPermission("FILE", "COPY", DataScope.PROJECT),
                new ProjectPermission("FILE", "TRASH", DataScope.PROJECT)
            )
        );
        UnifiedFileDtos.FileDetail detail = detail(PROJECT_ID, "lfh_file");
        when(gateway.detail(PROJECT_ID, "lfh_file")).thenReturn(
            new UnifiedFileDtos.FileDetail(
                new UnifiedFileDtos.ResourceAccess(
                    detail.access().projectId(),
                    detail.access().identity(),
                    detail.access().resourceType(),
                    detail.access().lifecycleState(),
                    detail.access().storageState(),
                    com.zhuoyu.delivery.shared.contract.file.FileAvailabilityReason.UNSUPPORTED_PREVIEW,
                    detail.access().allowedActions(),
                    detail.access().rowVersion()
                ),
                detail.name(), detail.extension(), detail.mimeType(), detail.fileKind(),
                detail.sizeBytes(), detail.revisionNumber(), detail.versionLabel(),
                detail.disciplineCode(), detail.businessCategory(), detail.createdAt(),
                detail.modifiedAt(), detail.createdByName(), detail.modifiedByName(),
                detail.locationLabel(), "UNSUPPORTED", detail.modelState()
            )
        );

        UnifiedFileDtos.FileDetail result = service.detail(
            PROJECT_ID, WORKSPACE_TOKEN, "lfh_file"
        );

        assertThat(result.access().allowedActions()).contains(
            FileAction.RENAME, FileAction.MOVE, FileAction.COPY, FileAction.TRASH
        );
    }

    @Test
    void objectifiedActiveFileExposesVersionActionsWhenUserHasPermissions() {
        when(projectRoles.findEffectivePermissions(PROJECT_ID, context.memberId())).thenReturn(
            List.of(
                new ProjectPermission("FILE", "UPLOAD_VERSION", DataScope.PROJECT),
                new ProjectPermission("FILE", "SWITCH_CURRENT", DataScope.PROJECT)
            )
        );
        when(gateway.detail(PROJECT_ID, "lfh_file")).thenReturn(detail(PROJECT_ID, "lfh_file"));

        UnifiedFileDtos.FileDetail result = service.detail(PROJECT_ID, WORKSPACE_TOKEN, "lfh_file");

        assertThat(result.access().allowedActions()).contains(
            FileAction.UPLOAD_VERSION, FileAction.SWITCH_CURRENT
        );
    }

    private static UnifiedFileDtos.BrowserPage page(Long pageProjectId, Long itemProjectId) {
        return new UnifiedFileDtos.BrowserPage(
            pageProjectId.toString(),
            "ldh_root",
            new UnifiedFileDtos.ResourceAccess(
                pageProjectId.toString(),
                new UnifiedFileDtos.ResourceIdentity(
                    "ldh_root", null, null, null, null, null, null, null
                ),
                "DIRECTORY",
                "ACTIVE",
                "NOT_APPLICABLE",
                Set.of(FileAction.VIEW),
                7L
            ),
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
