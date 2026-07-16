package com.zhuoyu.delivery.collaboration.membership.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.audit.ProjectAuditService;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectRole;
import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.SystemRoleCode;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectMembershipRepository;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectRoleRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.List;
import java.util.Optional;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ProjectTeamManagementServiceTest {

    @Mock
    private ProjectMembershipRepository membershipRepository;

    @Mock
    private ProjectRoleRepository roleRepository;

    @Mock
    private ProjectAuditService audit;

    @Test
    void managerCannotModifyTeamOutsideTheirCurrentProjectMembership() {
        when(membershipRepository.findActiveByProjectAndUser(504L, 7L)).thenReturn(Optional.empty());
        var service = new ProjectTeamManagementService(membershipRepository, roleRepository, audit);

        assertThatThrownBy(() -> service.replaceMemberRoles(7L, 504L, 88L, List.of(42L)))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode()).isEqualTo("COLLAB_PROJECT_MANAGER_REQUIRED")
            );
        verifyNoInteractions(roleRepository);
    }

    @Test
    void activeParticipantCannotManageProjectRoles() {
        ProjectMembership participant = ProjectMembership.activeInternal(61L, 503L, 8L, 7L);
        when(membershipRepository.findActiveByProjectAndUser(503L, 8L)).thenReturn(Optional.of(participant));
        when(roleRepository.memberHasRole(503L, 61L, SystemRoleCode.PROJECT_OWNER.code())).thenReturn(false);
        var service = new ProjectTeamManagementService(membershipRepository, roleRepository, audit);

        assertThatThrownBy(() -> service.replaceMemberRoles(8L, 503L, 88L, List.of(42L)))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode()).isEqualTo("COLLAB_PROJECT_MANAGER_REQUIRED")
            );
        verify(roleRepository).memberHasRole(503L, 61L, SystemRoleCode.PROJECT_OWNER.code());
    }

    @Test
    void validRoleReplacementIsProjectScopedAndIncrementsMemberAuthorizationVersion() {
        ProjectMembership manager = ProjectMembership.activeInternal(61L, 503L, 7L, 7L);
        ProjectMembership target = ProjectMembership.activeInternal(62L, 503L, 8L, 7L);
        ProjectRole participantRole = ProjectRole.system(42L, 503L, SystemRoleCode.PARTICIPANT);
        var requestedPermission = new ProjectPermission("PLAN", "VIEW", DataScope.SELF);
        when(membershipRepository.findActiveByProjectAndUser(503L, 7L)).thenReturn(Optional.of(manager));
        when(roleRepository.memberHasRole(503L, 61L, SystemRoleCode.PROJECT_OWNER.code())).thenReturn(true);
        when(membershipRepository.findByProjectAndId(503L, 62L)).thenReturn(Optional.of(target));
        when(roleRepository.findActiveByIds(503L, List.of(42L))).thenReturn(List.of(participantRole));
        when(roleRepository.findEffectivePermissions(503L, 61L)).thenReturn(List.of(
            new ProjectPermission("PLAN", "VIEW", DataScope.PROJECT)
        ));
        when(roleRepository.findPermissionsForRoles(503L, List.of(42L))).thenReturn(List.of(requestedPermission));
        when(membershipRepository.incrementAuthVersion(503L, 62L)).thenReturn(true);
        var service = new ProjectTeamManagementService(membershipRepository, roleRepository, audit);

        service.replaceMemberRoles(7L, 503L, 62L, List.of(42L));

        verify(roleRepository).replaceAssignments(503L, 62L, List.of(42L), 7L);
        verify(membershipRepository).incrementAuthVersion(503L, 62L);
        verify(audit).record(
            503L,
            7L,
            ProjectAuditService.Action.MEMBER_ROLES_REPLACE,
            ProjectAuditService.Target.PROJECT_MEMBER,
            62L
        );
    }

    @Test
    void soleProjectOwnerCannotRemoveOwnOwnerRole() {
        ProjectMembership manager = ProjectMembership.activeInternal(61L, 503L, 7L, 7L);
        ProjectRole participantRole = ProjectRole.system(42L, 503L, SystemRoleCode.PARTICIPANT);
        when(membershipRepository.findActiveByProjectAndUser(503L, 7L)).thenReturn(Optional.of(manager));
        when(roleRepository.memberHasRole(503L, 61L, SystemRoleCode.PROJECT_OWNER.code())).thenReturn(true);
        when(membershipRepository.findByProjectAndId(503L, 61L)).thenReturn(Optional.of(manager));
        when(roleRepository.findActiveByIds(503L, List.of(42L))).thenReturn(List.of(participantRole));
        when(membershipRepository.isLastActiveProjectOwnerForUpdate(503L, 61L)).thenReturn(true);
        var service = new ProjectTeamManagementService(membershipRepository, roleRepository, audit);

        assertThatThrownBy(() -> service.replaceMemberRoles(7L, 503L, 61L, List.of(42L)))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode()).isEqualTo("COLLAB_LAST_PROJECT_OWNER_REQUIRED")
            );
        verify(roleRepository, never()).replaceAssignments(503L, 61L, List.of(42L), 7L);
        verify(membershipRepository, never()).incrementAuthVersion(503L, 61L);
        verifyNoInteractions(audit);
    }

    @Test
    void twoProjectOwnersAllowOneOwnerRoleRemoval() {
        ProjectMembership manager = ProjectMembership.activeInternal(61L, 503L, 7L, 7L);
        ProjectMembership targetOwner = ProjectMembership.activeInternal(62L, 503L, 8L, 7L);
        ProjectRole participantRole = ProjectRole.system(42L, 503L, SystemRoleCode.PARTICIPANT);
        var requestedPermission = new ProjectPermission("PLAN", "VIEW", DataScope.SELF);
        when(membershipRepository.findActiveByProjectAndUser(503L, 7L)).thenReturn(Optional.of(manager));
        when(roleRepository.memberHasRole(503L, 61L, SystemRoleCode.PROJECT_OWNER.code())).thenReturn(true);
        when(membershipRepository.findByProjectAndId(503L, 62L)).thenReturn(Optional.of(targetOwner));
        when(roleRepository.findActiveByIds(503L, List.of(42L))).thenReturn(List.of(participantRole));
        when(membershipRepository.isLastActiveProjectOwnerForUpdate(503L, 62L)).thenReturn(false);
        when(roleRepository.findEffectivePermissions(503L, 61L)).thenReturn(List.of(
            new ProjectPermission("PLAN", "VIEW", DataScope.PROJECT)
        ));
        when(roleRepository.findPermissionsForRoles(503L, List.of(42L))).thenReturn(List.of(requestedPermission));
        when(membershipRepository.incrementAuthVersion(503L, 62L)).thenReturn(true);
        var service = new ProjectTeamManagementService(membershipRepository, roleRepository, audit);

        service.replaceMemberRoles(7L, 503L, 62L, List.of(42L));

        verify(membershipRepository).isLastActiveProjectOwnerForUpdate(503L, 62L);
        verify(roleRepository).replaceAssignments(503L, 62L, List.of(42L), 7L);
        verify(membershipRepository).incrementAuthVersion(503L, 62L);
    }

    @Test
    void managerCannotGrantRolePermissionBeyondTheirOwnEffectivePermissions() {
        ProjectMembership manager = ProjectMembership.activeInternal(61L, 503L, 7L, 7L);
        ProjectMembership target = ProjectMembership.activeInternal(62L, 503L, 8L, 7L);
        ProjectRole customRole = new ProjectRole(
            99L,
            503L,
            "COMMERCIAL_READER",
            "经营摘要查看",
            null,
            ProjectRole.Type.CUSTOM,
            ProjectRole.Status.ACTIVE
        );
        when(membershipRepository.findActiveByProjectAndUser(503L, 7L)).thenReturn(Optional.of(manager));
        when(roleRepository.memberHasRole(503L, 61L, SystemRoleCode.PROJECT_OWNER.code())).thenReturn(true);
        when(membershipRepository.findByProjectAndId(503L, 62L)).thenReturn(Optional.of(target));
        when(roleRepository.findActiveByIds(503L, List.of(99L))).thenReturn(List.of(customRole));
        when(roleRepository.findEffectivePermissions(503L, 61L)).thenReturn(List.of(
            new ProjectPermission("TEAM", "MANAGE", DataScope.PROJECT)
        ));
        when(roleRepository.findPermissionsForRoles(503L, List.of(99L))).thenReturn(List.of(
            new ProjectPermission("BUSINESS", "VIEW", DataScope.PROJECT)
        ));
        var service = new ProjectTeamManagementService(membershipRepository, roleRepository, audit);

        assertThatThrownBy(() -> service.replaceMemberRoles(7L, 503L, 62L, List.of(99L)))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode()).isEqualTo("COLLAB_PERMISSION_ESCALATION_FORBIDDEN")
            );
        verify(roleRepository, never()).replaceAssignments(503L, 62L, List.of(99L), 7L);
        verify(membershipRepository, never()).incrementAuthVersion(503L, 62L);
    }

    @Test
    void externalMemberCannotReceiveProjectOwnerRole() {
        ProjectMembership manager = ProjectMembership.activeInternal(61L, 503L, 7L, 7L);
        ProjectMembership external = new ProjectMembership(
            62L,
            503L,
            18L,
            null,
            ProjectMembership.MemberType.EXTERNAL,
            ProjectMembership.Status.ACTIVE,
            1L,
            7L,
            Instant.parse("2026-07-13T12:00:00Z")
        );
        ProjectRole ownerRole = ProjectRole.system(41L, 503L, SystemRoleCode.PROJECT_OWNER);
        when(membershipRepository.findActiveByProjectAndUser(503L, 7L)).thenReturn(Optional.of(manager));
        when(roleRepository.memberHasRole(503L, 61L, SystemRoleCode.PROJECT_OWNER.code())).thenReturn(true);
        when(membershipRepository.findByProjectAndId(503L, 62L)).thenReturn(Optional.of(external));
        when(roleRepository.findActiveByIds(503L, List.of(41L))).thenReturn(List.of(ownerRole));
        var service = new ProjectTeamManagementService(membershipRepository, roleRepository, audit);

        assertThatThrownBy(() -> service.replaceMemberRoles(7L, 503L, 62L, List.of(41L)))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode()).isEqualTo("COLLAB_EXTERNAL_OWNER_FORBIDDEN")
            );
        verify(roleRepository, never()).replaceAssignments(503L, 62L, List.of(41L), 7L);
        verify(membershipRepository, never()).incrementAuthVersion(503L, 62L);
    }

    @Test
    void externalMemberCannotReceiveCustomRoleWithTeamManagementPermission() {
        ProjectMembership manager = ProjectMembership.activeInternal(61L, 503L, 7L, 7L);
        ProjectMembership external = new ProjectMembership(
            62L,
            503L,
            18L,
            null,
            ProjectMembership.MemberType.EXTERNAL,
            ProjectMembership.Status.ACTIVE,
            1L,
            7L,
            Instant.parse("2026-07-13T12:00:00Z")
        );
        ProjectRole customManager = new ProjectRole(
            99L,
            503L,
            "CUSTOM_MANAGER",
            "自定义管理者",
            null,
            ProjectRole.Type.CUSTOM,
            ProjectRole.Status.ACTIVE
        );
        var teamManage = new ProjectPermission("TEAM", "MANAGE", DataScope.PROJECT);
        when(membershipRepository.findActiveByProjectAndUser(503L, 7L)).thenReturn(Optional.of(manager));
        when(roleRepository.memberHasRole(503L, 61L, SystemRoleCode.PROJECT_OWNER.code())).thenReturn(true);
        when(membershipRepository.findByProjectAndId(503L, 62L)).thenReturn(Optional.of(external));
        when(roleRepository.findActiveByIds(503L, List.of(99L))).thenReturn(List.of(customManager));
        when(roleRepository.findEffectivePermissions(503L, 61L)).thenReturn(List.of(teamManage));
        when(roleRepository.findPermissionsForRoles(503L, List.of(99L))).thenReturn(List.of(teamManage));
        var service = new ProjectTeamManagementService(membershipRepository, roleRepository, audit);

        assertThatThrownBy(() -> service.replaceMemberRoles(7L, 503L, 62L, List.of(99L)))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode()).isEqualTo("COLLAB_EXTERNAL_MANAGER_PERMISSION_FORBIDDEN")
            );
        verify(roleRepository, never()).replaceAssignments(503L, 62L, List.of(99L), 7L);
        verify(membershipRepository, never()).incrementAuthVersion(503L, 62L);
    }

    @Test
    void externalMemberCannotReceiveRoleWithUnitDisciplineOrProjectDataScope() {
        ProjectMembership manager = ProjectMembership.activeInternal(61L, 503L, 7L, 7L);
        ProjectMembership external = new ProjectMembership(
            62L,
            503L,
            18L,
            null,
            ProjectMembership.MemberType.EXTERNAL,
            ProjectMembership.Status.ACTIVE,
            1L,
            7L,
            Instant.parse("2026-07-13T12:00:00Z")
        );
        ProjectRole disciplineReader = new ProjectRole(
            99L,
            503L,
            "DISCIPLINE_READER",
            "专业查看人",
            null,
            ProjectRole.Type.CUSTOM,
            ProjectRole.Status.ACTIVE
        );
        var disciplineScope = new ProjectPermission("PLAN", "VIEW", DataScope.DISCIPLINE);
        when(membershipRepository.findActiveByProjectAndUser(503L, 7L)).thenReturn(Optional.of(manager));
        when(roleRepository.memberHasRole(503L, 61L, SystemRoleCode.PROJECT_OWNER.code())).thenReturn(true);
        when(membershipRepository.findByProjectAndId(503L, 62L)).thenReturn(Optional.of(external));
        when(roleRepository.findActiveByIds(503L, List.of(99L))).thenReturn(List.of(disciplineReader));
        when(roleRepository.findEffectivePermissions(503L, 61L)).thenReturn(List.of(
            new ProjectPermission("PLAN", "VIEW", DataScope.PROJECT)
        ));
        when(roleRepository.findPermissionsForRoles(503L, List.of(99L))).thenReturn(List.of(disciplineScope));
        var service = new ProjectTeamManagementService(membershipRepository, roleRepository, audit);

        assertThatThrownBy(() -> service.replaceMemberRoles(7L, 503L, 62L, List.of(99L)))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode()).isEqualTo("COLLAB_EXTERNAL_DATA_SCOPE_FORBIDDEN")
            );
        verify(roleRepository, never()).replaceAssignments(503L, 62L, List.of(99L), 7L);
        verify(membershipRepository, never()).incrementAuthVersion(503L, 62L);
    }

    @Test
    void externalMemberCanReceiveOnlySelfAndExplicitlySharedDataScopes() {
        ProjectMembership manager = ProjectMembership.activeInternal(61L, 503L, 7L, 7L);
        ProjectMembership external = new ProjectMembership(
            62L,
            503L,
            18L,
            null,
            ProjectMembership.MemberType.EXTERNAL,
            ProjectMembership.Status.ACTIVE,
            1L,
            7L,
            Instant.parse("2026-07-13T12:00:00Z")
        );
        ProjectRole externalReader = new ProjectRole(
            99L,
            503L,
            "EXTERNAL_READER",
            "外部查看人",
            null,
            ProjectRole.Type.CUSTOM,
            ProjectRole.Status.ACTIVE
        );
        var requested = List.of(
            new ProjectPermission("PLAN", "VIEW", DataScope.SELF),
            new ProjectPermission("BIM", "VIEW", DataScope.SHARED)
        );
        when(membershipRepository.findActiveByProjectAndUser(503L, 7L)).thenReturn(Optional.of(manager));
        when(roleRepository.memberHasRole(503L, 61L, SystemRoleCode.PROJECT_OWNER.code())).thenReturn(true);
        when(membershipRepository.findByProjectAndId(503L, 62L)).thenReturn(Optional.of(external));
        when(roleRepository.findActiveByIds(503L, List.of(99L))).thenReturn(List.of(externalReader));
        when(roleRepository.findEffectivePermissions(503L, 61L)).thenReturn(List.of(
            new ProjectPermission("PLAN", "VIEW", DataScope.PROJECT),
            new ProjectPermission("BIM", "VIEW", DataScope.PROJECT)
        ));
        when(roleRepository.findPermissionsForRoles(503L, List.of(99L))).thenReturn(requested);
        when(membershipRepository.incrementAuthVersion(503L, 62L)).thenReturn(true);
        var service = new ProjectTeamManagementService(membershipRepository, roleRepository, audit);

        service.replaceMemberRoles(7L, 503L, 62L, List.of(99L));

        verify(roleRepository).replaceAssignments(503L, 62L, List.of(99L), 7L);
        verify(membershipRepository).incrementAuthVersion(503L, 62L);
    }

    @Test
    void managerCreatesProjectScopedCustomRoleAndWritesMinimalAudit() {
        ProjectMembership manager = ProjectMembership.activeInternal(61L, 503L, 7L, 7L);
        var permissions = List.of(new ProjectPermission("PLAN", "VIEW", DataScope.SELF));
        var created = new ProjectRole(
            99L,
            503L,
            "PLAN_READER",
            "计划查看人",
            "只看自己的计划",
            ProjectRole.Type.CUSTOM,
            ProjectRole.Status.ACTIVE
        );
        when(membershipRepository.findActiveByProjectAndUser(503L, 7L)).thenReturn(Optional.of(manager));
        when(roleRepository.memberHasRole(503L, 61L, SystemRoleCode.PROJECT_OWNER.code())).thenReturn(true);
        when(roleRepository.findEffectivePermissions(503L, 61L)).thenReturn(List.of(
            new ProjectPermission("PLAN", "VIEW", DataScope.PROJECT)
        ));
        when(roleRepository.createCustomRole(
            503L,
            "PLAN_READER",
            "计划查看人",
            "只看自己的计划",
            permissions,
            7L
        )).thenReturn(created);
        var service = new ProjectTeamManagementService(membershipRepository, roleRepository, audit);

        ProjectRole result = service.createCustomRole(
            7L,
            503L,
            " plan_reader ",
            " 计划查看人 ",
            " 只看自己的计划 ",
            permissions
        );

        assertThat(result).isEqualTo(created);
        verify(audit).record(
            503L,
            7L,
            ProjectAuditService.Action.CUSTOM_ROLE_CREATE,
            ProjectAuditService.Target.PROJECT_ROLE,
            99L
        );
    }

    @Test
    void customRoleCannotContainPermissionBeyondManagerAuthorizationCeiling() {
        ProjectMembership manager = ProjectMembership.activeInternal(61L, 503L, 7L, 7L);
        var requested = List.of(new ProjectPermission("BUSINESS", "VIEW", DataScope.PROJECT));
        when(membershipRepository.findActiveByProjectAndUser(503L, 7L)).thenReturn(Optional.of(manager));
        when(roleRepository.memberHasRole(503L, 61L, SystemRoleCode.PROJECT_OWNER.code())).thenReturn(true);
        when(roleRepository.findEffectivePermissions(503L, 61L)).thenReturn(List.of(
            new ProjectPermission("TEAM", "MANAGE", DataScope.PROJECT)
        ));
        var service = new ProjectTeamManagementService(membershipRepository, roleRepository, audit);

        assertThatThrownBy(() -> service.createCustomRole(
            7L,
            503L,
            "COMMERCIAL_READER",
            "经营摘要查看",
            null,
            requested
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("COLLAB_PERMISSION_ESCALATION_FORBIDDEN")
        );
        verify(roleRepository, never()).createCustomRole(
            503L,
            "COMMERCIAL_READER",
            "经营摘要查看",
            null,
            requested,
            7L
        );
    }

    @Test
    void managerRemovalUsesCurrentProjectAndRepositoryBumpsAuthorizationVersion() {
        ProjectMembership manager = ProjectMembership.activeInternal(61L, 503L, 7L, 7L);
        ProjectMembership target = ProjectMembership.activeInternal(62L, 503L, 8L, 7L);
        when(membershipRepository.findActiveByProjectAndUser(503L, 7L)).thenReturn(Optional.of(manager));
        when(roleRepository.memberHasRole(503L, 61L, SystemRoleCode.PROJECT_OWNER.code())).thenReturn(true);
        when(membershipRepository.findByProjectAndId(503L, 62L)).thenReturn(Optional.of(target));
        when(membershipRepository.disable(503L, 62L)).thenReturn(true);
        var service = new ProjectTeamManagementService(membershipRepository, roleRepository, audit);

        service.disableMember(7L, 503L, 62L);

        verify(membershipRepository).disable(503L, 62L);
        verify(audit).record(
            503L,
            7L,
            ProjectAuditService.Action.MEMBER_DISABLE,
            ProjectAuditService.Target.PROJECT_MEMBER,
            62L
        );
    }

    @Test
    void soleProjectOwnerCannotDisableOwnMembership() {
        ProjectMembership manager = ProjectMembership.activeInternal(61L, 503L, 7L, 7L);
        when(membershipRepository.findActiveByProjectAndUser(503L, 7L)).thenReturn(Optional.of(manager));
        when(roleRepository.memberHasRole(503L, 61L, SystemRoleCode.PROJECT_OWNER.code())).thenReturn(true);
        when(membershipRepository.findByProjectAndId(503L, 61L)).thenReturn(Optional.of(manager));
        when(membershipRepository.isLastActiveProjectOwnerForUpdate(503L, 61L)).thenReturn(true);
        var service = new ProjectTeamManagementService(membershipRepository, roleRepository, audit);

        assertThatThrownBy(() -> service.disableMember(7L, 503L, 61L))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode()).isEqualTo("COLLAB_LAST_PROJECT_OWNER_REQUIRED")
            );
        verify(membershipRepository, never()).disable(503L, 61L);
        verifyNoInteractions(audit);
    }

    @Test
    void twoProjectOwnersAllowOneOwnerMembershipToBeDisabled() {
        ProjectMembership manager = ProjectMembership.activeInternal(61L, 503L, 7L, 7L);
        ProjectMembership targetOwner = ProjectMembership.activeInternal(62L, 503L, 8L, 7L);
        when(membershipRepository.findActiveByProjectAndUser(503L, 7L)).thenReturn(Optional.of(manager));
        when(roleRepository.memberHasRole(503L, 61L, SystemRoleCode.PROJECT_OWNER.code())).thenReturn(true);
        when(membershipRepository.findByProjectAndId(503L, 62L)).thenReturn(Optional.of(targetOwner));
        when(membershipRepository.isLastActiveProjectOwnerForUpdate(503L, 62L)).thenReturn(false);
        when(membershipRepository.disable(503L, 62L)).thenReturn(true);
        var service = new ProjectTeamManagementService(membershipRepository, roleRepository, audit);

        service.disableMember(7L, 503L, 62L);

        verify(membershipRepository).isLastActiveProjectOwnerForUpdate(503L, 62L);
        verify(membershipRepository).disable(503L, 62L);
    }
}
