package com.zhuoyu.delivery.collaboration.messaging.datahub;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.membership.application.ProjectMembershipGuard;
import com.zhuoyu.delivery.collaboration.membership.application.ProjectTeamReconciliationService;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace;
import com.zhuoyu.delivery.collaboration.project.repository.ProjectSpaceRepository;
import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.project.domain.AccessibleProject;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class DataHubMessagingAccessGuardTest {

    private final SecurityPrincipalAccessor principals = mock(SecurityPrincipalAccessor.class);
    private final ProjectAccessApplicationService projectAccess =
        mock(ProjectAccessApplicationService.class);
    private final AuthorizationGateway authorization = mock(AuthorizationGateway.class);
    private final ProjectSpaceRepository spaces = mock(ProjectSpaceRepository.class);
    private final ProjectTeamReconciliationService reconciliation =
        mock(ProjectTeamReconciliationService.class);
    private final ProjectMembershipGuard memberships = mock(ProjectMembershipGuard.class);
    private final DataHubMessagingAccessGuard guard = new DataHubMessagingAccessGuard(
        principals,
        projectAccess,
        authorization,
        spaces,
        reconciliation,
        memberships
    );

    @Test
    void keeps_only_projects_that_pass_current_account_permission_space_and_membership_checks() {
        var principal = new AuthenticatedPrincipal(42L, "employee", 503L, 3L);
        when(principals.requireCurrentPrincipal()).thenReturn(principal);
        when(projectAccess.listAccessibleProjects(42L)).thenReturn(List.of(
            project(503L), project(504L), project(505L)
        ));
        when(authorization.listAllowedProjectIds(
            42L,
            List.of(503L, 504L, 505L),
            "CHAT:VIEW:PROJECT",
            "PROJECT"
        )).thenReturn(Set.of(503L, 505L));
        arrangeMembership(503L, true);
        arrangeMembership(505L, false);

        var result = guard.currentReadableProjects();

        assertThat(result.principal()).isEqualTo(principal);
        assertThat(result.projects())
            .extracting(access -> access.project().projectId())
            .containsExactly(503L);
        assertThat(result.projects().getFirst().context().memberAuthVersion()).isEqualTo(7L);
    }

    private void arrangeMembership(Long projectId, boolean activeSpace) {
        when(spaces.findByProjectId(projectId)).thenReturn(activeSpace
            ? Optional.of(new ProjectSpace(
                projectId + 1,
                projectId,
                ProjectSpace.Status.ACTIVE,
                1L,
                Instant.parse("2026-08-03T00:00:00Z")
            ))
            : Optional.empty());
        if (activeSpace) {
            when(memberships.requireActive(projectId, 42L)).thenReturn(new ProjectMembership(
                88L,
                projectId,
                42L,
                null,
                ProjectMembership.MemberType.INTERNAL,
                ProjectMembership.Status.ACTIVE,
                7L,
                1L,
                Instant.parse("2026-08-03T00:00:00Z")
            ));
        }
    }

    private static AccessibleProject project(Long projectId) {
        return new AccessibleProject(
            projectId,
            "P" + projectId,
            "项目 " + projectId,
            "BUILDING",
            "ACTIVE",
            null,
            "PARTICIPANT",
            "参与者"
        );
    }
}
