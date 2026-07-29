package com.zhuoyu.delivery.collaboration.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.config.CollaborationMessagingProperties;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectRole;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectMembershipRepository;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectRoleRepository;
import com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace;
import com.zhuoyu.delivery.collaboration.project.repository.ProjectSpaceRepository;
import com.zhuoyu.delivery.collaboration.security.CollaborationMessagingFeatureGate;
import com.zhuoyu.delivery.collaboration.session.repository.ArchivedProjectReadRepository;
import com.zhuoyu.delivery.collaboration.session.repository.JdbcWorkspaceSessionRepository;
import com.zhuoyu.delivery.collaboration.webauth.CollaborationWebAuthDtos;
import com.zhuoyu.delivery.core.auth.repository.WebSessionStore;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.project.domain.AccessibleProject;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

class CollaborationBoundWorkspaceTransactionServiceTest {

    private static final Instant NOW = Instant.parse("2026-07-28T06:00:00Z");

    @Test
    void ordinaryAndAtomicEntryUseSeparateProxyVisibleTransactionBoundaries() throws Exception {
        Transactional ordinary = CollaborationBoundWorkspaceTransactionService.class
            .getMethod(
                "enterPrepared",
                CollaborationBoundWorkspaceTransactionService.EntryCommand.class
            )
            .getAnnotation(Transactional.class);
        Transactional atomic = CollaborationBoundWorkspaceTransactionService.class
            .getMethod(
                "enterAtomically",
                CollaborationBoundWorkspaceTransactionService.EntryCommand.class
            )
            .getAnnotation(Transactional.class);

        assertThat(ordinary).isNotNull();
        assertThat(ordinary.propagation()).isEqualTo(Propagation.REQUIRED);
        assertThat(ordinary.isolation()).isEqualTo(Isolation.READ_COMMITTED);
        assertThat(atomic).isNotNull();
        assertThat(atomic.propagation()).isEqualTo(Propagation.MANDATORY);
    }

    @Test
    void ordinaryFinalGateReclaimsRootAndRereadsEveryAuthorizationRowBeforeUpsert() {
        WebSessionStore webSessions = mock(WebSessionStore.class);
        UserAccountRepository users = mock(UserAccountRepository.class);
        ProjectSpaceRepository projectSpaces = mock(ProjectSpaceRepository.class);
        ProjectAccessApplicationService projectAccess = mock(ProjectAccessApplicationService.class);
        ProjectMembershipRepository memberships = mock(ProjectMembershipRepository.class);
        ProjectRoleRepository roles = mock(ProjectRoleRepository.class);
        JdbcWorkspaceSessionRepository workspaces = mock(JdbcWorkspaceSessionRepository.class);
        ArchivedProjectReadRepository archived = mock(ArchivedProjectReadRepository.class);
        var messaging = new CollaborationMessagingProperties();
        messaging.setEnabled(true);
        var service = new CollaborationBoundWorkspaceTransactionService(
            webSessions,
            users,
            projectSpaces,
            projectAccess,
            memberships,
            roles,
            workspaces,
            archived,
            new CollaborationMessagingFeatureGate(messaging),
            new CollaborationTokenCodec(),
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
        var lobby = new CollaborationWebAuthDtos.LobbyUser(
            7L,
            UserAccountType.COMPANY,
            "sid-root",
            4L,
            NOW.plusSeconds(3600)
        );
        var account = new UserAccount(
            7L, "employee", "hash", "员工", "ACTIVE",
            UserAccountType.COMPANY, null, null, null, 4L
        );
        var project = new AccessibleProject(
            503L, "CT", "C塔", null, "ACTIVE", null, "PARTICIPANT", "参与人"
        );
        var member = new ProjectMembership(
            81L, 503L, 7L, null, ProjectMembership.MemberType.INTERNAL,
            ProjectMembership.Status.ACTIVE, 9L, null, NOW
        );
        var role = new ProjectRole(
            41L, 503L, "PARTICIPANT", "参与人", null,
            ProjectRole.Type.SYSTEM, ProjectRole.Status.ACTIVE
        );
        when(webSessions.claimIfActive("sid-root", 7L, 4L, NOW)).thenReturn(true);
        when(users.findById(7L)).thenReturn(Optional.of(account));
        when(projectSpaces.findByProjectId(503L)).thenReturn(Optional.of(
            new ProjectSpace(1L, 503L, ProjectSpace.Status.ACTIVE, 7L, NOW)
        ));
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project);
        when(memberships.findInternalByProjectAndUserForUpdate(503L, 7L))
            .thenReturn(Optional.of(member));
        when(roles.findActiveForMemberForUpdate(503L, 81L)).thenReturn(List.of(role));

        var response = service.enterPrepared(
            new CollaborationBoundWorkspaceTransactionService.EntryCommand(
                lobby, 503L, "/p/503/overview", false
            )
        );

        assertThat(response.projectId()).isEqualTo(503L);
        var order = inOrder(
            webSessions,
            users,
            projectSpaces,
            projectAccess,
            memberships,
            roles,
            workspaces
        );
        order.verify(webSessions).claimIfActive("sid-root", 7L, 4L, NOW);
        order.verify(users).findById(7L);
        order.verify(projectSpaces).findByProjectId(503L);
        order.verify(projectAccess).requireAccessibleProject(7L, 503L);
        order.verify(memberships).findInternalByProjectAndUserForUpdate(503L, 7L);
        order.verify(roles).findActiveForMemberForUpdate(503L, 81L);
        order.verify(workspaces).upsertBound(any());
    }
}
