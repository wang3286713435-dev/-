package com.zhuoyu.delivery.collaboration.project.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.membership.application.ProjectTeamReconciliationService;
import com.zhuoyu.delivery.collaboration.membership.application.ProjectTeamReconciliationService.ProjectReconciliationResult;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectMembershipRepository;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectRoleRepository;
import com.zhuoyu.delivery.collaboration.messaging.ProjectDiscussionInitializer;
import com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace;
import com.zhuoyu.delivery.collaboration.project.gateway.CoreProjectMembershipSource;
import com.zhuoyu.delivery.collaboration.project.repository.ProjectSpaceRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ProjectSpaceInitializationServiceTest {

    @Mock
    private ProjectSpaceRepository projectSpaceRepository;

    @Mock
    private CoreProjectMembershipSource coreProjectMembershipSource;

    @Mock
    private ProjectRoleRepository projectRoleRepository;

    @Mock
    private ProjectTeamReconciliationService reconciliationService;

    @Mock
    private ProjectMembershipRepository projectMembershipRepository;

    @Mock
    private ProjectDiscussionInitializer discussionInitializer;

    @Test
    void repeatedInitializationByViewerReconcilesAuthoritativeTeamWithoutReseedingRoles() {
        Long projectId = 503L;
        Long actorUserId = 8L;
        ProjectSpace existing = activeSpace(projectId, 7L);
        when(coreProjectMembershipSource.hasActiveProjectAccess(projectId, actorUserId))
            .thenReturn(true, true);
        when(projectSpaceRepository.insertIfAbsent(projectId, actorUserId)).thenReturn(false);
        when(projectSpaceRepository.findByProjectIdForUpdate(projectId)).thenReturn(Optional.of(existing));
        when(reconciliationService.reconcileProject(projectId))
            .thenReturn(summary(3));
        when(projectMembershipRepository.findActiveByProjectAndUser(projectId, actorUserId))
            .thenReturn(Optional.of(activeMember(projectId, actorUserId)));
        var service = service();

        ProjectSpaceInitializationResult result = service.initialize(projectId, actorUserId);

        assertThat(result).isEqualTo(new ProjectSpaceInitializationResult(existing, false, 3));
        verify(projectRoleRepository, never()).seedDefaults(projectId, existing.initializedBy());
        verify(reconciliationService).reconcileProject(projectId);
        verify(discussionInitializer).ensure(projectId, 88L);
    }

    @Test
    void firstInitializationAllowsAnyActiveCompanyMemberAndAttributesSystemRolesToInitializer() {
        Long projectId = 503L;
        Long actorUserId = 8L;
        ProjectSpace created = activeSpace(projectId, actorUserId);
        when(coreProjectMembershipSource.hasActiveProjectAccess(projectId, actorUserId))
            .thenReturn(true, true);
        when(projectSpaceRepository.insertIfAbsent(projectId, actorUserId)).thenReturn(true);
        when(projectSpaceRepository.findByProjectIdForUpdate(projectId)).thenReturn(Optional.of(created));
        when(reconciliationService.reconcileProject(projectId))
            .thenReturn(summary(3));
        when(projectMembershipRepository.findActiveByProjectAndUser(projectId, actorUserId))
            .thenReturn(Optional.of(activeMember(projectId, actorUserId)));
        var service = service();

        ProjectSpaceInitializationResult result = service.initialize(projectId, actorUserId);

        assertThat(result).isEqualTo(new ProjectSpaceInitializationResult(created, true, 3));
        verify(projectRoleRepository).seedDefaults(projectId, created.initializedBy());
        verify(reconciliationService).reconcileProject(projectId);
        verify(discussionInitializer).ensure(projectId, 88L);
    }

    @Test
    void rechecksProjectAccessAfterTakingProjectLockBeforeSeedingOrReconciling() {
        Long projectId = 503L;
        Long actorUserId = 8L;
        ProjectSpace created = activeSpace(projectId, actorUserId);
        when(coreProjectMembershipSource.hasActiveProjectAccess(projectId, actorUserId))
            .thenReturn(true, false);
        when(projectSpaceRepository.insertIfAbsent(projectId, actorUserId)).thenReturn(true);
        when(projectSpaceRepository.findByProjectIdForUpdate(projectId)).thenReturn(Optional.of(created));
        var service = service();

        assertThatThrownBy(() -> service.initialize(projectId, actorUserId))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode()).isEqualTo("COLLAB_PROJECT_ACCESS_REQUIRED")
            );
        verify(projectRoleRepository, never()).seedDefaults(projectId, created.initializedBy());
        verify(reconciliationService, never()).reconcileProject(projectId);
    }

    private ProjectSpaceInitializationService service() {
        return new ProjectSpaceInitializationService(
            projectSpaceRepository,
            coreProjectMembershipSource,
            projectRoleRepository,
            reconciliationService,
            projectMembershipRepository,
            discussionInitializer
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

    private static ProjectReconciliationResult summary(int authoritativeMemberCount) {
        return new ProjectReconciliationResult(
            authoritativeMemberCount,
            0,
            0,
            0,
            0,
            false
        );
    }

    private static ProjectMembership activeMember(Long projectId, Long userId) {
        return ProjectMembership.activeInternal(88L, projectId, userId, userId);
    }
}
