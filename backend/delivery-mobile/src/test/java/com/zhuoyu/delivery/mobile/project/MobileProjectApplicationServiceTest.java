package com.zhuoyu.delivery.mobile.project;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.project.domain.AccessibleProject;
import com.zhuoyu.delivery.core.rbac.application.PermissionApplicationService;
import com.zhuoyu.delivery.mobile.auth.MobileSessionService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

class MobileProjectApplicationServiceTest {

    @Test
    void aggregatesMultipleProjectRolesWithoutDuplicatingTheProject() {
        ProjectAccessApplicationService projects = mock(ProjectAccessApplicationService.class);
        PermissionApplicationService permissions = mock(PermissionApplicationService.class);
        when(projects.listAccessibleProjects(42L)).thenReturn(List.of(
            project(7L, "PROJECT_VIEWER"),
            project(7L, "DELIVERY_ENGINEER")
        ));
        when(permissions.listPermissionCodes(42L, 7L)).thenReturn(List.of("DATA_STEWARD_FILE_READ"));
        var service = new MobileProjectApplicationService(
            projects,
            permissions,
            mock(MobileSessionService.class),
            Clock.fixed(Instant.parse("2026-07-20T05:00:00Z"), ZoneOffset.UTC)
        );

        var result = service.list(42L);

        assertThat(result).singleElement().satisfies(item -> {
            assertThat(item.projectId()).isEqualTo(7L);
            assertThat(item.roleCodes()).containsExactly("PROJECT_VIEWER", "DELIVERY_ENGINEER");
            assertThat(item.permissions()).containsExactly("DATA_STEWARD_FILE_READ");
        });
    }

    private AccessibleProject project(Long id, String roleCode) {
        return new AccessibleProject(id, "P-7", "项目七", "BUILDING", "ACTIVE", null, roleCode, roleCode);
    }
}
