package com.zhuoyu.delivery.collaboration.membership.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.audit.ProjectAuditService;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectRole;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectUnit;
import com.zhuoyu.delivery.collaboration.membership.domain.SystemRoleCode;
import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectMembershipRepository;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectRoleRepository;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectUnitRepository;
import com.zhuoyu.delivery.collaboration.project.gateway.CoreProjectMembershipSource;
import com.zhuoyu.delivery.collaboration.session.application.ProjectSessionInvalidationService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Optional;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.ArgumentCaptor;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

@ExtendWith(MockitoExtension.class)
class ProjectTeamManagementServiceTest {

    @Mock
    private ProjectTeamWriteGuard writeGuard;

    @Mock
    private ProjectMembershipRepository memberships;

    @Mock
    private ProjectRoleRepository roles;

    @Mock
    private ProjectUnitRepository units;

    @Mock
    private CoreProjectMembershipSource coreMemberships;

    @Mock
    private ProjectSessionInvalidationService sessionInvalidation;

    @Mock
    private ProjectAuditService audit;

    @Test
    void changingMemberUnitUsesLiveGuardBumpsAuthorizationAndInvalidatesBothSessions() {
        ProjectMembership manager = ProjectMembership.activeInternal(61L, 503L, 7L, 7L);
        ProjectMembership target = ProjectMembership.activeInternal(62L, 503L, 8L, 7L);
        ProjectMembership updated = new ProjectMembership(
            62L,
            503L,
            8L,
            91L,
            ProjectMembership.MemberType.INTERNAL,
            ProjectMembership.Status.ACTIVE,
            2L,
            7L,
            null
        );
        ProjectUnit unit = new ProjectUnit(
            91L,
            503L,
            "UNIT_ABC123",
            "设计联合体",
            ProjectUnit.Type.DESIGN,
            ProjectUnit.Status.ACTIVE
        );
        when(writeGuard.requireManager(7L, 503L)).thenReturn(manager);
        when(memberships.findByProjectAndIdForUpdate(503L, 62L)).thenReturn(Optional.of(target));
        when(units.findByProjectAndIdForUpdate(503L, 91L)).thenReturn(Optional.of(unit));
        when(memberships.updateUnitAndIncrementAuthVersion(503L, 62L, 91L)).thenReturn(true);
        when(memberships.findByProjectAndId(503L, 62L)).thenReturn(Optional.of(updated));

        ProjectMembership result = service().updateMemberUnit(7L, 503L, 62L, 91L);

        assertThat(result.authVersion()).isEqualTo(2L);
        verify(writeGuard).requireManager(7L, 503L);
        verify(sessionInvalidation).invalidateMember(503L, 62L);
        verify(audit).record(
            eq(503L),
            eq(7L),
            eq(ProjectAuditService.Action.MEMBER_UNIT_UPDATE),
            eq(ProjectAuditService.Target.PROJECT_MEMBER),
            eq(62L),
            any(ProjectAuditService.ChangeDetails.class)
        );
    }

