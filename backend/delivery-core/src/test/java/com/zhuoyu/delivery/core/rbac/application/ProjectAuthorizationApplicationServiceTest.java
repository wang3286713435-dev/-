package com.zhuoyu.delivery.core.rbac.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.rbac.domain.ScopedPermissionGrant;
import com.zhuoyu.delivery.core.rbac.repository.PermissionRepository;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ProjectAuthorizationApplicationServiceTest {

    @Mock
    private PermissionRepository repository;
    @Mock
    private SystemRoleApplicationService systemRoles;

    private ProjectAuthorizationApplicationService service;

    @BeforeEach
    void setUp() {
        service = new ProjectAuthorizationApplicationService(repository, systemRoles);
    }

    @Test
    void permissionsFromMultipleRolesAreReturnedOnceWithEveryScope() {
        when(systemRoles.isSuperAdmin(8L)).thenReturn(false);
        when(repository.findEffectiveByUserAndProject(8L, 503L)).thenReturn(List.of(
            new ScopedPermissionGrant("DATA_STEWARD_FILE_READ", "文件查看", List.of("PROJECT")),
            new ScopedPermissionGrant(
                "DATA_STEWARD_FILE_MANAGE",
                "文件管理",
                List.of("SELF", "DISCIPLINE")
            )
        ));

        var effective = service.listEffectivePermissions(8L, 503L);

        assertThat(effective).hasSize(2);
        assertThat(effective.get(1).dataScopes()).containsExactly("SELF", "DISCIPLINE");
    }

    @Test
    void projectScopeSatisfiesEveryRequestedDataScope() {
        when(systemRoles.isSuperAdmin(8L)).thenReturn(false);
        when(repository.findEffectiveByUserAndProject(8L, 503L)).thenReturn(List.of(
            new ScopedPermissionGrant("DATA_STEWARD_FILE_MANAGE", "文件管理", List.of("PROJECT"))
        ));

        assertThat(service.isAllowed(
            8L,
            503L,
            "DATA_STEWARD_FILE_MANAGE",
            "DISCIPLINE"
        )).isTrue();
    }

    @Test
    void unitScopeCannotEscalateToDiscipline() {
        when(systemRoles.isSuperAdmin(8L)).thenReturn(false);
        when(repository.findEffectiveByUserAndProject(8L, 503L)).thenReturn(List.of(
            new ScopedPermissionGrant("DATA_STEWARD_FILE_MANAGE", "文件管理", List.of("UNIT"))
        ));

        assertThat(service.isAllowed(
            8L,
            503L,
            "DATA_STEWARD_FILE_MANAGE",
            "DISCIPLINE"
        )).isFalse();
    }

    @Test
    void superAdminReceivesCatalogPermissionsAtProjectScope() {
        when(systemRoles.isSuperAdmin(1L)).thenReturn(true);
        when(repository.isActiveProject(503L)).thenReturn(true);
        when(repository.findAllEffective()).thenReturn(List.of(
            new ScopedPermissionGrant("DATA_STEWARD_FILE_MANAGE", "文件管理", List.of("PROJECT"))
        ));

        assertThat(service.isAllowed(
            1L,
            503L,
            "DATA_STEWARD_FILE_MANAGE",
            "PROJECT"
        )).isTrue();
    }

    @Test
    void superAdminDoesNotBypassInactiveProjectBoundary() {
        when(systemRoles.isSuperAdmin(1L)).thenReturn(true);
        when(repository.isActiveProject(999L)).thenReturn(false);

        assertThat(service.isAllowed(
            1L,
            999L,
            "DATA_STEWARD_FILE_MANAGE",
            "PROJECT"
        )).isFalse();
    }

    @Test
    void missingPermissionFailsClosedWithStableCode() {
        when(systemRoles.isSuperAdmin(8L)).thenReturn(false);
        when(repository.findEffectiveByUserAndProject(8L, 503L)).thenReturn(List.of());

        assertThatThrownBy(() -> service.requireAllowed(
            8L,
            503L,
            "DATA_STEWARD_FILE_MANAGE",
            "SELF"
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("CORE_PROJECT_PERMISSION_FORBIDDEN");
    }
}
