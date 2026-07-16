package com.zhuoyu.delivery.collaboration.project.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectRole;
import com.zhuoyu.delivery.collaboration.membership.domain.SystemRoleCode;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectMembershipRepository;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectRoleRepository;
import com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace;
import com.zhuoyu.delivery.collaboration.project.gateway.CoreProjectMembershipSource;
import com.zhuoyu.delivery.collaboration.project.gateway.CoreProjectMembershipSource.CoreProjectMemberRole;
import com.zhuoyu.delivery.collaboration.project.repository.ProjectSpaceRepository;
import java.time.Instant;
import java.util.List;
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
    private ProjectMembershipRepository projectMembershipRepository;

    @Mock
    private ProjectRoleRepository projectRoleRepository;

    @Test
    void repeatedInitializationReturnsExistingSpaceWithoutDuplicatingSeedData() {
        Long projectId = 503L;
        Long actorUserId = 7L;
        ProjectSpace existing = new ProjectSpace(
            31L,
            projectId,
            ProjectSpace.Status.ACTIVE,
            actorUserId,
            Instant.parse("2026-07-13T12:00:00Z")
        );
        when(coreProjectMembershipSource.isActiveProjectAdmin(projectId, actorUserId)).thenReturn(true);
        when(projectSpaceRepository.insertIfAbsent(projectId, actorUserId)).thenReturn(false);
        when(projectSpaceRepository.findByProjectId(projectId)).thenReturn(Optional.of(existing));
        var service = new ProjectSpaceInitializationService(
            projectSpaceRepository,
            coreProjectMembershipSource,
            projectMembershipRepository,
            projectRoleRepository
        );

        ProjectSpaceInitializationResult result = service.initialize(projectId, actorUserId);

        assertThat(result).isEqualTo(new ProjectSpaceInitializationResult(existing, false, 0));
        verify(projectRoleRepository, never()).seedDefaults(projectId, actorUserId);
        verify(coreProjectMembershipSource, never()).findActiveProjectMembers(projectId);
    }

    @Test
    void firstInitializationImportsExplicitAdminsAsOwnersAndAllOthersAsParticipants() {
        Long projectId = 503L;
        Long actorUserId = 7L;
        ProjectSpace created = new ProjectSpace(
            31L,
            projectId,
            ProjectSpace.Status.ACTIVE,
            actorUserId,
            Instant.parse("2026-07-13T12:00:00Z")
        );
        ProjectRole ownerRole = ProjectRole.system(41L, projectId, SystemRoleCode.PROJECT_OWNER);
        ProjectRole participantRole = ProjectRole.system(42L, projectId, SystemRoleCode.PARTICIPANT);
        ProjectMembership ownerMember = ProjectMembership.activeInternal(61L, projectId, 7L, actorUserId);
        ProjectMembership viewerMember = ProjectMembership.activeInternal(62L, projectId, 8L, actorUserId);
        ProjectMembership engineerMember = ProjectMembership.activeInternal(63L, projectId, 9L, actorUserId);
        when(coreProjectMembershipSource.isActiveProjectAdmin(projectId, actorUserId)).thenReturn(true);
        when(projectSpaceRepository.insertIfAbsent(projectId, actorUserId)).thenReturn(true);
        when(projectSpaceRepository.findByProjectId(projectId)).thenReturn(Optional.of(created));
        when(coreProjectMembershipSource.findActiveProjectMembers(projectId)).thenReturn(List.of(
            new CoreProjectMemberRole(7L, "DELIVERY_ENGINEER"),
            new CoreProjectMemberRole(7L, "PROJECT_ADMIN"),
            new CoreProjectMemberRole(8L, "PROJECT_VIEWER"),
            new CoreProjectMemberRole(9L, "DELIVERY_ENGINEER")
        ));
        when(projectRoleRepository.requireByCode(projectId, SystemRoleCode.PROJECT_OWNER.code()))
            .thenReturn(ownerRole);
        when(projectRoleRepository.requireByCode(projectId, SystemRoleCode.PARTICIPANT.code()))
            .thenReturn(participantRole);
        when(projectMembershipRepository.upsertActiveInternal(projectId, 7L, actorUserId)).thenReturn(ownerMember);
        when(projectMembershipRepository.upsertActiveInternal(projectId, 8L, actorUserId)).thenReturn(viewerMember);
        when(projectMembershipRepository.upsertActiveInternal(projectId, 9L, actorUserId)).thenReturn(engineerMember);
        var service = new ProjectSpaceInitializationService(
            projectSpaceRepository,
            coreProjectMembershipSource,
            projectMembershipRepository,
            projectRoleRepository
        );

        ProjectSpaceInitializationResult result = service.initialize(projectId, actorUserId);

        assertThat(result).isEqualTo(new ProjectSpaceInitializationResult(created, true, 3));
        verify(projectRoleRepository).seedDefaults(projectId, actorUserId);
        verify(projectMembershipRepository).upsertActiveInternal(projectId, 7L, actorUserId);
        verify(projectMembershipRepository).upsertActiveInternal(projectId, 8L, actorUserId);
        verify(projectMembershipRepository).upsertActiveInternal(projectId, 9L, actorUserId);
        verify(projectRoleRepository).assignIfAbsent(projectId, 61L, 41L, actorUserId);
        verify(projectRoleRepository).assignIfAbsent(projectId, 62L, 42L, actorUserId);
        verify(projectRoleRepository).assignIfAbsent(projectId, 63L, 42L, actorUserId);
    }
}
