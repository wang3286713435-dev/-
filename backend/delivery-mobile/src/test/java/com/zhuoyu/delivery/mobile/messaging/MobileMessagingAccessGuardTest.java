package com.zhuoyu.delivery.mobile.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.membership.application.ProjectMembershipGuard;
import com.zhuoyu.delivery.collaboration.membership.application.ProjectTeamReconciliationService;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace;
import com.zhuoyu.delivery.collaboration.project.repository.ProjectSpaceRepository;
import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.project.domain.AccessibleProject;
import com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor.CurrentMobileSession;
import com.zhuoyu.delivery.mobile.security.MobileSessionIdentity;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class MobileMessagingAccessGuardTest {

    private final UserAccountRepository users = mock(UserAccountRepository.class);
    private final ProjectAccessApplicationService projectAccess =
        mock(ProjectAccessApplicationService.class);
    private final ProjectAuthorizationApplicationService authorization =
        mock(ProjectAuthorizationApplicationService.class);
    private final ProjectSpaceRepository spaces = mock(ProjectSpaceRepository.class);
    private final ProjectTeamReconciliationService reconciliation =
        mock(ProjectTeamReconciliationService.class);
    private final ProjectMembershipGuard memberships = mock(ProjectMembershipGuard.class);
    private final MobileMessagingAccessGuard guard = new MobileMessagingAccessGuard(
        users,
        projectAccess,
        authorization,
        spaces,
        reconciliation,
        memberships
    );

    @Test
    void binds_single_project_access_to_the_current_mobile_project() {
        arrangeProject(503L, "P503", "项目 503", true);

        var access = guard.require(current(503L), 503L, MobileMessagingAccessGuard.Action.VIEW);

        assertThat(access.project().projectId()).isEqualTo("503");
        assertThat(access.context().userId()).isEqualTo(42L);
        assertThat(access.context().memberId()).isEqualTo(88L);
        assertThat(access.context().memberAuthVersion()).isEqualTo(7L);
        verify(authorization).requireAllowed(
            42L,
            503L,
            "CHAT:VIEW:PROJECT",
            "PROJECT"
        );
    }

    @Test
    void rejects_a_cross_project_url_before_loading_any_resource() {
        assertThatThrownBy(
            () -> guard.require(current(503L), 504L, MobileMessagingAccessGuard.Action.VIEW)
        )
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("MOBILE_MESSAGING_PROJECT_ACCESS_REVOKED");
    }

    @Test
    void maps_revoked_send_permission_to_a_stable_mobile_error() {
        arrangeProject(503L, "P503", "项目 503", true);
        org.mockito.Mockito.doThrow(new BusinessException(
            "CORE_PROJECT_PERMISSION_FORBIDDEN",
            "forbidden",
            org.springframework.http.HttpStatus.FORBIDDEN
        )).when(authorization).requireAllowed(
            42L,
            503L,
            "CHAT:SEND:PROJECT",
            "PROJECT"
        );

        assertThatThrownBy(
            () -> guard.require(current(503L), 503L, MobileMessagingAccessGuard.Action.SEND)
        )
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("MOBILE_MESSAGING_SEND_FORBIDDEN");
    }

    @Test
    void server_side_cross_project_list_keeps_only_current_readable_collaboration_projects() {
        arrangeAccount();
        var p503 = project(503L, "P503", "项目 503");
        var p504 = project(504L, "P504", "项目 504");
        var p505 = project(505L, "P505", "项目 505");
        when(projectAccess.listAccessibleProjects(42L)).thenReturn(List.of(p503, p504, p505));
        when(authorization.listAllowedProjectIds(
            42L,
            List.of(503L, 504L, 505L),
            "CHAT:VIEW:PROJECT",
            "PROJECT"
        )).thenReturn(Set.of(503L, 505L));
        arrangeMembership(503L, true);
        arrangeMembership(505L, false);

        var projects = guard.listReadableProjects(current(503L));

        assertThat(projects).extracting(access -> access.project().projectId())
            .containsExactly("503");
    }

    private void arrangeProject(Long projectId, String code, String name, boolean activeSpace) {
        arrangeAccount();
        when(projectAccess.requireAccessibleProject(42L, projectId))
            .thenReturn(project(projectId, code, name));
        arrangeMembership(projectId, activeSpace);
    }

    private void arrangeMembership(Long projectId, boolean activeSpace) {
        when(spaces.findByProjectId(projectId)).thenReturn(activeSpace
            ? Optional.of(new ProjectSpace(
                projectId + 1,
                projectId,
                ProjectSpace.Status.ACTIVE,
                1L,
                Instant.parse("2026-07-31T00:00:00Z")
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
                Instant.parse("2026-07-31T00:00:00Z")
            ));
        }
    }

    private void arrangeAccount() {
        when(users.findById(42L)).thenReturn(Optional.of(new UserAccount(
            42L,
            "employee",
            "hash",
            "员工",
            "ACTIVE",
            UserAccountType.COMPANY,
            null,
            null,
            null,
            3L
        )));
    }

    private static AccessibleProject project(Long id, String code, String name) {
        return new AccessibleProject(
            id,
            code,
            name,
            "BUILDING",
            "ACTIVE",
            null,
            "PARTICIPANT",
            "参与者"
        );
    }

    private static CurrentMobileSession current(Long projectId) {
        return new CurrentMobileSession(
            new AuthenticatedPrincipal(42L, "employee", projectId, 3L),
            new MobileSessionIdentity(9L, "wx-device-1")
        );
    }
}
