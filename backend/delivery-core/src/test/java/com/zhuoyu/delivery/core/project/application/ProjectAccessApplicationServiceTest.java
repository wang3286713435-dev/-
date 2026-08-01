package com.zhuoyu.delivery.core.project.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.project.domain.AccessibleProject;
import com.zhuoyu.delivery.core.project.repository.ProjectAccessRepository;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ProjectAccessApplicationServiceTest {

    @Mock
    private ProjectAccessRepository repository;
    @Mock
    private AuthorizationGateway authorization;
    @Mock
    private SystemRoleApplicationService systemRoles;

    private ProjectAccessApplicationService service;

    @BeforeEach
    void setUp() {
        service = new ProjectAccessApplicationService(repository, authorization, systemRoles);
    }

    @Test
    void companyManagementSeesEveryAllowedActiveProjectWithoutMaterializedGrantRows() {
        var projectA = project(501L, "P501");
        var projectB = project(502L, "P502");
        when(systemRoles.isSuperAdmin(9L)).thenReturn(false);
        when(systemRoles.isCompanyManagement(9L)).thenReturn(true);
        when(repository.findAllActiveProjects()).thenReturn(List.of(projectA, projectB));
        when(authorization.listAllowedProjectIds(
            9L,
            List.of(501L, 502L),
            "CORE_PROJECT_SWITCH",
            "PROJECT"
        )).thenReturn(Set.of(501L));

        assertThat(service.listAccessibleProjects(9L))
            .singleElement()
            .satisfies(project -> {
                assertThat(project.id()).isEqualTo(501L);
                assertThat(project.roleCode()).isEqualTo("COMPANY_MANAGEMENT");
                assertThat(project.roleName()).isEqualTo("公司管理层系统授权");
            });
    }

    @Test
    void ordinaryEmployeeKeepsManualProjectRoleProjection() {
        var assigned = new AccessibleProject(
            503L,
            "P503",
            "项目 503",
            "建筑",
            "ACTIVE",
            null,
            "BIM_LEAD",
            "BIM 负责人"
        );
        when(systemRoles.isSuperAdmin(8L)).thenReturn(false);
        when(systemRoles.isCompanyManagement(8L)).thenReturn(false);
        when(repository.findAccessibleProjects(8L)).thenReturn(List.of(assigned));
        when(authorization.listAllowedProjectIds(
            8L,
            List.of(503L),
            "CORE_PROJECT_SWITCH",
            "PROJECT"
        )).thenReturn(Set.of(503L));

        assertThat(service.listAccessibleProjects(8L)).containsExactly(assigned);
    }

    private static AccessibleProject project(Long id, String code) {
        return new AccessibleProject(
            id,
            code,
            "项目 " + id,
            "建筑",
            "ACTIVE",
            null,
            null,
            null
        );
    }
}
