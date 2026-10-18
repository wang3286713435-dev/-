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
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class AssetApplicationServiceProjectCapabilityTest {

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
}
