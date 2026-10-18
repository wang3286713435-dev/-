package com.zhuoyu.delivery.core.user.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.auth.application.UnifiedSessionRevocationService;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.project.domain.AccessibleProject;
import com.zhuoyu.delivery.core.project.dto.ProjectSummaryResponse;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.core.rbac.domain.ScopedPermissionGrant;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.dto.UserProfileUpdateRequest;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

@ExtendWith(MockitoExtension.class)
class CurrentUserApplicationServiceTest {

    @Mock
    private UserAccountRepository users;
    @Mock
    private ProjectAccessApplicationService projects;
    @Mock
    private AuthorizationGateway authorization;
    @Mock
    private PasswordEncoder passwordEncoder;
    @Mock
    private AuditLogApplicationService audit;
    @Mock
    private SystemRoleApplicationService systemRoles;
    @Mock
    private UnifiedSessionRevocationService sessionRevocations;

    private CurrentUserApplicationService service;

    @BeforeEach
    void setUp() {
        service = new CurrentUserApplicationService(
            users,
            projects,
            authorization,
            passwordEncoder,
            audit,
            systemRoles,
            sessionRevocations
        );
    }

    @Test
    void companyManagementReceivesTheManagementCenterWithoutSuperAdminImpersonation() {
        var user = new UserAccount(
            9L,
            "manager",
            "{noop}password",
            "管理层",
            "ACTIVE",
            "13800138000",
            "管理部",
            Instant.parse("2026-08-01T00:00:00Z")
        );
        var project = new AccessibleProject(
            501L,
            "P501",
            "项目 501",
            "建筑",
            "ACTIVE",
            null,
            "COMPANY_MANAGEMENT",
            "公司管理层系统授权"
        );
        var projectResponse = new ProjectSummaryResponse(
            501L,
            "P501",
            "项目 501",
            "建筑",
            "ACTIVE",
            null,
            "COMPANY_MANAGEMENT",
            "公司管理层系统授权"
        );
        when(users.findById(9L)).thenReturn(Optional.of(user));
        when(projects.listAccessibleProjects(9L)).thenReturn(List.of(project));
        when(projects.toResponse(project)).thenReturn(projectResponse);
        when(systemRoles.listSystemRoleCodes(9L)).thenReturn(List.of("COMPANY_MANAGEMENT"));
        when(authorization.listEffectivePermissions(9L, 501L)).thenReturn(List.of(
            new ScopedPermissionGrant("WORKCENTER_HOME_VIEW", "首页", List.of("PROJECT")),
            new ScopedPermissionGrant("CORE_USER_MANAGE", "员工管理", List.of("PROJECT")),
            new ScopedPermissionGrant("CORE_PROJECT_ROLE_MANAGE", "项目角色管理", List.of("PROJECT"))
        ));

        var current = service.getCurrentUser(9L, 501L);

        assertThat(current.systemRoleCodes()).containsExactly("COMPANY_MANAGEMENT");
        assertThat(current.permissions())
            .contains("CORE_USER_MANAGE", "CORE_PROJECT_ROLE_MANAGE");
        assertThat(current.menus())
            .anySatisfy(menu -> assertThat(menu.key()).isEqualTo("admin"));
    }

    @Test
    void selfServiceProfileUpdatePreservesTheAuthoritativeDepartment() {
        var user = new UserAccount(
            9L,
            "employee",
            "{noop}password",
            "原姓名",
            "ACTIVE",
            "13800138000",
            "权威项目部",
            Instant.parse("2026-08-01T00:00:00Z")
        );
        when(users.findById(9L)).thenReturn(Optional.of(user));
        when(projects.listAccessibleProjects(9L)).thenReturn(List.of());
        when(systemRoles.listSystemRoleCodes(9L)).thenReturn(List.of());

        service.updateProfile(
            9L,
            null,
            new UserProfileUpdateRequest("新姓名", "自行填写的管理部")
        );

        verify(users).updateProfile(9L, "新姓名", "权威项目部");
    }
}
