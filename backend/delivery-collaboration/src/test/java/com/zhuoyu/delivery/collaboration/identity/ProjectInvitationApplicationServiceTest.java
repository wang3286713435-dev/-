package com.zhuoyu.delivery.collaboration.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.application.CollaborationApplicationService;
import com.zhuoyu.delivery.collaboration.application.CollaborationApplicationService.WorkspaceAuthorization;
import com.zhuoyu.delivery.collaboration.application.CollaborationTokenCodec;
import com.zhuoyu.delivery.collaboration.identity.repository.ProjectInvitationRepository;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.project.domain.AccessibleProject;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ProjectInvitationApplicationServiceTest {

    @Test
    void projectAdminCreatesOneTimeInvitationForExistingProjectMember() {
        Instant now = Instant.parse("2026-07-13T06:00:00Z");
        CollaborationApplicationService collaboration = mock(CollaborationApplicationService.class);
        UserAccountRepository users = mock(UserAccountRepository.class);
        ProjectAccessApplicationService projectAccess = mock(ProjectAccessApplicationService.class);
        ProjectInvitationRepository invitations = mock(ProjectInvitationRepository.class);
        AccessibleProject project = project(7L, "PROJECT_ADMIN");
        when(collaboration.requireProjectAdminWorkspace(503L, "workspace-secret"))
            .thenReturn(new WorkspaceAuthorization(7L, project, now.plusSeconds(1800)));
        when(users.findByPhoneNumber("13800138000")).thenReturn(Optional.of(activeUser(9L)));
        when(projectAccess.requireAccessibleProject(9L, 503L)).thenReturn(project(9L, "DELIVERY_ENGINEER"));
        when(collaboration.resolveLaunchTarget(503L, "BIM", 12L))
            .thenReturn(new CollaborationApplicationService.ResolvedLaunchTarget("BIM", 12L, "/p/503/bim?jobId=12"));
        when(invitations.insert(any())).thenReturn(31L);
        var service = new ProjectInvitationApplicationService(
            collaboration,
            users,
            projectAccess,
            invitations,
            new CollaborationTokenCodec(),
            new ProviderSubjectHasher("test-subject-pepper"),
            new PhoneNumberNormalizer(),
            Clock.fixed(now, ZoneOffset.UTC)
        );

        var response = service.createInvitation(
            503L,
            "workspace-secret",
            new IdentityDtos.InvitationRequest("13800138000", "WECHAT_MINIPROGRAM", "BIM", 12L)
        );

        assertThat(response.invitationToken()).hasSize(43);
        assertThat(response.expiresAt()).isEqualTo(now.plusSeconds(1800));
        assertThat(response.entryPath())
            .isEqualTo("pages/viewer/index?invitationToken=" + response.invitationToken());
        ArgumentCaptor<ProjectInvitationRepository.NewInvitation> saved =
            ArgumentCaptor.forClass(ProjectInvitationRepository.NewInvitation.class);
        verify(invitations).insert(saved.capture());
        assertThat(saved.getValue().tokenHash()).hasSize(43).isNotEqualTo(response.invitationToken());
        assertThat(saved.getValue().provider()).isEqualTo(CollaborationIdentityProvider.WECHAT_MINIPROGRAM);
        assertThat(saved.getValue().targetUserId()).isEqualTo(9L);
        assertThat(saved.getValue().phoneHash()).isEqualTo(new ProviderSubjectHasher("test-subject-pepper")
            .hash("PHONE", "COLLABORATION_INVITATION", "+8613800138000"));
    }

    private AccessibleProject project(Long ignored, String roleCode) {
        return new AccessibleProject(503L, "CTOWER", "C塔项目", "BUILDING", "ACTIVE", "张经理",
            roleCode, roleCode);
    }

    private UserAccount activeUser(Long id) {
        return new UserAccount(id, "invitee", "hash", "受邀人", "ACTIVE", "13800138000", "项目部", null);
    }
}
