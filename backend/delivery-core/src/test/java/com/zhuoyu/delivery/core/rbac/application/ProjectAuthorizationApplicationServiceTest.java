package com.zhuoyu.delivery.core.rbac.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.rbac.domain.ScopedPermissionGrant;
import com.zhuoyu.delivery.core.rbac.repository.PermissionRepository;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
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
        lenient().when(repository.findActiveUserAuthVersion(org.mockito.ArgumentMatchers.anyLong()))
            .thenReturn(Optional.of(1L));
        lenient().when(repository.isActiveProject(org.mockito.ArgumentMatchers.anyLong()))
            .thenReturn(true);
    }

    @Test
    void inactiveAccountIsRejectedBeforeRolesOrProjectPermissionsAreRead() {
        when(repository.findActiveUserAuthVersion(8L)).thenReturn(Optional.empty());

        AuthorizationDecision decision = service.authorize(
            8L,
            503L,
            "DATA_STEWARD_FILE_READ",
            "PROJECT"
        );

        assertThat(decision.allowed()).isFalse();
        assertThat(decision.reasonCode()).isEqualTo("CORE_ACCOUNT_INACTIVE");
        assertThat(decision.authVersion()).isZero();
        verifyNoInteractions(systemRoles);
    }

    @Test
    void ordinaryProjectRoleDecisionCarriesAuthorizationVersionScopeAndSource() {
        when(repository.findActiveUserAuthVersion(8L)).thenReturn(Optional.of(7L));
        when(repository.isActiveProject(503L)).thenReturn(true);
        when(systemRoles.isSuperAdmin(8L)).thenReturn(false);
        when(systemRoles.isCompanyManagement(8L)).thenReturn(false);
        when(repository.findEffectiveByUserAndProject(8L, 503L)).thenReturn(List.of(
            new ScopedPermissionGrant(
                "DATA_STEWARD_FILE_READ",
                "文件查看",
                List.of("SELF", "DISCIPLINE")
            )
        ));

        AuthorizationDecision decision = service.authorize(
            8L,
            503L,
            "DATA_STEWARD_FILE_READ",
            "SELF"
        );

        assertThat(decision.allowed()).isTrue();
        assertThat(decision.authVersion()).isEqualTo(7L);
        assertThat(decision.effectiveDataScopes()).containsExactlyInAnyOrder("SELF", "DISCIPLINE");
        assertThat(decision.sourceSummary()).containsExactly("PROJECT_ROLE");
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
        when(repository.isActiveProject(999L)).thenReturn(false);

        assertThat(service.isAllowed(
            1L,
            999L,
            "DATA_STEWARD_FILE_MANAGE",
            "PROJECT"
        )).isFalse();
    }

    @Test
    void companyManagementReceivesCatalogPermissionsExceptPersonalDenials() {
        when(systemRoles.isSuperAdmin(7L)).thenReturn(false);
        when(systemRoles.isCompanyManagement(7L)).thenReturn(true);
        when(repository.isActiveProject(503L)).thenReturn(true);
        when(repository.findAllEffective()).thenReturn(List.of(
            new ScopedPermissionGrant("DATA_STEWARD_FILE_READ", "文件查看", List.of("PROJECT")),
            new ScopedPermissionGrant("DATA_STEWARD_FILE_MANAGE", "文件管理", List.of("PROJECT"))
        ));
        when(repository.findDeniedPermissionCodes(7L, 503L))
            .thenReturn(Set.of("DATA_STEWARD_FILE_MANAGE"));

        assertThat(service.listEffectivePermissions(7L, 503L))
            .extracting(ScopedPermissionGrant::code)
            .containsExactly("DATA_STEWARD_FILE_READ");
    }

    @Test
    void personalProjectDenialOverridesCompanyManagementAndProjectRoles() {
        when(systemRoles.isSuperAdmin(7L)).thenReturn(false);
        when(systemRoles.isCompanyManagement(7L)).thenReturn(true);
        when(repository.isActiveProject(503L)).thenReturn(true);
        when(repository.isProjectDenied(7L, 503L)).thenReturn(true);

        assertThat(service.listEffectivePermissions(7L, 503L)).isEmpty();

        verify(repository, never()).findAllEffective();
        verify(repository, never()).findEffectiveByUserAndProject(7L, 503L);
    }

    @Test
    void requireAllowedPreservesPersonalProjectDenialReason() {
        when(systemRoles.isSuperAdmin(7L)).thenReturn(false);
        when(systemRoles.isCompanyManagement(7L)).thenReturn(true);
        when(repository.isProjectDenied(7L, 503L)).thenReturn(true);

        assertThatThrownBy(() -> service.requireAllowed(
            7L,
            503L,
            "DATA_STEWARD_FILE_READ",
            "PROJECT"
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("CORE_PROJECT_ACCESS_DENIED_BY_EXCEPTION");
    }

    @Test
    void personalPermissionDenialAlsoOverridesOrdinaryProjectRoleUnion() {
        when(systemRoles.isSuperAdmin(8L)).thenReturn(false);
        when(systemRoles.isCompanyManagement(8L)).thenReturn(false);
        when(repository.findEffectiveByUserAndProject(8L, 503L)).thenReturn(List.of(
            new ScopedPermissionGrant("DATA_STEWARD_FILE_READ", "文件查看", List.of("PROJECT")),
            new ScopedPermissionGrant("DATA_STEWARD_FILE_MANAGE", "文件管理", List.of("PROJECT"))
        ));
        when(repository.findDeniedPermissionCodes(8L, 503L))
            .thenReturn(Set.of("DATA_STEWARD_FILE_MANAGE"));

        assertThat(service.listEffectivePermissions(8L, 503L))
            .extracting(ScopedPermissionGrant::code)
            .containsExactly("DATA_STEWARD_FILE_READ");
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

    @Test
    void batchAuthorizationReturnsOnlyProjectsWhoseEffectiveScopeAllowsTheRequest() {
        when(systemRoles.isSuperAdmin(8L)).thenReturn(false);
        when(repository.findEffectiveScopesByUserAndProjects(
            8L,
            List.of(503L, 504L, 505L),
            "COLLAB:ENTER:PROJECT"
        )).thenReturn(Map.of(
            503L, List.of("PROJECT"),
            504L, List.of("SELF")
        ));

        assertThat(service.listAllowedProjectIds(
            8L,
            List.of(503L, 504L, 505L),
            "COLLAB:ENTER:PROJECT",
            "PROJECT"
        )).containsExactly(503L);
    }

    @Test
    void superAdminBatchAuthorizationAllowsOnlyActiveCandidateProjectsWithoutRoleAssignments() {
        when(systemRoles.isSuperAdmin(1L)).thenReturn(true);
        when(repository.existsActivePermission("COLLAB:ENTER:PROJECT")).thenReturn(true);
        when(repository.findActiveProjectIds(List.of(503L, 504L, 505L)))
            .thenReturn(List.of(503L, 505L));

        assertThat(service.listAllowedProjectIds(
            1L,
            List.of(503L, 504L, 505L),
            "COLLAB:ENTER:PROJECT",
            "PROJECT"
        )).containsExactly(503L, 505L);

        verify(repository, never()).findEffectiveScopesByUserAndProjects(
            1L,
            List.of(503L, 504L, 505L),
            "COLLAB:ENTER:PROJECT"
        );
    }

    @Test
    void companyManagementBatchAuthorizationIncludesFutureProjectsExceptPersonalDenials() {
        when(systemRoles.isSuperAdmin(7L)).thenReturn(false);
        when(systemRoles.isCompanyManagement(7L)).thenReturn(true);
        when(repository.findDeniedProjectIds(
            7L,
            List.of(503L, 504L, 505L),
            "COLLAB:ENTER:PROJECT"
        )).thenReturn(Set.of(504L));
        when(repository.existsActivePermission("COLLAB:ENTER:PROJECT")).thenReturn(true);
        when(repository.findActiveProjectIds(List.of(503L, 504L, 505L)))
            .thenReturn(List.of(503L, 504L, 505L));

        assertThat(service.listAllowedProjectIds(
            7L,
            List.of(503L, 504L, 505L),
            "COLLAB:ENTER:PROJECT",
            "PROJECT"
        )).containsExactly(503L, 505L);

        verify(repository, never()).findEffectiveScopesByUserAndProjects(
            7L,
            List.of(503L, 504L, 505L),
            "COLLAB:ENTER:PROJECT"
        );
    }

    @Test
    void batchAuthorizationRejectsUnsupportedScopeBeforeAnyAuthorizationQuery() {
        assertThat(service.listAllowedProjectIds(
            8L,
            List.of(503L),
            "COLLAB:ENTER:PROJECT",
            "TENANT"
        )).isEmpty();

        verifyNoInteractions(systemRoles, repository);
    }

    @Test
    void superAdminBatchAuthorizationRejectsPermissionOutsideTheActiveCatalog() {
        when(systemRoles.isSuperAdmin(1L)).thenReturn(true);
        when(repository.existsActivePermission("UNKNOWN:ACTION:PROJECT")).thenReturn(false);

        assertThat(service.listAllowedProjectIds(
            1L,
            List.of(503L),
            "UNKNOWN:ACTION:PROJECT",
            "PROJECT"
        )).isEmpty();

        verify(repository, never()).findActiveProjectIds(List.of(503L));
    }

    @Test
    void emptyUserBatchReturnsEmptyWithoutAuthorizationQueries() {
        assertThat(service.listAllowedUserIds(
            503L,
            List.of(),
            "CHAT:VIEW:PROJECT",
            "PROJECT"
        )).isEmpty();

        verifyNoInteractions(systemRoles, repository);
    }

    @Test
    void userBatchAuthorizationUsesOneProjectPermissionQuery() {
        when(repository.findAllowedUserIdsForProject(
            503L,
            List.of(8L, 9L),
            "CHAT:VIEW:PROJECT",
            "PROJECT"
        )).thenReturn(List.of(9L));

        assertThat(service.listAllowedUserIds(
            503L,
            List.of(8L, 9L),
            " chat:view:project ",
            " project "
        )).containsExactly(9L);

        verify(repository).findAllowedUserIdsForProject(
            503L,
            List.of(8L, 9L),
            "CHAT:VIEW:PROJECT",
            "PROJECT"
        );
        verifyNoInteractions(systemRoles);
    }

    @Test
    void userBatchAuthorizationRejectsMissingProjectBeforeAnyQuery() {
        assertThat(service.listAllowedUserIds(
            null,
            List.of(8L),
            "CHAT:VIEW:PROJECT",
            "PROJECT"
        )).isEmpty();

        verifyNoInteractions(systemRoles, repository);
    }

    @Test
    void userBatchAuthorizationRejectsNonPositiveProjectBeforeAnyQuery() {
        assertThat(service.listAllowedUserIds(
            0L,
            List.of(8L),
            "CHAT:VIEW:PROJECT",
            "PROJECT"
        )).isEmpty();

        verifyNoInteractions(systemRoles, repository);
    }

    @Test
    void userBatchAuthorizationDeduplicatesInputAndPreservesRequestedOrder() {
        when(repository.findAllowedUserIdsForProject(
            503L,
            List.of(9L, 8L),
            "CHAT:VIEW:PROJECT",
            "PROJECT"
        )).thenReturn(List.of(8L, 9L, 8L));

        assertThat(service.listAllowedUserIds(
            503L,
            Arrays.asList(9L, null, 8L, 9L),
            "CHAT:VIEW:PROJECT",
            "PROJECT"
        )).containsExactly(9L, 8L);
    }

    @Test
    void userBatchAuthorizationResultCannotBeModified() {
        when(repository.findAllowedUserIdsForProject(
            503L,
            List.of(8L),
            "CHAT:VIEW:PROJECT",
            "PROJECT"
        )).thenReturn(List.of(8L));
        Set<Long> allowed = service.listAllowedUserIds(
            503L,
            List.of(8L),
            "CHAT:VIEW:PROJECT",
            "PROJECT"
        );

        assertThatThrownBy(() -> allowed.add(9L))
            .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void userBatchAuthorizationRejectsUnsupportedScopeBeforeAnyQuery() {
        assertThat(service.listAllowedUserIds(
            503L,
            List.of(8L),
            "CHAT:VIEW:PROJECT",
            "TENANT"
        )).isEmpty();

        verifyNoInteractions(systemRoles, repository);
    }
}
