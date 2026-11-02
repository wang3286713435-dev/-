package com.zhuoyu.delivery.collaboration.membership.application;

import static com.zhuoyu.delivery.collaboration.audit.ProjectAuditService.Action.MEMBER_ROLES_REPLACE;
import static com.zhuoyu.delivery.collaboration.audit.ProjectAuditService.Action.MEMBER_DISABLE;
import static com.zhuoyu.delivery.collaboration.audit.ProjectAuditService.Target.PROJECT_MEMBER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.audit.ProjectAuditService;
import com.zhuoyu.delivery.collaboration.audit.ProjectAuditService.ChangeDetails;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectRole;
import com.zhuoyu.delivery.collaboration.membership.domain.SystemRoleCode;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectMembershipRepository;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectRoleRepository;
import com.zhuoyu.delivery.collaboration.project.application.CoreProjectRoleMapper;
import com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace;
import com.zhuoyu.delivery.collaboration.project.gateway.CoreProjectMembershipSource;
import com.zhuoyu.delivery.collaboration.project.gateway.CoreProjectMembershipSource.CoreProjectMemberRole;
import com.zhuoyu.delivery.collaboration.project.repository.ProjectSpaceRepository;
import com.zhuoyu.delivery.collaboration.session.application.ProjectSessionInvalidationService;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.InOrder;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ProjectTeamReconciliationServiceTest {

    @Mock
    private ProjectSpaceRepository projectSpaceRepository;

    @Mock
    private CoreProjectMembershipSource coreProjectMembershipSource;

    @Mock
    private ProjectMembershipRepository projectMembershipRepository;

    @Mock
    private ProjectRoleRepository projectRoleRepository;

    @Mock
    private ProjectAuditService projectAuditService;

    @Mock
    private ProjectSessionInvalidationService sessionInvalidationService;

    @Test
    void repairsTheExistingProvenAutomaticObserverWithoutGrantingAdministratorAndInvalidatesOldSessions() {
        long project=503,user=19,memberId=61,initializer=7;
        var member=ProjectMembership.activeInternal(memberId,project,user,initializer);
        var observer=ProjectRole.system(48L,project,SystemRoleCode.OBSERVER);
        var participant=ProjectRole.system(43L,project,SystemRoleCode.PARTICIPANT);
        when(projectSpaceRepository.findByProjectIdForUpdate(project)).thenReturn(Optional.of(activeSpace(project,initializer)));
        when(coreProjectMembershipSource.lockActiveProjectMembersInOrder(project,List.of(user)))
            .thenReturn(List.of(new CoreProjectMemberRole(user,"PARTICIPANT")));
        when(projectMembershipRepository.findInternalByProjectAndUserForUpdate(project,user)).thenReturn(Optional.of(member));
        when(projectRoleRepository.findActiveForMemberForUpdate(project,memberId)).thenReturn(List.of(observer));
        when(projectAuditService.provesUntouchedAutomaticObserver(project,memberId,List.of("PARTICIPANT"))).thenReturn(true);
        when(projectRoleRepository.requireByCode(project,"PARTICIPANT")).thenReturn(participant);
        when(projectMembershipRepository.incrementAuthVersion(project,memberId)).thenReturn(true);

        var result=service().reconcileMember(project,user);

        assertThat(result.outcome().name()).isEqualTo("DEFAULT_ROLE_ALIGNED");
        assertThat(result.authorizationChanged()).isTrue();
        verify(projectRoleRepository).replaceAssignments(project,memberId,List.of(participant.id()),initializer);
        verify(projectMembershipRepository).incrementAuthVersion(project,memberId);
        verify(sessionInvalidationService).invalidateMember(project,memberId);
        verify(projectAuditService).record(project,null,MEMBER_ROLES_REPLACE,PROJECT_MEMBER,memberId,
            new ChangeDetails(Map.of("roles",List.of("OBSERVER")),Map.of("roles",List.of("PARTICIPANT")),
                "CANONICAL_CORE_ROLE_REALIGNED","SYSTEM_RECONCILIATION"));
    }

    @ParameterizedTest
    @ValueSource(strings={"EXPLICIT_VERSION","CUSTOM_ROLE","MULTIPLE_ROLES","NO_PROOF"})
    void preservesExplicitOrUnprovenExistingMemberAssignments(String kind) {
        long project=503,user=19,memberId=61,initializer=7;
        var member=new ProjectMembership(memberId,project,user,null,ProjectMembership.MemberType.INTERNAL,
            ProjectMembership.Status.ACTIVE,"EXPLICIT_VERSION".equals(kind)?2:1,initializer,null);
        var observer=ProjectRole.system(48L,project,SystemRoleCode.OBSERVER);
        if("CUSTOM_ROLE".equals(kind)) observer=new ProjectRole(48L,project,"OBSERVER","custom",null,
            ProjectRole.Type.CUSTOM,ProjectRole.Status.ACTIVE);
        var roles="MULTIPLE_ROLES".equals(kind)
            ?List.of(observer,ProjectRole.system(43L,project,SystemRoleCode.PARTICIPANT)):List.of(observer);
        when(projectSpaceRepository.findByProjectIdForUpdate(project)).thenReturn(Optional.of(activeSpace(project,initializer)));
        when(coreProjectMembershipSource.lockActiveProjectMembersInOrder(project,List.of(user)))
            .thenReturn(List.of(new CoreProjectMemberRole(user,"PARTICIPANT")));
        when(projectMembershipRepository.findInternalByProjectAndUserForUpdate(project,user)).thenReturn(Optional.of(member));
        when(projectRoleRepository.findActiveForMemberForUpdate(project,memberId)).thenReturn(roles);
        assertThat(service().reconcileMember(project,user).outcome()).isEqualTo(ProjectTeamReconciliationService.Outcome.UNCHANGED);
        verify(projectMembershipRepository,never()).incrementAuthVersion(project,memberId);
        verify(sessionInvalidationService,never()).invalidateMember(project,memberId);
    }

    @Test
    void createsUnknownCoreRoleAsObserverWithInitializerAttributionAndSystemAudit() {
        Long projectId = 503L;
        Long userId = 19L;
        Long initializedBy = 7L;
        ProjectSpace space = activeSpace(projectId, initializedBy);
        ProjectMembership created = ProjectMembership.activeInternal(61L, projectId, userId, initializedBy);
        ProjectRole observer = ProjectRole.system(48L, projectId, SystemRoleCode.OBSERVER);
        when(projectSpaceRepository.findByProjectIdForUpdate(projectId)).thenReturn(Optional.of(space));
        when(coreProjectMembershipSource.lockActiveProjectMembersInOrder(
            projectId,
            List.of(userId)
        )).thenReturn(List.of(new CoreProjectMemberRole(userId, "FUTURE_ROLE")));
        when(projectMembershipRepository.findInternalByProjectAndUserForUpdate(projectId, userId))
            .thenReturn(Optional.empty());
        when(projectMembershipRepository.upsertActiveInternal(projectId, userId, initializedBy))
            .thenReturn(created);
        when(projectRoleRepository.findActiveForMemberForUpdate(projectId, created.id()))
            .thenReturn(List.of());
        when(projectRoleRepository.requireByCode(projectId, SystemRoleCode.OBSERVER.code()))
            .thenReturn(observer);
        var service = service();

        var result = service.reconcileMember(projectId, userId);

        assertThat(result).isEqualTo(new ProjectTeamReconciliationService.MemberReconciliationResult(
            created.id(),
            ProjectTeamReconciliationService.Outcome.CREATED,
            false
        ));
        verify(projectRoleRepository).assignIfAbsent(
            projectId,
            created.id(),
            observer.id(),
            initializedBy
        );
        verify(projectAuditService).record(
            projectId,
            null,
            MEMBER_ROLES_REPLACE,
            PROJECT_MEMBER,
            created.id(),
            new ChangeDetails(
                Map.of("status", "ABSENT", "roles", List.of()),
                Map.of("status", "ACTIVE", "roles", List.of("OBSERVER")),
                "INTERNAL_MEMBER_CREATED",
                "SYSTEM_RECONCILIATION"
            )
        );
        verify(projectAuditService).record(
            projectId,
            null,
            MEMBER_ROLES_REPLACE,
            PROJECT_MEMBER,
            created.id(),
            new ChangeDetails(
                Map.of("coreRoleCodes", List.of("FUTURE_ROLE")),
                Map.of("mappedRole", "OBSERVER", "unknownRoleCodes", List.of("FUTURE_ROLE")),
                "UNKNOWN_CORE_ROLE",
                "SYSTEM_RECONCILIATION"
            )
        );
    }

    @Test
    void repeatedNoChangeSynchronizationKeepsAuthorizationVersionAndSessions() {
        Long projectId = 503L;
        Long userId = 19L;
        ProjectSpace space = activeSpace(projectId, 7L);
        ProjectMembership member = ProjectMembership.activeInternal(61L, projectId, userId, 7L);
        ProjectRole participant = ProjectRole.system(43L, projectId, SystemRoleCode.PARTICIPANT);
        when(projectSpaceRepository.findByProjectIdForUpdate(projectId)).thenReturn(Optional.of(space));
        when(coreProjectMembershipSource.lockActiveProjectMembersInOrder(
            projectId,
            List.of(userId)
        )).thenReturn(List.of(new CoreProjectMemberRole(userId, "DELIVERY_ENGINEER")));
        when(projectMembershipRepository.findInternalByProjectAndUserForUpdate(projectId, userId))
            .thenReturn(Optional.of(member));
        when(projectRoleRepository.findActiveForMemberForUpdate(projectId, member.id()))
            .thenReturn(List.of(participant));
        var service = service();

        var result = service.reconcileMember(projectId, userId);

        assertThat(result).isEqualTo(new ProjectTeamReconciliationService.MemberReconciliationResult(
            member.id(),
            ProjectTeamReconciliationService.Outcome.UNCHANGED,
            false
        ));
        verify(projectRoleRepository).findActiveForMemberForUpdate(projectId, member.id());
        verify(projectMembershipRepository, never()).incrementAuthVersion(projectId, member.id());
        verify(sessionInvalidationService, never()).invalidateMember(projectId, member.id());
    }

    @Test
    void memberReconciliationLocksCoreAuthorizationRowsBetweenProjectSpaceAndCollabMember() {
        Long projectId = 503L;
        Long userId = 19L;
        ProjectMembership member = ProjectMembership.activeInternal(61L, projectId, userId, 7L);
        ProjectRole participant = ProjectRole.system(43L, projectId, SystemRoleCode.PARTICIPANT);
        when(projectSpaceRepository.findByProjectIdForUpdate(projectId))
            .thenReturn(Optional.of(activeSpace(projectId, 7L)));
        when(coreProjectMembershipSource.lockActiveProjectMembersInOrder(
            projectId,
            List.of(userId)
        )).thenReturn(List.of(new CoreProjectMemberRole(userId, "DELIVERY_ENGINEER")));
        when(projectMembershipRepository.findInternalByProjectAndUserForUpdate(projectId, userId))
            .thenReturn(Optional.of(member));
        when(projectRoleRepository.findActiveForMemberForUpdate(projectId, member.id()))
            .thenReturn(List.of(participant));
        var service = service();

        service.reconcileMember(projectId, userId);

        InOrder locks = inOrder(
            projectSpaceRepository,
            coreProjectMembershipSource,
            projectMembershipRepository
        );
        locks.verify(projectSpaceRepository).findByProjectIdForUpdate(projectId);
        locks.verify(coreProjectMembershipSource).lockActiveProjectMembersInOrder(
            projectId,
            List.of(userId)
        );
        locks.verify(projectMembershipRepository)
            .findInternalByProjectAndUserForUpdate(projectId, userId);
    }

    @Test
    void emptyLockedCoreSnapshotDisablesMemberWithoutUnlockedFallbackRead() {
        Long projectId = 503L;
        Long userId = 19L;
        ProjectMembership member = ProjectMembership.activeInternal(61L, projectId, userId, 7L);
        ProjectRole participant = ProjectRole.system(43L, projectId, SystemRoleCode.PARTICIPANT);
        when(projectSpaceRepository.findByProjectIdForUpdate(projectId))
            .thenReturn(Optional.of(activeSpace(projectId, 7L)));
        when(coreProjectMembershipSource.lockActiveProjectMembersInOrder(
            projectId,
            List.of(userId)
        )).thenReturn(List.of());
        when(projectMembershipRepository.findInternalByProjectAndUserForUpdate(projectId, userId))
            .thenReturn(Optional.of(member));
        when(projectRoleRepository.findActiveForMemberForUpdate(projectId, member.id()))
            .thenReturn(List.of(participant));
        when(projectMembershipRepository.disable(projectId, member.id())).thenReturn(true);

        var result = service().reconcileMember(projectId, userId);

        assertThat(result.outcome()).isEqualTo(ProjectTeamReconciliationService.Outcome.DISABLED);
        verify(coreProjectMembershipSource, never()).findActiveProjectMemberRoles(
            projectId,
            userId
        );
    }

    @Test
    void promotesProjectAdminToOwnerWithoutReplacingExistingRoles() {
        Long projectId = 503L;
        Long userId = 19L;
        Long initializedBy = 7L;
        ProjectMembership member = ProjectMembership.activeInternal(61L, projectId, userId, initializedBy);
        ProjectRole participant = ProjectRole.system(43L, projectId, SystemRoleCode.PARTICIPANT);
        ProjectRole custom = new ProjectRole(
            91L,
            projectId,
            "CUSTOM_DESIGN",
            "设计协同",
            null,
            ProjectRole.Type.CUSTOM,
            ProjectRole.Status.ACTIVE
        );
        ProjectRole owner = ProjectRole.system(41L, projectId, SystemRoleCode.PROJECT_OWNER);
        when(projectSpaceRepository.findByProjectIdForUpdate(projectId))
            .thenReturn(Optional.of(activeSpace(projectId, initializedBy)));
        when(coreProjectMembershipSource.lockActiveProjectMembersInOrder(
            projectId,
            List.of(userId)
        )).thenReturn(List.of(
            new CoreProjectMemberRole(userId, "PROJECT_ADMIN"),
            new CoreProjectMemberRole(userId, "DELIVERY_ENGINEER")
        ));
        when(projectMembershipRepository.findInternalByProjectAndUserForUpdate(projectId, userId))
            .thenReturn(Optional.of(member));
        when(projectRoleRepository.findActiveForMemberForUpdate(projectId, member.id()))
            .thenReturn(List.of(participant, custom));
        when(projectRoleRepository.requireByCode(projectId, SystemRoleCode.PROJECT_OWNER.code()))
            .thenReturn(owner);
        when(projectMembershipRepository.incrementAuthVersion(projectId, member.id())).thenReturn(true);
        var service = service();

        var result = service.reconcileMember(projectId, userId);

        assertThat(result).isEqualTo(new ProjectTeamReconciliationService.MemberReconciliationResult(
            member.id(),
            ProjectTeamReconciliationService.Outcome.OWNER_ALIGNED,
            true
        ));
        verify(projectRoleRepository).assignIfAbsent(
            projectId,
            member.id(),
            owner.id(),
            initializedBy
        );
        verify(projectMembershipRepository).incrementAuthVersion(projectId, member.id());
        verify(sessionInvalidationService).invalidateMember(projectId, member.id());
        verify(projectAuditService).record(
            projectId,
            null,
            MEMBER_ROLES_REPLACE,
            PROJECT_MEMBER,
            member.id(),
            new ChangeDetails(
                Map.of("status", "ACTIVE", "roles", List.of("PARTICIPANT", "CUSTOM_DESIGN")),
                Map.of(
                    "status", "ACTIVE",
                    "roles", List.of("PARTICIPANT", "CUSTOM_DESIGN", "PROJECT_OWNER")
                ),
                "PROJECT_OWNER_ALIGNED",
                "SYSTEM_RECONCILIATION"
            )
        );
    }

    @Test
    void removesOwnerAfterCoreDemotionWhilePreservingCustomRoles() {
        Long projectId = 503L;
        Long userId = 19L;
        ProjectMembership member = ProjectMembership.activeInternal(61L, projectId, userId, 7L);
        ProjectRole owner = ProjectRole.system(41L, projectId, SystemRoleCode.PROJECT_OWNER);
        ProjectRole custom = new ProjectRole(
            91L,
            projectId,
            "CUSTOM_DESIGN",
            "设计协同",
            null,
            ProjectRole.Type.CUSTOM,
            ProjectRole.Status.ACTIVE
        );
        when(projectSpaceRepository.findByProjectIdForUpdate(projectId))
            .thenReturn(Optional.of(activeSpace(projectId, 7L)));
        when(coreProjectMembershipSource.lockActiveProjectMembersInOrder(
            projectId,
            List.of(userId)
        )).thenReturn(List.of(new CoreProjectMemberRole(userId, "PROJECT_VIEWER")));
        when(projectMembershipRepository.findInternalByProjectAndUserForUpdate(projectId, userId))
            .thenReturn(Optional.of(member));
        when(projectRoleRepository.findActiveForMemberForUpdate(projectId, member.id()))
            .thenReturn(List.of(owner, custom));
        when(projectRoleRepository.removeAssignment(projectId, member.id(), owner.id())).thenReturn(true);
        when(projectMembershipRepository.incrementAuthVersion(projectId, member.id())).thenReturn(true);
        var service = service();

        var result = service.reconcileMember(projectId, userId);

        assertThat(result).isEqualTo(new ProjectTeamReconciliationService.MemberReconciliationResult(
            member.id(),
            ProjectTeamReconciliationService.Outcome.OWNER_ALIGNED,
            true
        ));
        verify(projectRoleRepository).removeAssignment(projectId, member.id(), owner.id());
        verify(projectRoleRepository, never()).replaceAssignments(
            projectId,
            member.id(),
            List.of(custom.id()),
            7L
        );
        verify(projectMembershipRepository).incrementAuthVersion(projectId, member.id());
        verify(sessionInvalidationService).invalidateMember(projectId, member.id());
        verify(projectAuditService).record(
            projectId,
            null,
            MEMBER_ROLES_REPLACE,
            PROJECT_MEMBER,
            member.id(),
            new ChangeDetails(
                Map.of("status", "ACTIVE", "roles", List.of("PROJECT_OWNER", "CUSTOM_DESIGN")),
                Map.of("status", "ACTIVE", "roles", List.of("CUSTOM_DESIGN")),
                "PROJECT_OWNER_ALIGNED",
                "SYSTEM_RECONCILIATION"
            )
        );
    }

    @Test
    void replacesOwnerOnlyMembershipWithCurrentDefaultRoleAfterDemotion() {
        Long projectId = 503L;
        Long userId = 19L;
        Long initializedBy = 7L;
        ProjectMembership member = ProjectMembership.activeInternal(61L, projectId, userId, initializedBy);
        ProjectRole owner = ProjectRole.system(41L, projectId, SystemRoleCode.PROJECT_OWNER);
        ProjectRole observer = ProjectRole.system(48L, projectId, SystemRoleCode.OBSERVER);
        when(projectSpaceRepository.findByProjectIdForUpdate(projectId))
            .thenReturn(Optional.of(activeSpace(projectId, initializedBy)));
        when(coreProjectMembershipSource.lockActiveProjectMembersInOrder(
            projectId,
            List.of(userId)
        )).thenReturn(List.of(new CoreProjectMemberRole(userId, "PROJECT_VIEWER")));
        when(projectMembershipRepository.findInternalByProjectAndUserForUpdate(projectId, userId))
            .thenReturn(Optional.of(member));
        when(projectRoleRepository.findActiveForMemberForUpdate(projectId, member.id()))
            .thenReturn(List.of(owner));
        when(projectRoleRepository.removeAssignment(projectId, member.id(), owner.id())).thenReturn(true);
        when(projectRoleRepository.requireByCode(projectId, SystemRoleCode.OBSERVER.code()))
            .thenReturn(observer);
        when(projectMembershipRepository.incrementAuthVersion(projectId, member.id())).thenReturn(true);
        var service = service();

        var result = service.reconcileMember(projectId, userId);

        assertThat(result.authorizationChanged()).isTrue();
        verify(projectRoleRepository).assignIfAbsent(
            projectId,
            member.id(),
            observer.id(),
            initializedBy
        );
        verify(projectAuditService).record(
            projectId,
            null,
            MEMBER_ROLES_REPLACE,
            PROJECT_MEMBER,
            member.id(),
            new ChangeDetails(
                Map.of("status", "ACTIVE", "roles", List.of("PROJECT_OWNER")),
                Map.of("status", "ACTIVE", "roles", List.of("OBSERVER")),
                "PROJECT_OWNER_ALIGNED",
                "SYSTEM_RECONCILIATION"
            )
        );
    }

    @Test
    void disablesRevokedInternalMemberAndInvalidatesBothSessionTypes() {
        Long projectId = 503L;
        Long userId = 19L;
        ProjectMembership member = ProjectMembership.activeInternal(61L, projectId, userId, 7L);
        ProjectRole participant = ProjectRole.system(43L, projectId, SystemRoleCode.PARTICIPANT);
        when(projectSpaceRepository.findByProjectIdForUpdate(projectId))
            .thenReturn(Optional.of(activeSpace(projectId, 7L)));
        when(coreProjectMembershipSource.lockActiveProjectMembersInOrder(
            projectId,
            List.of(userId)
        )).thenReturn(List.of());
        when(projectMembershipRepository.findInternalByProjectAndUserForUpdate(projectId, userId))
            .thenReturn(Optional.of(member));
        when(projectRoleRepository.findActiveForMemberForUpdate(projectId, member.id()))
            .thenReturn(List.of(participant));
        when(projectMembershipRepository.disable(projectId, member.id())).thenReturn(true);
        var service = service();

        var result = service.reconcileMember(projectId, userId);

        assertThat(result).isEqualTo(new ProjectTeamReconciliationService.MemberReconciliationResult(
            member.id(),
            ProjectTeamReconciliationService.Outcome.DISABLED,
            true
        ));
        verify(projectMembershipRepository).disable(projectId, member.id());
        verify(sessionInvalidationService).invalidateMember(projectId, member.id());
        verify(projectAuditService).record(
            projectId,
            null,
            MEMBER_DISABLE,
            PROJECT_MEMBER,
            member.id(),
            new ChangeDetails(
                Map.of("status", "ACTIVE", "roles", List.of("PARTICIPANT")),
                Map.of("status", "DISABLED", "roles", List.of("PARTICIPANT")),
                "CORE_ACCESS_REVOKED",
                "SYSTEM_RECONCILIATION"
            )
        );
    }

    @Test
    void restoresAccessByClearingOldRolesAssigningOnlyDefaultAndAuditingUnknownRole() {
        Long projectId = 503L;
        Long userId = 19L;
        Long initializedBy = 7L;
        ProjectMembership disabled = new ProjectMembership(
            61L,
            projectId,
            userId,
            null,
            ProjectMembership.MemberType.INTERNAL,
            ProjectMembership.Status.DISABLED,
            2L,
            initializedBy,
            Instant.parse("2026-07-13T12:00:00Z")
        );
        ProjectRole owner = ProjectRole.system(41L, projectId, SystemRoleCode.PROJECT_OWNER);
        ProjectRole custom = new ProjectRole(
            91L,
            projectId,
            "CUSTOM_DESIGN",
            "设计协同",
            null,
            ProjectRole.Type.CUSTOM,
            ProjectRole.Status.ACTIVE
        );
        ProjectRole observer = ProjectRole.system(48L, projectId, SystemRoleCode.OBSERVER);
        when(projectSpaceRepository.findByProjectIdForUpdate(projectId))
            .thenReturn(Optional.of(activeSpace(projectId, initializedBy)));
        when(coreProjectMembershipSource.lockActiveProjectMembersInOrder(
            projectId,
            List.of(userId)
        )).thenReturn(List.of(new CoreProjectMemberRole(userId, "FUTURE_ROLE")));
        when(projectMembershipRepository.findInternalByProjectAndUserForUpdate(projectId, userId))
            .thenReturn(Optional.of(disabled));
        when(projectRoleRepository.findActiveForMemberForUpdate(projectId, disabled.id()))
            .thenReturn(List.of(owner, custom));
        when(projectMembershipRepository.reactivateInternal(projectId, disabled.id(), initializedBy))
            .thenReturn(true);
        when(projectRoleRepository.requireByCode(projectId, SystemRoleCode.OBSERVER.code()))
            .thenReturn(observer);
        var service = service();

        var result = service.reconcileMember(projectId, userId);

        assertThat(result).isEqualTo(new ProjectTeamReconciliationService.MemberReconciliationResult(
            disabled.id(),
            ProjectTeamReconciliationService.Outcome.RESTORED,
            true
        ));
        verify(projectMembershipRepository).reactivateInternal(projectId, disabled.id(), initializedBy);
        verify(projectRoleRepository).replaceAssignments(
            projectId,
            disabled.id(),
            List.of(observer.id()),
            initializedBy
        );
        verify(sessionInvalidationService).invalidateMember(projectId, disabled.id());
        verify(projectAuditService).record(
            projectId,
            null,
            MEMBER_ROLES_REPLACE,
            PROJECT_MEMBER,
            disabled.id(),
            new ChangeDetails(
                Map.of("status", "DISABLED", "roles", List.of("PROJECT_OWNER", "CUSTOM_DESIGN")),
                Map.of("status", "ACTIVE", "roles", List.of("OBSERVER")),
                "CORE_ACCESS_RESTORED",
                "SYSTEM_RECONCILIATION"
            )
        );
        verify(projectAuditService).record(
            projectId,
            null,
            MEMBER_ROLES_REPLACE,
            PROJECT_MEMBER,
            disabled.id(),
            new ChangeDetails(
                Map.of("coreRoleCodes", List.of("FUTURE_ROLE")),
                Map.of("mappedRole", "OBSERVER", "unknownRoleCodes", List.of("FUTURE_ROLE")),
                "UNKNOWN_CORE_ROLE",
                "SYSTEM_RECONCILIATION"
            )
        );
    }

    @Test
    void repeatedRevocationOfAlreadyDisabledMemberIsIdempotent() {
        Long projectId = 503L;
        Long userId = 19L;
        ProjectMembership disabled = new ProjectMembership(
            61L,
            projectId,
            userId,
            null,
            ProjectMembership.MemberType.INTERNAL,
            ProjectMembership.Status.DISABLED,
            2L,
            7L,
            Instant.parse("2026-07-13T12:00:00Z")
        );
        when(projectSpaceRepository.findByProjectIdForUpdate(projectId))
            .thenReturn(Optional.of(activeSpace(projectId, 7L)));
        when(coreProjectMembershipSource.lockActiveProjectMembersInOrder(
            projectId,
            List.of(userId)
        )).thenReturn(List.of());
        when(projectMembershipRepository.findInternalByProjectAndUserForUpdate(projectId, userId))
            .thenReturn(Optional.of(disabled));
        var service = service();

        var result = service.reconcileMember(projectId, userId);

        assertThat(result).isEqualTo(new ProjectTeamReconciliationService.MemberReconciliationResult(
            disabled.id(),
            ProjectTeamReconciliationService.Outcome.UNCHANGED,
            false
        ));
        verify(projectMembershipRepository, never()).disable(projectId, disabled.id());
        verify(sessionInvalidationService, never()).invalidateMember(projectId, disabled.id());
    }

    @Test
    void reconcilesWholeProjectWithStableLockOrderAndAuthorizationSummary() {
        Long projectId = 503L;
        Long initializedBy = 7L;
        ProjectSpace space = activeSpace(projectId, initializedBy);
        ProjectMembership promote = ProjectMembership.activeInternal(61L, projectId, 7L, initializedBy);
        ProjectMembership restore = disabledInternal(62L, projectId, 8L, initializedBy);
        ProjectMembership revoke = ProjectMembership.activeInternal(63L, projectId, 9L, initializedBy);
        ProjectMembership dormant = disabledInternal(64L, projectId, 11L, initializedBy);
        ProjectMembership created = ProjectMembership.activeInternal(65L, projectId, 10L, initializedBy);
        ProjectRole owner = ProjectRole.system(41L, projectId, SystemRoleCode.PROJECT_OWNER);
        ProjectRole participant = ProjectRole.system(43L, projectId, SystemRoleCode.PARTICIPANT);
        ProjectRole observer = ProjectRole.system(48L, projectId, SystemRoleCode.OBSERVER);
        when(projectSpaceRepository.findByProjectIdForUpdate(projectId)).thenReturn(Optional.of(space));
        when(coreProjectMembershipSource.lockAllProjectMembersInOrder(projectId)).thenReturn(List.of(
            new CoreProjectMemberRole(7L, "PROJECT_ADMIN"),
            new CoreProjectMemberRole(8L, "PROJECT_VIEWER"),
            new CoreProjectMemberRole(10L, "DELIVERY_ENGINEER")
        ));
        when(projectMembershipRepository.findInternalByProjectForUpdate(projectId))
            .thenReturn(List.of(promote, restore, revoke, dormant));
        when(projectRoleRepository.findActiveForMemberForUpdate(projectId, promote.id()))
            .thenReturn(List.of(participant));
        when(projectRoleRepository.findActiveForMemberForUpdate(projectId, restore.id()))
            .thenReturn(List.of(owner));
        when(projectRoleRepository.findActiveForMemberForUpdate(projectId, revoke.id()))
            .thenReturn(List.of(participant));
        when(projectMembershipRepository.incrementAuthVersion(projectId, promote.id())).thenReturn(true);
        when(projectMembershipRepository.reactivateInternal(projectId, restore.id(), initializedBy))
            .thenReturn(true);
        when(projectMembershipRepository.disable(projectId, revoke.id())).thenReturn(true);
        when(projectMembershipRepository.upsertActiveInternal(projectId, 10L, initializedBy))
            .thenReturn(created);
        when(projectRoleRepository.findActiveForMemberForUpdate(projectId, created.id()))
            .thenReturn(List.of());
        when(projectRoleRepository.requireByCode(projectId, SystemRoleCode.PROJECT_OWNER.code()))
            .thenReturn(owner);
        when(projectRoleRepository.requireByCode(projectId, SystemRoleCode.OBSERVER.code()))
            .thenReturn(observer);
        when(projectRoleRepository.requireByCode(projectId, SystemRoleCode.PARTICIPANT.code()))
            .thenReturn(participant);
        var service = service();

        var result = service.reconcileProject(projectId);

        assertThat(result).isEqualTo(new ProjectTeamReconciliationService.ProjectReconciliationResult(
            3,
            1,
            1,
            1,
            1,
            true
        ));
        InOrder lockOrder = inOrder(projectSpaceRepository, projectMembershipRepository, projectRoleRepository);
        lockOrder.verify(projectSpaceRepository).findByProjectIdForUpdate(projectId);
        lockOrder.verify(projectMembershipRepository).findInternalByProjectForUpdate(projectId);
        lockOrder.verify(projectRoleRepository).findActiveForMemberForUpdate(projectId, promote.id());
        lockOrder.verify(projectRoleRepository).findActiveForMemberForUpdate(projectId, restore.id());
        lockOrder.verify(projectRoleRepository).findActiveForMemberForUpdate(projectId, revoke.id());
        lockOrder.verify(projectRoleRepository).findActiveForMemberForUpdate(projectId, created.id());
    }

    private ProjectTeamReconciliationService service() {
        return new ProjectTeamReconciliationService(
            projectSpaceRepository,
            coreProjectMembershipSource,
            projectMembershipRepository,
            projectRoleRepository,
            new CoreProjectRoleMapper(),
            projectAuditService,
            sessionInvalidationService
        );
    }

    private static ProjectSpace activeSpace(Long projectId, Long initializedBy) {
        return new ProjectSpace(
            31L,
            projectId,
            ProjectSpace.Status.ACTIVE,
            initializedBy,
            Instant.parse("2026-07-13T12:00:00Z")
        );
    }

    private static ProjectMembership disabledInternal(
        Long memberId,
        Long projectId,
        Long userId,
        Long initializedBy
    ) {
        return new ProjectMembership(
            memberId,
            projectId,
            userId,
            null,
            ProjectMembership.MemberType.INTERNAL,
            ProjectMembership.Status.DISABLED,
            2L,
            initializedBy,
            Instant.parse("2026-07-13T12:00:00Z")
        );
    }
}
