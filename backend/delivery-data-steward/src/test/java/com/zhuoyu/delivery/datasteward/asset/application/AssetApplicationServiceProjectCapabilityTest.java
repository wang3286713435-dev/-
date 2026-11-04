package com.zhuoyu.delivery.datasteward.asset.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.core.project.application.ProjectContextApplicationService;
import com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService;
import com.zhuoyu.delivery.core.rbac.repository.PermissionRepository;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.datasteward.asset.agent.AgentPrincipal;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.AssetProjectArchiveRequest;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.AssetProjectResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.AssetProjectFavoriteRequest;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.AssetProjectIdentityUpdateRequest;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.FileAssetResponse;
import com.zhuoyu.delivery.datasteward.asset.repository.AgentAnnotationRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetDeleteRequestRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetDisciplineRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetImportJobRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetImportRowRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetEventRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetJobRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetPathMappingRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetScanCandidateRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetScanTaskRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.BimAssetRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.FileAccessTicketRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.NasSourceStateRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.NonstandardDirectoryRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.StorageRootRepository;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import java.util.List;
import java.util.Set;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos.ContentSafety;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos.IntegrityState;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos.ScanState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.Arguments;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class AssetApplicationServiceProjectCapabilityTest {

    @Test
    void simpleModeDoesNotLetLegacyFileRowsBypassCurrentMembership() {
        var files = mock(BimAssetRepository.class);
        var authorization = mock(ProjectAuthorizationApplicationService.class);
        when(authorization.usesSimpleProjectMembership()).thenReturn(true);
        org.mockito.Mockito.doThrow(new com.zhuoyu.delivery.shared.exception.BusinessException(
            "CORE_PROJECT_PERMISSION_FORBIDDEN", "成员已移除", org.springframework.http.HttpStatus.FORBIDDEN))
            .when(authorization).requireAllowed(7L,503L,"DATA_STEWARD_FILE_READ","PROJECT");
        when(files.listFileById(7L,91L)).thenReturn(List.of(safetyFile(
            new ContentSafety(IntegrityState.VERIFIED,ScanState.NOT_SCANNED,null))));
        var service=service(files,authorization);
        assertThatThrownBy(()->service.getFileById(7L,91L)).extracting("code").isEqualTo("CORE_PROJECT_PERMISSION_FORBIDDEN");
        assertThatThrownBy(()->service.listFileAssets(7L,503L,null,null,null,null,null,null,null))
            .extracting("code").isEqualTo("CORE_PROJECT_PERMISSION_FORBIDDEN");
        org.mockito.Mockito.verify(files,org.mockito.Mockito.never()).listFiles(
            eq(7L),eq(503L),any(),any(),any(),any(),any(),any(),any(),any(),org.mockito.ArgumentMatchers.anyInt(),org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    void displayListPreservesUnscannedEvidenceWhileHidingPhysicalPaths() {
        var files = mock(BimAssetRepository.class);
        var safety = new ContentSafety(IntegrityState.VERIFIED, ScanState.NOT_SCANNED, null);
        var file = safetyFile(safety);
        when(files.listFiles(7L, 503L, null, null, null, null, null, null, null, null, 0, 200))
            .thenReturn(List.of(file));
        var service = service(files, mock(ProjectAuthorizationApplicationService.class));

        var result = service.listFileAssetsForDisplay(7L, 503L, null, null, null, null, null, null, null);

        assertThat(result).singleElement().satisfies(value -> {
            assertThat(value.contentSafety()).isEqualTo(safety);
            assertThat(value.storagePath()).isNull();
            assertThat(value.logicalPath()).isEqualTo("report.pdf");
        });
    }

    @ParameterizedTest(name = "{0} preserves {1} evidence")
    @MethodSource("displayEvidenceCases")
    void allDisplaySurfacesPreserveExactEvidenceWithoutPhysicalLocators(String surface, ScanState scan) {
        var files = mock(BimAssetRepository.class);
        var safety = new ContentSafety(scan == ScanState.UNKNOWN ? IntegrityState.UNKNOWN : IntegrityState.VERIFIED,
            scan, scan == ScanState.SAFE ? "2026-11-02T00:00:00Z" : null);
        var file = safetyFile(safety);
        when(files.listFiles(eq(7L), eq(503L), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null),
            eq(null), org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyInt())).thenReturn(List.of(file));
        when(files.countFiles(7L, 503L, null, null, null, null, null, null, null, null)).thenReturn(1L);
        when(files.listFileById(7L, 91L)).thenReturn(List.of(file));
        var service = service(files, mock(ProjectAuthorizationApplicationService.class));
        var result = switch (surface) {
            case "LIST" -> service.listFileAssetsForDisplay(7L, 503L, null, null, null, null, null, null, null).getFirst();
            case "PAGE" -> service.listFileAssetsPageForDisplay(7L, 503L, null, null, null, null, null, null,
                null, null, 1, 50).items().getFirst();
            case "DETAIL" -> service.getFileByIdForDisplay(7L, 91L);
            default -> throw new IllegalArgumentException("test surface");
        };
        assertThat(result).usingRecursiveComparison().ignoringFields("storagePath", "logicalPath").isEqualTo(file);
        assertThat(result.storagePath()).isNull();
        assertThat(result.logicalPath()).isEqualTo("report.pdf");
    }

    private static java.util.stream.Stream<Arguments> displayEvidenceCases() {
        return java.util.stream.Stream.of("LIST", "PAGE", "DETAIL").flatMap(surface ->
            java.util.Arrays.stream(ScanState.values()).map(scan -> Arguments.of(surface, scan)));
    }

    @Test
    void listProjectsAddsServerAuthoritativeCollaborationCapabilityWithOneBatchEvaluation() {
        BimAssetRepository projects = mock(BimAssetRepository.class);
        ProjectAuthorizationApplicationService projectAuthorization =
            mock(ProjectAuthorizationApplicationService.class);
        AssetApplicationService service = service(projects, projectAuthorization);
        when(projects.listProjects(7L, "C塔", "MANUAL")).thenReturn(List.of(
            project(503L),
            project(504L)
        ));
        when(projectAuthorization.listAllowedProjectIds(
            7L,
            List.of(503L, 504L),
            "COLLAB:ENTER:PROJECT",
            "PROJECT"
        )).thenReturn(Set.of(503L));
        when(projectAuthorization.listAllowedProjectIds(
            7L,
            List.of(503L, 504L),
            "CORE_PROJECT_IDENTITY_MANAGE",
            "PROJECT"
        )).thenReturn(Set.of(504L));

        List<AssetProjectResponse> result = service.listProjects(7L, "C塔", "MANUAL");

        assertThat(result)
            .extracting(AssetProjectResponse::canEnterCollaboration)
            .containsExactly(true, false);
        assertThat(result)
            .extracting(AssetProjectResponse::canManageIdentity)
            .containsExactly(false, true);
        verify(projectAuthorization).listAllowedProjectIds(
            7L,
            List.of(503L, 504L),
            "COLLAB:ENTER:PROJECT",
            "PROJECT"
        );
    }

    @Test
    void projectIdentityUpdateFailsClosedBeforeReadingProjectWhenPermissionIsMissing() {
        BimAssetRepository projects = mock(BimAssetRepository.class);
        ProjectAuthorizationApplicationService projectAuthorization =
            mock(ProjectAuthorizationApplicationService.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AssetApplicationService service = service(
            projects,
            projectAuthorization,
            jdbc,
            mock(SystemRoleApplicationService.class)
        );
        when(projectAuthorization.isAllowed(
            7L,
            503L,
            "CORE_PROJECT_IDENTITY_MANAGE",
            "PROJECT"
        )).thenReturn(false);

        assertThatThrownBy(() -> service.updateProjectIdentity(
            7L,
            503L,
            new AssetProjectIdentityUpdateRequest("QH")
        )).satisfies(error -> assertThat(error)
            .hasMessageContaining("项目负责人")
        );
        org.mockito.Mockito.verifyNoInteractions(jdbc);
    }

    @Test
    void agentProjectApiNeverInheritsTheHumanCollaborationEntryCapability() {
        BimAssetRepository projects = mock(BimAssetRepository.class);
        AgentApplicationService service = new AgentApplicationService(
            projects,
            mock(AssetEventRepository.class),
            mock(AssetJobRepository.class),
            mock(AgentAnnotationRepository.class),
            mock(AssetDeleteRequestRepository.class),
            mock(AssetScanTaskRepository.class),
            mock(AssetPathMappingRepository.class),
            mock(EventApplicationService.class),
            mock(ChecksumApplicationService.class)
        );
        when(projects.listProjects(7L, null)).thenReturn(List.of(
            project(503L).withCanEnterCollaboration(true)
        ));

        List<AssetProjectResponse> result = service.listProjects(new AgentPrincipal(
            91L,
            "worker",
            "ALL_PROJECTS",
            List.of(),
            7L
        ));

        assertThat(result).singleElement().satisfies(project ->
            assertThat(project.canEnterCollaboration()).isFalse()
        );
    }

    @Test
    void favoriteResponseKeepsTheServerAuthoritativeCollaborationCapability() {
        BimAssetRepository projects = mock(BimAssetRepository.class);
        ProjectAuthorizationApplicationService projectAuthorization =
            mock(ProjectAuthorizationApplicationService.class);
        AssetApplicationService service = service(projects, projectAuthorization);
        when(projects.userCanAccessProject(7L, 503L)).thenReturn(true);
        when(projects.listProjects(7L, null)).thenReturn(List.of(project(503L)));
        when(projectAuthorization.listAllowedProjectIds(
            7L,
            List.of(503L),
            "COLLAB:ENTER:PROJECT",
            "PROJECT"
        )).thenReturn(Set.of(503L));

        AssetProjectResponse response = service.setProjectFavorite(
            7L,
            503L,
            new AssetProjectFavoriteRequest(true)
        );

        assertThat(response.canEnterCollaboration()).isTrue();
    }

    @Test
    void archiveRechecksCurrentSuperAdminBeforeReadingOrWritingTheProject() {
        BimAssetRepository projects = mock(BimAssetRepository.class);
        ProjectAuthorizationApplicationService projectAuthorization =
            mock(ProjectAuthorizationApplicationService.class);
        SystemRoleApplicationService systemRoles =
            mock(SystemRoleApplicationService.class);
        when(systemRoles.isSuperAdmin(7L)).thenReturn(true);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(
            anyString(),
            any(RowMapper.class),
            eq(503L)
        )).thenReturn(List.of());
        AssetApplicationService service = service(
            projects,
            projectAuthorization,
            jdbc,
            systemRoles
        );

        assertThatThrownBy(() -> service.archiveProject(
            7L,
            503L,
            new AssetProjectArchiveRequest(true, "P-503")
        ));

        var ordered = org.mockito.Mockito.inOrder(systemRoles, jdbc);
        ordered.verify(systemRoles)
            .lockSuperAdminManagementWrite(7L, List.of());
        ordered.verify(jdbc).query(
            anyString(),
            any(RowMapper.class),
            eq(503L)
        );
    }

    private static AssetApplicationService service(
        BimAssetRepository projects,
        ProjectAuthorizationApplicationService projectAuthorization
    ) {
        return service(
            projects,
            projectAuthorization,
            mock(JdbcTemplate.class),
            mock(SystemRoleApplicationService.class)
        );
    }

    private static AssetApplicationService service(
        BimAssetRepository projects,
        ProjectAuthorizationApplicationService projectAuthorization,
        JdbcTemplate jdbc,
        SystemRoleApplicationService systemRoles
    ) {
        return new AssetApplicationService(
            projects,
            mock(AssetPathMappingRepository.class),
            mock(AssetScanTaskRepository.class),
            mock(AssetScanCandidateRepository.class),
            mock(AssetDisciplineRepository.class),
            mock(AssetImportJobRepository.class),
            mock(AssetImportRowRepository.class),
            mock(NonstandardDirectoryRepository.class),
            mock(NasSourceStateRepository.class),
            mock(StorageRootRepository.class),
            mock(FileAccessTicketRepository.class),
            mock(PermissionRepository.class),
            projectAuthorization,
            jdbc,
            mock(AuditLogApplicationService.class),
            mock(SecurityPrincipalAccessor.class),
            mock(ProjectContextApplicationService.class),
            mock(EventApplicationService.class),
            mock(StorageService.class),
            mock(LogicalDirectoryRepository.class),
            mock(DynamicNasSourceBindingService.class),
            mock(Environment.class),
            mock(ApplicationEventPublisher.class),
            systemRoles
        );
    }

    private static AssetProjectResponse project(Long projectId) {
        return new AssetProjectResponse(
            projectId,
            "P-" + projectId,
            projectId.intValue(),
            null,
            String.valueOf(projectId),
            "项目 " + projectId,
            "OTHER",
            "UNKNOWN",
            "",
            "ACTIVE",
            "MANUAL",
            0,
            0L,
            null,
            "DATAHUB",
            "GENERAL",
            "READY",
            0,
            List.of(),
            null,
            false,
            false,
            false,
            List.of(),
            null,
            "INTERNAL",
            null,
            "ACTIVE",
            "ELIGIBLE",
            null,
            null,
            false,
            false,
            false
        );
    }

    private static FileAssetResponse safetyFile(ContentSafety safety) {
        return new FileAssetResponse(91L, "synthetic-asset", 503L, "3", "fixture project", "report.pdf", "pdf",
            "DOCUMENT", "GENERAL", "V1", 128L, "a".repeat(64), "MINIO", "minio://private-bucket/private/key",
            "/Volumes/zyzn/private-project/report.pdf", "NAS", "READY", "UNREVIEWED", "HIGH",
            java.time.Instant.parse("2026-11-02T00:00:00Z"), java.time.Instant.parse("2026-11-02T00:00:00Z"),
            List.of(), "PROJECT", "INTERNAL", null, "ACTIVE", "ELIGIBLE", safety);
    }
}
