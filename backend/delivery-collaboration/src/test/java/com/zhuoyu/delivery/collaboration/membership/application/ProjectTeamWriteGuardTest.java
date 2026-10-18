package com.zhuoyu.delivery.collaboration.membership.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.membership.domain.SystemRoleCode;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectMembershipRepository;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectRoleRepository;
import com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace;
import com.zhuoyu.delivery.collaboration.project.gateway.CoreProjectMembershipSource;
import com.zhuoyu.delivery.collaboration.project.repository.ProjectSpaceRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class ProjectTeamWriteGuardTest {

    private ProjectSpaceRepository projectSpaces;
    private ProjectMembershipRepository memberships;
    private ProjectRoleRepository roles;
    private CoreProjectMembershipSource coreMemberships;
    private ProjectTeamReconciliationService reconciliation;
    private ProjectTeamWriteGuard guard;

    @BeforeEach
    void setUp() {
        projectSpaces = mock(ProjectSpaceRepository.class);
        memberships = mock(ProjectMembershipRepository.class);
        roles = mock(ProjectRoleRepository.class);
        coreMemberships = mock(CoreProjectMembershipSource.class);
        reconciliation = mock(ProjectTeamReconciliationService.class);
        var dataSource = new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1",
            "sa",
            ""
        );
        guard = new ProjectTeamWriteGuard(
            projectSpaces,
            memberships,
            roles,
            coreMemberships,
            reconciliation,
            new DataSourceTransactionManager(dataSource)
        );
        when(projectSpaces.findByProjectIdForUpdate(503L)).thenReturn(Optional.of(activeSpace()));
        when(memberships.findInternalByProjectAndUserForUpdate(503L, 7L))
            .thenReturn(Optional.of(internalOwner()));
        when(reconciliation.reconcileMemberCommitted(503L, 7L)).thenReturn(unchanged());
        when(coreMemberships.lockActiveProjectMembersInOrder(503L, List.of(7L)))
            .thenReturn(List.of(projectAdminRole()));
        when(roles.memberHasRole(503L, 81L, SystemRoleCode.PROJECT_OWNER.code())).thenReturn(true);
        when(roles.findEffectivePermissions(503L, 81L)).thenReturn(List.of(
            new ProjectPermission("TEAM", "MANAGE", DataScope.PROJECT)
        ));
    }

    @Test
    void allowsOnlyAStillAuthoritativeOwnerWithTeamManagePermission() {
        assertThat(guard.requireManager(7L, 503L)).isEqualTo(internalOwner());

        verify(projectSpaces).findByProjectIdForUpdate(503L);
        verify(memberships).findInternalByProjectAndUserForUpdate(503L, 7L);
        verify(memberships, never()).findActiveByProjectAndUser(503L, 7L);
        verify(reconciliation).reconcileMemberCommitted(503L, 7L);
        verify(coreMemberships)
            .lockActiveProjectMembersInOrder(503L, List.of(7L));
        verify(roles).memberHasRole(503L, 81L, SystemRoleCode.PROJECT_OWNER.code());
        verify(roles).findEffectivePermissions(503L, 81L);
    }

    @Test
    void locksActorCoreUserAndProjectAssignmentsAfterProjectAndSpaceBeforeManagerRecheck() {
        guard.requireManager(7L, 503L);

        var ordered = inOrder(
            coreMemberships,
            projectSpaces,
            memberships,
            roles
        );
        ordered.verify(coreMemberships).lockProjectForShare(503L);
        ordered.verify(projectSpaces).findByProjectIdForUpdate(503L);
        ordered.verify(coreMemberships)
            .lockActiveProjectMembersInOrder(503L, List.of(7L));
        ordered.verify(memberships)
            .findInternalByProjectAndUserForUpdate(503L, 7L);
        ordered.verify(roles)
            .memberHasRole(503L, 81L, SystemRoleCode.PROJECT_OWNER.code());
    }

    @Test
    void ownerDriftReconcilesAndReturnsStableStaleSessionError() {
        when(reconciliation.reconcileMemberCommitted(503L, 7L)).thenReturn(new ProjectTeamReconciliationService.MemberReconciliationResult(
            81L,
            ProjectTeamReconciliationService.Outcome.OWNER_ALIGNED,
            true
        ));

        assertThatThrownBy(() -> guard.requireManager(7L, 503L))
            .isInstanceOf(BusinessException.class)
            .satisfies(error -> assertThat(((BusinessException) error).getStatus().value()).isEqualTo(401))
            .extracting("code")
            .isEqualTo("COLLAB_SESSION_STALE");

        verify(coreMemberships, never())
            .lockActiveProjectMembersInOrder(503L, List.of(7L));
    }

    @Test
    void rejectsWhenAnyOfTheFourLiveManagerConditionsIsMissing() {
        when(coreMemberships.lockActiveProjectMembersInOrder(503L, List.of(7L)))
            .thenReturn(List.of());
        assertManagerDenied();

        when(coreMemberships.lockActiveProjectMembersInOrder(503L, List.of(7L)))
            .thenReturn(List.of(projectAdminRole()));
        when(roles.memberHasRole(503L, 81L, SystemRoleCode.PROJECT_OWNER.code())).thenReturn(false);
        assertManagerDenied();

        when(roles.memberHasRole(503L, 81L, SystemRoleCode.PROJECT_OWNER.code())).thenReturn(true);
        when(roles.findEffectivePermissions(503L, 81L)).thenReturn(List.of(
            new ProjectPermission("TEAM", "VIEW", DataScope.PROJECT)
        ));
        assertManagerDenied();

        when(memberships.findInternalByProjectAndUserForUpdate(503L, 7L)).thenReturn(Optional.empty());
        assertManagerDenied();
    }

    @Test
    void externalMemberIsNeverTreatedAsAnInternalManager() {
        when(memberships.findInternalByProjectAndUserForUpdate(503L, 7L)).thenReturn(Optional.empty());
        when(memberships.findActiveByProjectAndUser(503L, 7L)).thenReturn(Optional.of(externalMember()));
        when(reconciliation.reconcileMemberCommitted(503L, 7L)).thenReturn(
            new ProjectTeamReconciliationService.MemberReconciliationResult(
                null,
                ProjectTeamReconciliationService.Outcome.ABSENT,
                false
            )
        );

        assertManagerDenied();

        verify(reconciliation).reconcileMemberCommitted(503L, 7L);
        verify(memberships, never()).findActiveByProjectAndUser(503L, 7L);
        verify(coreMemberships)
            .lockActiveProjectMembersInOrder(503L, List.of(7L));
    }

    private void assertManagerDenied() {
        assertThatThrownBy(() -> guard.requireManager(7L, 503L))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLAB_PROJECT_MANAGER_REQUIRED");
    }

    private ProjectTeamReconciliationService.MemberReconciliationResult unchanged() {
        return new ProjectTeamReconciliationService.MemberReconciliationResult(
            81L,
            ProjectTeamReconciliationService.Outcome.UNCHANGED,
            false
        );
    }

    private ProjectSpace activeSpace() {
        return new ProjectSpace(31L, 503L, ProjectSpace.Status.ACTIVE, 7L, Instant.EPOCH);
    }

    private CoreProjectMembershipSource.CoreProjectMemberRole projectAdminRole() {
        return new CoreProjectMembershipSource.CoreProjectMemberRole(
            7L,
            "PROJECT_ADMIN"
        );
    }

    private ProjectMembership internalOwner() {
        return member(ProjectMembership.MemberType.INTERNAL);
    }

    private ProjectMembership externalMember() {
        return member(ProjectMembership.MemberType.EXTERNAL);
    }

    private ProjectMembership member(ProjectMembership.MemberType memberType) {
        return new ProjectMembership(
            81L,
            503L,
            7L,
            null,
            memberType,
            ProjectMembership.Status.ACTIVE,
            4L,
            7L,
            Instant.EPOCH
        );
    }
}