    @Test
    void internalMemberCannotBeDisabledFromCollaborationTeam() {
        ProjectMembership manager = ProjectMembership.activeInternal(61L, 503L, 7L, 7L);
        ProjectMembership internal = ProjectMembership.activeInternal(62L, 503L, 8L, 7L);
        when(writeGuard.requireManager(7L, 503L)).thenReturn(manager);
        when(memberships.findByProjectAndIdForUpdate(503L, 62L)).thenReturn(Optional.of(internal));

        assertThatThrownBy(() -> service().disableMember(7L, 503L, 62L, "已离开项目"))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode()).isEqualTo(
                    "COLLAB_INTERNAL_MEMBER_MANAGED_BY_PROJECT_PLATFORM"
                )
            );
    }

    @Test
    void externalMemberDisableInvalidatesSessionsAndAuditsTrimmedReason() {
        ProjectMembership manager = ProjectMembership.activeInternal(61L, 503L, 7L, 7L);
        ProjectMembership external = new ProjectMembership(
            62L,
            503L,
            18L,
            91L,
            ProjectMembership.MemberType.EXTERNAL,
            ProjectMembership.Status.ACTIVE,
            4L,
            7L,
            Instant.parse("2026-07-13T12:00:00Z")
        );
        when(writeGuard.requireManager(7L, 503L)).thenReturn(manager);
        when(memberships.findByProjectAndIdForUpdate(503L, 62L)).thenReturn(Optional.of(external));
        when(memberships.disable(503L, 62L)).thenReturn(true);

        service().disableMember(7L, 503L, 62L, "  已完成外部服务  ");

        verify(sessionInvalidation).invalidateMember(503L, 62L);
        var details = ArgumentCaptor.forClass(ProjectAuditService.ChangeDetails.class);
        verify(audit).record(
            eq(503L),
            eq(7L),
            eq(ProjectAuditService.Action.MEMBER_DISABLE),
            eq(ProjectAuditService.Target.PROJECT_MEMBER),
            eq(62L),
            details.capture()
        );
        assertThat(details.getValue().reason()).isEqualTo("已完成外部服务");
        assertThat(details.getValue().before()).containsEntry("status", "ACTIVE");
        assertThat(details.getValue().after()).containsEntry("status", "DISABLED");
    }

    @Test
    void configurableRoleReplacementRejectsProjectOwnerInRequest() {
        ProjectMembership manager = ProjectMembership.activeInternal(61L, 503L, 7L, 7L);
        ProjectMembership target = ProjectMembership.activeInternal(62L, 503L, 8L, 7L);
        ProjectRole owner = ProjectRole.system(41L, 503L, SystemRoleCode.PROJECT_OWNER);
        when(writeGuard.requireManager(7L, 503L)).thenReturn(manager);
        when(memberships.findByProjectAndIdForUpdate(503L, 62L)).thenReturn(Optional.of(target));
        when(roles.findByProjectAndIdForUpdate(503L, 41L)).thenReturn(Optional.of(owner));

        assertThatThrownBy(() -> service().replaceMemberRoles(
            7L,
            503L,
            62L,
            List.of(41L),
            "调整项目分工"
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo(
                "COLLAB_PROJECT_OWNER_MANAGED_BY_PROJECT_PLATFORM"
            )
        );
    }

    @Test
    void authoritativeProjectOwnerIsPreservedAndRoleChangeInvalidatesSessions() {
        ProjectMembership manager = ProjectMembership.activeInternal(61L, 503L, 7L, 7L);
        ProjectMembership target = ProjectMembership.activeInternal(62L, 503L, 8L, 7L);
        ProjectMembership updated = new ProjectMembership(
            62L,
            503L,
            8L,
            null,
            ProjectMembership.MemberType.INTERNAL,
            ProjectMembership.Status.ACTIVE,
            2L,
            7L,
            null
        );
        ProjectRole owner = ProjectRole.system(41L, 503L, SystemRoleCode.PROJECT_OWNER);
        ProjectRole participant = ProjectRole.system(42L, 503L, SystemRoleCode.PARTICIPANT);
        var participantPermission = new ProjectPermission("PLAN", "VIEW", DataScope.SELF);
        when(writeGuard.requireManager(7L, 503L)).thenReturn(manager);
        when(memberships.findByProjectAndIdForUpdate(503L, 62L)).thenReturn(Optional.of(target));
        when(roles.findActiveForMemberForUpdate(503L, 62L)).thenReturn(List.of(owner));
        when(roles.findByProjectAndIdForUpdate(503L, 42L)).thenReturn(Optional.of(participant));
        when(roles.findEffectivePermissions(503L, 61L)).thenReturn(List.of(
            new ProjectPermission("PLAN", "VIEW", DataScope.PROJECT)
        ));
        when(roles.findPermissionsForRoles(503L, List.of(42L))).thenReturn(List.of(participantPermission));
        when(coreMemberships.isActiveProjectAdmin(503L, 8L)).thenReturn(true);
        when(memberships.incrementAuthVersion(503L, 62L)).thenReturn(true);
        when(memberships.findByProjectAndId(503L, 62L)).thenReturn(Optional.of(updated));

        ProjectTeamManagementService.MemberRolesUpdate result = service().replaceMemberRoles(
            7L,
            503L,
            62L,
            List.of(42L),
            "  调整项目分工  "
        );

        assertThat(result.member().authVersion()).isEqualTo(2L);
        assertThat(result.roles()).extracting(ProjectRole::code).containsExactly(
            SystemRoleCode.PROJECT_OWNER.code(),
            SystemRoleCode.PARTICIPANT.code()
        );
        verify(roles).replaceAssignments(503L, 62L, List.of(41L, 42L), 7L);
        verify(sessionInvalidation).invalidateMember(503L, 62L);
        var details = ArgumentCaptor.forClass(ProjectAuditService.ChangeDetails.class);
        verify(audit).record(
            eq(503L),
            eq(7L),
            eq(ProjectAuditService.Action.MEMBER_ROLES_REPLACE),
            eq(ProjectAuditService.Target.PROJECT_MEMBER),
            eq(62L),
            details.capture()
        );
        assertThat(details.getValue().reason()).isEqualTo("调整项目分工");
        assertThat(details.getValue().after()).containsEntry("roleIds", List.of(41L, 42L));
    }

    @Test
    void internalManagerCanAssignTrustedSystemRoleBeyondCeilingAlongsideSafeCustomRole() {
        ProjectMembership manager = ProjectMembership.activeInternal(61L, 503L, 7L, 7L);
        ProjectMembership target = ProjectMembership.activeInternal(62L, 503L, 8L, 7L);
        ProjectMembership updated = new ProjectMembership(
            62L,
            503L,
            8L,
            null,
            ProjectMembership.MemberType.INTERNAL,
            ProjectMembership.Status.ACTIVE,
            2L,
            7L,
            null
        );
        ProjectRole participant = ProjectRole.system(42L, 503L, SystemRoleCode.PARTICIPANT);
        ProjectRole safeCustom = new ProjectRole(
            99L,
            503L,
            "CUSTOM_HOME_VIEW",
            "首页查看",
            null,
            ProjectRole.Type.CUSTOM,
            ProjectRole.Status.ACTIVE
        );
        ProjectPermission actorPermission = new ProjectPermission("HOME", "VIEW", DataScope.PROJECT);
        ProjectPermission customPermission = new ProjectPermission("HOME", "VIEW", DataScope.SELF);
        List<ProjectPermission> allRequestedPermissions = List.of(
            new ProjectPermission("HOME", "VIEW", DataScope.PROJECT),
            new ProjectPermission("HOME", "CREATE", DataScope.PROJECT),
            new ProjectPermission("HOME", "EDIT", DataScope.PROJECT),
            new ProjectPermission("HOME", "SUBMIT", DataScope.PROJECT),
            new ProjectPermission("HOME", "COMMENT", DataScope.PROJECT),
            customPermission
        );
        when(writeGuard.requireManager(7L, 503L)).thenReturn(manager);
        when(memberships.findByProjectAndIdForUpdate(503L, 62L)).thenReturn(Optional.of(target));
        when(roles.findActiveForMemberForUpdate(503L, 62L)).thenReturn(List.of());
        when(roles.findByProjectAndIdForUpdate(503L, 42L)).thenReturn(Optional.of(participant));
        when(roles.findByProjectAndIdForUpdate(503L, 99L)).thenReturn(Optional.of(safeCustom));
        when(roles.findEffectivePermissions(503L, 61L)).thenReturn(List.of(actorPermission));
        when(roles.findPermissionsForRoles(503L, List.of(42L, 99L)))
            .thenReturn(allRequestedPermissions);
        when(roles.findPermissionsForRoles(503L, List.of(99L))).thenReturn(List.of(customPermission));
        when(memberships.incrementAuthVersion(503L, 62L)).thenReturn(true);
        when(memberships.findByProjectAndId(503L, 62L)).thenReturn(Optional.of(updated));

        ProjectTeamManagementService.MemberRolesUpdate result = service().replaceMemberRoles(
            7L,
            503L,
            62L,
            List.of(42L, 99L),
            "调整内部分工"
        );

        assertThat(result.roles()).containsExactly(participant, safeCustom);
        verify(roles).replaceAssignments(503L, 62L, List.of(42L, 99L), 7L);
        verify(sessionInvalidation).invalidateMember(503L, 62L);
    }

    @Test
    void mixedSystemRoleDoesNotBypassCustomRoleAuthorizationCeiling() {
        ProjectMembership manager = ProjectMembership.activeInternal(61L, 503L, 7L, 7L);
        ProjectMembership target = ProjectMembership.activeInternal(62L, 503L, 8L, 7L);
        ProjectRole participant = ProjectRole.system(42L, 503L, SystemRoleCode.PARTICIPANT);
        ProjectRole overpoweredCustom = new ProjectRole(
            99L,
            503L,
            "CUSTOM_FILE_APPROVER",
            "文件审批",
            null,
            ProjectRole.Type.CUSTOM,
            ProjectRole.Status.ACTIVE
        );
        ProjectPermission actorPermission = new ProjectPermission("HOME", "VIEW", DataScope.PROJECT);
        ProjectPermission overpoweredPermission = new ProjectPermission("FILE", "APPROVE", DataScope.PROJECT);
        when(writeGuard.requireManager(7L, 503L)).thenReturn(manager);
        when(memberships.findByProjectAndIdForUpdate(503L, 62L)).thenReturn(Optional.of(target));
        when(roles.findActiveForMemberForUpdate(503L, 62L)).thenReturn(List.of());
        when(roles.findByProjectAndIdForUpdate(503L, 42L)).thenReturn(Optional.of(participant));
        when(roles.findByProjectAndIdForUpdate(503L, 99L)).thenReturn(Optional.of(overpoweredCustom));
        when(roles.findEffectivePermissions(503L, 61L)).thenReturn(List.of(actorPermission));
        when(roles.findPermissionsForRoles(503L, List.of(42L, 99L))).thenReturn(List.of(
            new ProjectPermission("HOME", "CREATE", DataScope.PROJECT),
            overpoweredPermission
        ));
        when(roles.findPermissionsForRoles(503L, List.of(99L))).thenReturn(List.of(overpoweredPermission));

        assertThatThrownBy(() -> service().replaceMemberRoles(
            7L,
            503L,
            62L,
            List.of(42L, 99L),
            "调整内部分工"
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("COLLAB_PERMISSION_ESCALATION_FORBIDDEN")
        );
        verify(roles, never()).replaceAssignments(503L, 62L, List.of(42L, 99L), 7L);
        verify(sessionInvalidation, never()).invalidateMember(503L, 62L);
    }

    @Test
    void trustedSystemRoleDoesNotBypassExternalMemberDataScopeBoundary() {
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
        ProjectRole participant = ProjectRole.system(42L, 503L, SystemRoleCode.PARTICIPANT);
        when(writeGuard.requireManager(7L, 503L)).thenReturn(manager);
        when(memberships.findByProjectAndIdForUpdate(503L, 62L)).thenReturn(Optional.of(external));
        when(roles.findActiveForMemberForUpdate(503L, 62L)).thenReturn(List.of());
        when(roles.findByProjectAndIdForUpdate(503L, 42L)).thenReturn(Optional.of(participant));
        when(roles.findPermissionsForRoles(503L, List.of(42L))).thenReturn(List.of(
            new ProjectPermission("HOME", "CREATE", DataScope.PROJECT)
        ));

        assertThatThrownBy(() -> service().replaceMemberRoles(
            7L,
            503L,
            62L,
            List.of(42L),
            "调整外部分工"
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("COLLAB_EXTERNAL_DATA_SCOPE_FORBIDDEN")
        );
        verify(roles, never()).replaceAssignments(503L, 62L, List.of(42L), 7L);
    }

    @Test
    void externalMemberCannotReceiveRoleWithProjectDataScope() {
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
        ProjectRole role = new ProjectRole(
            99L,
            503L,
            "CUSTOM_ABC123",
            "项目资料查看",
            null,
            ProjectRole.Type.CUSTOM,
            ProjectRole.Status.ACTIVE
        );
        var projectPermission = new ProjectPermission("FILE", "VIEW", DataScope.PROJECT);
        when(writeGuard.requireManager(7L, 503L)).thenReturn(manager);
        when(memberships.findByProjectAndIdForUpdate(503L, 62L)).thenReturn(Optional.of(external));
        when(roles.findActiveForMemberForUpdate(503L, 62L)).thenReturn(List.of());
        when(roles.findByProjectAndIdForUpdate(503L, 99L)).thenReturn(Optional.of(role));
        when(roles.findPermissionsForRoles(503L, List.of(99L))).thenReturn(List.of(projectPermission));

        assertThatThrownBy(() -> service().replaceMemberRoles(
            7L,
            503L,
            62L,
            List.of(99L),
            "外部资料协作"
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("COLLAB_EXTERNAL_DATA_SCOPE_FORBIDDEN")
        );
        verify(roles, never()).replaceAssignments(503L, 62L, List.of(99L), 7L);
        verify(sessionInvalidation, never()).invalidateMember(503L, 62L);
    }

    @Test
    void externalMemberCannotReceiveAnyNonViewTeamAction() {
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
        ProjectRole role = new ProjectRole(
            99L,
            503L,
            "CUSTOM_ABC123",
            "团队审批人",
            null,
            ProjectRole.Type.CUSTOM,
            ProjectRole.Status.ACTIVE
        );
        var teamApprove = new ProjectPermission("TEAM", "APPROVE", DataScope.SELF);
        when(writeGuard.requireManager(7L, 503L)).thenReturn(manager);
        when(memberships.findByProjectAndIdForUpdate(503L, 62L)).thenReturn(Optional.of(external));
        when(roles.findActiveForMemberForUpdate(503L, 62L)).thenReturn(List.of());
        when(roles.findByProjectAndIdForUpdate(503L, 99L)).thenReturn(Optional.of(role));
        when(roles.findEffectivePermissions(503L, 61L)).thenReturn(List.of(
            new ProjectPermission("TEAM", "APPROVE", DataScope.PROJECT)
        ));
        when(roles.findPermissionsForRoles(503L, List.of(99L))).thenReturn(List.of(teamApprove));

        assertThatThrownBy(() -> service().replaceMemberRoles(
            7L,
            503L,
            62L,
            List.of(99L),
            "外部团队协作"
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("COLLAB_EXTERNAL_ROLE_PERMISSION_FORBIDDEN")
        );
        verify(roles, never()).replaceAssignments(503L, 62L, List.of(99L), 7L);
    }

    @Test
    void customRoleCodeIsGeneratedByServer() {
        ProjectMembership manager = ProjectMembership.activeInternal(61L, 503L, 7L, 7L);
        var permissions = List.of(new ProjectPermission("PLAN", "VIEW", DataScope.SELF));
        when(writeGuard.requireManager(7L, 503L)).thenReturn(manager);
        when(roles.findEffectivePermissions(503L, 61L)).thenReturn(List.of(
            new ProjectPermission("PLAN", "VIEW", DataScope.PROJECT)
        ));
        when(roles.createCustomRole(
            eq(503L),
            anyString(),
            eq("计划查看人"),
            eq("查看本人计划"),
            eq(permissions),
            eq(7L)
        )).thenAnswer(invocation -> new ProjectRole(
            99L,
            503L,
            invocation.getArgument(1),
            "计划查看人",
            "查看本人计划",
            ProjectRole.Type.CUSTOM,
            ProjectRole.Status.ACTIVE
        ));

        ProjectRole created = service().createCustomRole(
            7L,
            503L,
            "计划查看人",
            "查看本人计划",
            permissions
        );

        assertThat(created.code()).matches("CUSTOM_[A-F0-9]{32}");
        verify(writeGuard).requireManager(7L, 503L);
    }

    @Test
    void generatedResourceSuffixCannotContainPhoneShapedDigitRuns() {
        String suffix = ProjectTeamManagementService.safeResourceSuffix(
            java.util.UUID.fromString("13800138-0000-0000-0000-138001380000")
        );

        assertThat(suffix)
            .matches("(?:[A-F0-9]{7}[A-F]){4}")
            .doesNotContain("13800138000");
    }

    @Test
    void customRoleCannotContainTeamManagementPermission() {
        ProjectMembership manager = ProjectMembership.activeInternal(61L, 503L, 7L, 7L);
        var teamManage = List.of(new ProjectPermission("TEAM", "MANAGE", DataScope.PROJECT));
        when(writeGuard.requireManager(7L, 503L)).thenReturn(manager);

        assertThatThrownBy(() -> service().createCustomRole(
            7L,
            503L,
            "自定义负责人",
            null,
            teamManage
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("COLLAB_PERMISSION_ESCALATION_FORBIDDEN")
        );
        verify(roles, never()).createCustomRole(
            eq(503L),
            anyString(),
            eq("自定义负责人"),
            eq(null),
            eq(teamManage),
            eq(7L)
        );
    }

    @ParameterizedTest(name = "{0}:{1}")
    @MethodSource("projectOwnerProtectedPermissions")
    void customRoleCannotBeCreatedWithProjectOwnerProtectedPermission(
        String moduleCode,
        String actionCode
    ) {
        ProjectMembership manager = ProjectMembership.activeInternal(61L, 503L, 7L, 7L);
        var protectedPermission = List.of(
            new ProjectPermission(moduleCode, actionCode, DataScope.PROJECT)
        );
        when(writeGuard.requireManager(7L, 503L)).thenReturn(manager);

        assertThatThrownBy(() -> service().createCustomRole(
            7L,
            503L,
            "负责人专属权限角色",
            null,
            protectedPermission
        )).isInstanceOfSatisfying(BusinessException.class, exception -> {
            assertThat(exception.getCode()).isEqualTo("COLLAB_PROTECTED_PERMISSION_FORBIDDEN");
            assertThat(exception.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
        });
        verify(roles, never()).createCustomRole(
            eq(503L),
            anyString(),
            eq("负责人专属权限角色"),
            eq(null),
            eq(protectedPermission),
            eq(7L)
        );
    }

    @Test
    void customRoleCannotBeUpdatedWithProjectOwnerProtectedPermission() {
        ProjectMembership manager = ProjectMembership.activeInternal(61L, 503L, 7L, 7L);
        ProjectRole current = new ProjectRole(
            99L,
            503L,
            "CUSTOM_ABC123",
            "BIM 协作人",
            null,
            ProjectRole.Type.CUSTOM,
            ProjectRole.Status.ACTIVE
        );
        var protectedPermission = List.of(
            new ProjectPermission("BIM", "ARCHIVE", DataScope.PROJECT)
        );
        when(writeGuard.requireManager(7L, 503L)).thenReturn(manager);
        when(roles.findByProjectAndIdForUpdate(503L, 99L)).thenReturn(Optional.of(current));

        assertThatThrownBy(() -> service().updateCustomRole(
            7L,
            503L,
            99L,
            "BIM 归档人",
            null,
            protectedPermission,
            "调整 BIM 权限"
        )).isInstanceOfSatisfying(BusinessException.class, exception -> {
            assertThat(exception.getCode()).isEqualTo("COLLAB_PROTECTED_PERMISSION_FORBIDDEN");
            assertThat(exception.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
        });
        verify(roles, never()).updateCustomRole(
            eq(503L),
            eq(99L),
            anyString(),
            eq(null),
            eq(protectedPermission),
            eq(7L)
        );
    }

    @Test
    void memberCannotBeAssignedCustomRoleWithProjectOwnerProtectedPermission() {
        ProjectMembership manager = ProjectMembership.activeInternal(61L, 503L, 7L, 7L);
        ProjectMembership target = ProjectMembership.activeInternal(62L, 503L, 8L, 7L);
        ProjectRole customRole = new ProjectRole(
            99L,
            503L,
            "CUSTOM_BUSINESS_VIEW",
            "经营信息查看",
            null,
            ProjectRole.Type.CUSTOM,
            ProjectRole.Status.ACTIVE
        );
        var protectedPermission = List.of(
            new ProjectPermission("BUSINESS", "VIEW", DataScope.PROJECT)
        );
        when(writeGuard.requireManager(7L, 503L)).thenReturn(manager);
        when(memberships.findByProjectAndIdForUpdate(503L, 62L)).thenReturn(Optional.of(target));
        when(roles.findActiveForMemberForUpdate(503L, 62L)).thenReturn(List.of());
        when(roles.findByProjectAndIdForUpdate(503L, 99L)).thenReturn(Optional.of(customRole));
        when(roles.findPermissionsForRoles(503L, List.of(99L))).thenReturn(protectedPermission);

        assertThatThrownBy(() -> service().replaceMemberRoles(
            7L,
            503L,
            62L,
            List.of(99L),
            "调整项目分工"
        )).isInstanceOfSatisfying(BusinessException.class, exception -> {
            assertThat(exception.getCode()).isEqualTo("COLLAB_PROTECTED_PERMISSION_FORBIDDEN");
            assertThat(exception.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
        });
        verify(roles, never()).replaceAssignments(503L, 62L, List.of(99L), 7L);
        verify(sessionInvalidation, never()).invalidateMember(503L, 62L);
    }

    @Test
    void systemRoleCannotBeEdited() {
        ProjectMembership manager = ProjectMembership.activeInternal(61L, 503L, 7L, 7L);
        ProjectRole participant = ProjectRole.system(42L, 503L, SystemRoleCode.PARTICIPANT);
        when(writeGuard.requireManager(7L, 503L)).thenReturn(manager);
        when(roles.findByProjectAndIdForUpdate(503L, 42L)).thenReturn(Optional.of(participant));

        assertThatThrownBy(() -> service().updateCustomRole(
            7L,
            503L,
            42L,
            "参与人（修改）",
            null,
            List.of(new ProjectPermission("PLAN", "VIEW", DataScope.SELF)),
            "调整权限"
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("COLLAB_SYSTEM_ROLE_IMMUTABLE")
        );
    }

    @Test
    void rolePermissionChangeBumpsAndInvalidatesEveryAssociatedMember() {
        ProjectMembership manager = ProjectMembership.activeInternal(61L, 503L, 7L, 7L);
        ProjectRole current = new ProjectRole(
            99L,
            503L,
            "CUSTOM_ABC123",
            "计划查看人",
            null,
            ProjectRole.Type.CUSTOM,
            ProjectRole.Status.ACTIVE
        );
        var before = List.of(new ProjectPermission("PLAN", "VIEW", DataScope.SELF));
        var after = List.of(new ProjectPermission("PLAN", "VIEW", DataScope.PROJECT));
        when(writeGuard.requireManager(7L, 503L)).thenReturn(manager);
        when(roles.findByProjectAndIdForUpdate(503L, 99L)).thenReturn(Optional.of(current));
        when(roles.findEffectivePermissions(503L, 61L)).thenReturn(after);
        when(roles.findPermissionsForRoles(503L, List.of(99L))).thenReturn(before);
        when(roles.lockUsage(503L, 99L)).thenReturn(new ProjectRoleRepository.RoleUsage(
            List.of(62L, 63L),
            false,
            false
        ));
        when(roles.updateCustomRole(
            503L,
            99L,
            "项目计划查看人",
            "查看项目计划",
            after,
            7L
        )).thenReturn(true);
        when(memberships.incrementAuthVersion(503L, 62L)).thenReturn(true);
        when(memberships.incrementAuthVersion(503L, 63L)).thenReturn(true);

        ProjectRole updated = service().updateCustomRole(
            7L,
            503L,
            99L,
            "项目计划查看人",
            "查看项目计划",
            after,
            "扩大内部查看范围"
        );

        assertThat(updated.name()).isEqualTo("项目计划查看人");
        verify(memberships).incrementAuthVersion(503L, 62L);
        verify(memberships).incrementAuthVersion(503L, 63L);
        verify(sessionInvalidation).invalidateMember(503L, 62L);
        verify(sessionInvalidation).invalidateMember(503L, 63L);
    }

    @Test
    void effectiveInvitationPreventsRoleFromBeingExpandedBeyondExternalScope() {
        ProjectMembership manager = ProjectMembership.activeInternal(61L, 503L, 7L, 7L);
        ProjectRole current = new ProjectRole(
            99L,
            503L,
            "CUSTOM_ABC123",
            "外部资料查看",
            null,
            ProjectRole.Type.CUSTOM,
            ProjectRole.Status.ACTIVE
        );
        var before = List.of(new ProjectPermission("FILE", "VIEW", DataScope.SELF));
        var expanded = List.of(new ProjectPermission("FILE", "VIEW", DataScope.PROJECT));
        when(writeGuard.requireManager(7L, 503L)).thenReturn(manager);
        when(roles.findByProjectAndIdForUpdate(503L, 99L)).thenReturn(Optional.of(current));
        when(roles.findEffectivePermissions(503L, 61L)).thenReturn(expanded);
        when(roles.findPermissionsForRoles(503L, List.of(99L))).thenReturn(before);
        when(roles.lockUsage(503L, 99L)).thenReturn(new ProjectRoleRepository.RoleUsage(
            List.of(),
            true,
            true
        ));

        assertThatThrownBy(() -> service().updateCustomRole(
            7L,
            503L,
            99L,
            "外部资料查看",
            null,
            expanded,
            "扩大资料范围"
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("COLLAB_EXTERNAL_ROLE_PERMISSION_FORBIDDEN")
        );
        verify(roles, never()).updateCustomRole(
            503L,
            99L,
            "外部资料查看",
            null,
            expanded,
            7L
        );
    }

    @Test
    void externalRoleUsagePreventsAnyNonViewTeamAction() {
        ProjectMembership manager = ProjectMembership.activeInternal(61L, 503L, 7L, 7L);
        ProjectRole current = new ProjectRole(
            99L,
            503L,
            "CUSTOM_ABC123",
            "外部团队查看",
            null,
            ProjectRole.Type.CUSTOM,
            ProjectRole.Status.ACTIVE
        );
        var before = List.of(new ProjectPermission("TEAM", "VIEW", DataScope.SELF));
        var teamApprove = List.of(new ProjectPermission("TEAM", "APPROVE", DataScope.SELF));
        when(writeGuard.requireManager(7L, 503L)).thenReturn(manager);
        when(roles.findByProjectAndIdForUpdate(503L, 99L)).thenReturn(Optional.of(current));
        when(roles.findEffectivePermissions(503L, 61L)).thenReturn(List.of(
            new ProjectPermission("TEAM", "APPROVE", DataScope.PROJECT)
        ));
        when(roles.findPermissionsForRoles(503L, List.of(99L))).thenReturn(before);
        when(roles.lockUsage(503L, 99L)).thenReturn(new ProjectRoleRepository.RoleUsage(
            List.of(62L),
            true,
            false
        ));

        assertThatThrownBy(() -> service().updateCustomRole(
            7L,
            503L,
            99L,
            "外部团队审批",
            null,
            teamApprove,
            "调整团队动作"
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("COLLAB_EXTERNAL_ROLE_PERMISSION_FORBIDDEN")
        );
        verify(roles, never()).updateCustomRole(
            503L,
            99L,
            "外部团队审批",
            null,
            teamApprove,
            7L
        );
    }

    @Test
    void roleUsedByEffectiveInvitationCannotBeDisabled() {
        ProjectMembership manager = ProjectMembership.activeInternal(61L, 503L, 7L, 7L);
        ProjectRole current = new ProjectRole(
            99L,
            503L,
            "CUSTOM_ABC123",
            "外部资料查看",
            null,
            ProjectRole.Type.CUSTOM,
            ProjectRole.Status.ACTIVE
        );
        when(writeGuard.requireManager(7L, 503L)).thenReturn(manager);
        when(roles.findByProjectAndIdForUpdate(503L, 99L)).thenReturn(Optional.of(current));
        when(roles.lockUsage(503L, 99L)).thenReturn(new ProjectRoleRepository.RoleUsage(
            List.of(),
            true,
            true
        ));

        assertThatThrownBy(() -> service().disableCustomRole(
            7L,
            503L,
            99L,
            "角色停止使用"
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("COLLAB_ROLE_IN_USE")
        );
        verify(roles, never()).disableCustomRole(503L, 99L);
    }

    @Test
    void unusedCustomRoleCanBeDisabledWithAuditedReason() {
        ProjectMembership manager = ProjectMembership.activeInternal(61L, 503L, 7L, 7L);
        ProjectRole current = new ProjectRole(
            99L,
            503L,
            "CUSTOM_ABC123",
            "临时协调人",
            null,
            ProjectRole.Type.CUSTOM,
            ProjectRole.Status.ACTIVE
        );
        var permissions = List.of(new ProjectPermission("PLAN", "VIEW", DataScope.SELF));
        when(writeGuard.requireManager(7L, 503L)).thenReturn(manager);
        when(roles.findByProjectAndIdForUpdate(503L, 99L)).thenReturn(Optional.of(current));
        when(roles.lockUsage(503L, 99L)).thenReturn(new ProjectRoleRepository.RoleUsage(
            List.of(),
            false,
            false
        ));
        when(roles.findPermissionsForRoles(503L, List.of(99L))).thenReturn(permissions);
        when(roles.disableCustomRole(503L, 99L)).thenReturn(true);

        service().disableCustomRole(7L, 503L, 99L, "  临时角色已停用  ");

        var details = ArgumentCaptor.forClass(ProjectAuditService.ChangeDetails.class);
        verify(audit).record(
            eq(503L),
            eq(7L),
            eq(ProjectAuditService.Action.CUSTOM_ROLE_DISABLE),
            eq(ProjectAuditService.Target.PROJECT_ROLE),
            eq(99L),
            details.capture()
        );
        assertThat(details.getValue().reason()).isEqualTo("临时角色已停用");
        assertThat(details.getValue().after()).containsEntry("status", "DISABLED");
    }

    @Test
    void projectUnitCodeIsGeneratedAndAllowedTypeIsPersisted() {
        ProjectMembership manager = ProjectMembership.activeInternal(61L, 503L, 7L, 7L);
        when(writeGuard.requireManager(7L, 503L)).thenReturn(manager);
        when(units.create(
            eq(503L),
            anyString(),
            eq("施工总包单位"),
            eq(ProjectUnit.Type.CONSTRUCTION),
            eq(7L)
        )).thenAnswer(invocation -> new ProjectUnit(
            91L,
            503L,
            invocation.getArgument(1),
            "施工总包单位",
            ProjectUnit.Type.CONSTRUCTION,
            ProjectUnit.Status.ACTIVE
        ));

        ProjectUnit created = service().createUnit(7L, 503L, "施工总包单位", "CONSTRUCTION");

        assertThat(created.code()).matches("UNIT_[A-F0-9]{32}");
        assertThat(created.type()).isEqualTo(ProjectUnit.Type.CONSTRUCTION);
        verify(writeGuard).requireManager(7L, 503L);
    }

    @Test
    void projectUnitRejectsTypeOutsideFrozenV1List() {
        ProjectMembership manager = ProjectMembership.activeInternal(61L, 503L, 7L, 7L);
        when(writeGuard.requireManager(7L, 503L)).thenReturn(manager);

        assertThatThrownBy(() -> service().createUnit(7L, 503L, "供应商", "SUPPLIER"))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode()).isEqualTo("COLLAB_UNIT_TYPE_INVALID")
            );
        verify(units, never()).create(
            eq(503L),
            anyString(),
            eq("供应商"),
            any(ProjectUnit.Type.class),
            eq(7L)
        );
    }

    @Test
    void activeProjectUnitCanBeEditedWithinItsProject() {
        ProjectMembership manager = ProjectMembership.activeInternal(61L, 503L, 7L, 7L);
        ProjectUnit current = new ProjectUnit(
            91L,
            503L,
            "UNIT_ABC123",
            "原施工单位",
            ProjectUnit.Type.CONSTRUCTION,
            ProjectUnit.Status.ACTIVE
        );
        when(writeGuard.requireManager(7L, 503L)).thenReturn(manager);
        when(units.findByProjectAndIdForUpdate(503L, 91L)).thenReturn(Optional.of(current));
        when(units.update(503L, 91L, "设计联合体", ProjectUnit.Type.DESIGN)).thenReturn(true);

        ProjectUnit updated = service().updateUnit(7L, 503L, 91L, "设计联合体", "DESIGN");

        assertThat(updated.name()).isEqualTo("设计联合体");
        assertThat(updated.type()).isEqualTo(ProjectUnit.Type.DESIGN);
        verify(units).update(503L, 91L, "设计联合体", ProjectUnit.Type.DESIGN);
    }

    @Test
    void unitUsedByEffectiveInvitationCannotBeDisabled() {
        ProjectMembership manager = ProjectMembership.activeInternal(61L, 503L, 7L, 7L);
        ProjectUnit current = new ProjectUnit(
            91L,
            503L,
            "UNIT_ABC123",
            "外部咨询单位",
            ProjectUnit.Type.CONSULTING,
            ProjectUnit.Status.ACTIVE
        );
        when(writeGuard.requireManager(7L, 503L)).thenReturn(manager);
        when(units.findByProjectAndIdForUpdate(503L, 91L)).thenReturn(Optional.of(current));
        when(units.lockUsage(503L, 91L)).thenReturn(new ProjectUnitRepository.UnitUsage(false, true));

        assertThatThrownBy(() -> service().disableUnit(7L, 503L, 91L))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode()).isEqualTo("COLLAB_UNIT_IN_USE")
            );
        verify(units, never()).disable(503L, 91L);
    }

    @Test
    void unusedProjectUnitCanBeDisabledAndAudited() {
        ProjectMembership manager = ProjectMembership.activeInternal(61L, 503L, 7L, 7L);
        ProjectUnit current = new ProjectUnit(
            91L,
            503L,
            "UNIT_ABC123",
            "临时咨询单位",
            ProjectUnit.Type.CONSULTING,
            ProjectUnit.Status.ACTIVE
        );
        when(writeGuard.requireManager(7L, 503L)).thenReturn(manager);
        when(units.findByProjectAndIdForUpdate(503L, 91L)).thenReturn(Optional.of(current));
        when(units.lockUsage(503L, 91L)).thenReturn(new ProjectUnitRepository.UnitUsage(false, false));
        when(units.disable(503L, 91L)).thenReturn(true);

        service().disableUnit(7L, 503L, 91L);

        var details = ArgumentCaptor.forClass(ProjectAuditService.ChangeDetails.class);
        verify(audit).record(
            eq(503L),
            eq(7L),
            eq(ProjectAuditService.Action.PROJECT_UNIT_DISABLE),
            eq(ProjectAuditService.Target.PROJECT_UNIT),
            eq(91L),
            details.capture()
        );
        assertThat(details.getValue().after()).containsEntry("status", "DISABLED");
    }

    private ProjectTeamManagementService service() {
        return new ProjectTeamManagementService(
            writeGuard,
            memberships,
            roles,
            units,
            coreMemberships,
            sessionInvalidation,
            audit
        );
    }

    private static Stream<Arguments> projectOwnerProtectedPermissions() {
        return Stream.of(
            Arguments.of("BUSINESS", "VIEW"),
            Arguments.of("BUSINESS", "EDIT"),
            Arguments.of("BIM", "MOVE_NODE"),
            Arguments.of("BIM", "ARCHIVE"),
            Arguments.of("BIM", "RESTORE")
        );
    }
}
