package com.zhuoyu.delivery.collaboration.membership.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.domain.SystemRoleCode;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectRoleRepository;
import com.zhuoyu.delivery.collaboration.project.gateway.CoreProjectMembershipSource;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class ProjectOwnerActionGuardTest {

    private static final WorkspaceAccessContext CONTEXT = new WorkspaceAccessContext(
        101L,
        7L,
        503L,
        81L,
        ProjectMembership.MemberType.INTERNAL,
        4L,
        Instant.parse("2026-07-21T04:00:00Z")
    );

    private ProjectRoleRepository roles;
    private CoreProjectMembershipSource coreMemberships;
    private ProjectMembershipGuard membershipGuard;
    private ProjectOwnerActionGuard guard;

    @BeforeEach
    void setUp() {
        roles = mock(ProjectRoleRepository.class);
        coreMemberships = mock(CoreProjectMembershipSource.class);
        membershipGuard = mock(ProjectMembershipGuard.class);
        guard = new ProjectOwnerActionGuard(roles, coreMemberships, membershipGuard);
        when(membershipGuard.requireActive(503L, 7L)).thenReturn(
            liveMember(81L, 4L)
        );
    }

    @Test
    void allowsOnlyWhenCollaborationOwnerRoleAndCoreProjectAdminAreBothCurrent() {
        when(roles.memberHasRole(503L, 81L, SystemRoleCode.PROJECT_OWNER.code())).thenReturn(true);
        when(coreMemberships.isActiveProjectAdmin(503L, 7L)).thenReturn(true);

        assertThat(guard.requireOwner(CONTEXT)).isSameAs(CONTEXT);

        verify(roles).memberHasRole(503L, 81L, SystemRoleCode.PROJECT_OWNER.code());
        verify(coreMemberships).isActiveProjectAdmin(503L, 7L);
        verify(membershipGuard).requireActive(503L, 7L);
    }

    @Test
    void rejectsWhenOnlyCollaborationOwnerRoleRemains() {
        when(roles.memberHasRole(503L, 81L, SystemRoleCode.PROJECT_OWNER.code())).thenReturn(true);
        when(coreMemberships.isActiveProjectAdmin(503L, 7L)).thenReturn(false);

        assertOwnerRequired(CONTEXT);

        verify(roles).memberHasRole(503L, 81L, SystemRoleCode.PROJECT_OWNER.code());
        verify(coreMemberships).isActiveProjectAdmin(503L, 7L);
        verify(membershipGuard).requireActive(503L, 7L);
    }

    @Test
    void rejectsWhenOnlyCoreProjectAdminRemains() {
        when(roles.memberHasRole(503L, 81L, SystemRoleCode.PROJECT_OWNER.code())).thenReturn(false);
        when(coreMemberships.isActiveProjectAdmin(503L, 7L)).thenReturn(true);

        assertOwnerRequired(CONTEXT);

        verify(roles).memberHasRole(503L, 81L, SystemRoleCode.PROJECT_OWNER.code());
        verify(coreMemberships).isActiveProjectAdmin(503L, 7L);
        verify(membershipGuard).requireActive(503L, 7L);
    }

    @Test
    void rejectsContextWhenLiveMemberNoLongerMatchesItsMemberId() {
        when(membershipGuard.requireActive(503L, 7L)).thenReturn(
            liveMember(82L, 4L)
        );

        assertOwnerRequired(CONTEXT);

        verify(membershipGuard).requireActive(503L, 7L);
        verifyNoInteractions(roles, coreMemberships);
    }

    @Test
    void rejectsContextWhenTheLiveMemberAuthorizationVersionHasChanged() {
        when(membershipGuard.requireActive(503L, 7L)).thenReturn(
            liveMember(81L, 5L)
        );

        assertOwnerRequired(CONTEXT);

        verify(membershipGuard).requireActive(503L, 7L);
        verifyNoInteractions(roles, coreMemberships);
    }

    @Test
    void rejectsEmptyContextBeforeAnyAuthorityLookup() {
        assertOwnerRequired(null);

        verifyNoInteractions(roles, coreMemberships, membershipGuard);
    }

    private void assertOwnerRequired(WorkspaceAccessContext context) {
        assertThatThrownBy(() -> guard.requireOwner(context))
            .isInstanceOfSatisfying(BusinessException.class, exception -> {
                assertThat(exception.getCode()).isEqualTo("COLLAB_PROJECT_OWNER_REQUIRED");
                assertThat(exception.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
            });
    }

    private static ProjectMembership liveMember(Long memberId, long authVersion) {
        return new ProjectMembership(
            memberId,
            503L,
            7L,
            null,
            ProjectMembership.MemberType.INTERNAL,
            ProjectMembership.Status.ACTIVE,
            authVersion,
            4L,
            Instant.parse("2026-07-21T03:00:00Z")
        );
    }
}
