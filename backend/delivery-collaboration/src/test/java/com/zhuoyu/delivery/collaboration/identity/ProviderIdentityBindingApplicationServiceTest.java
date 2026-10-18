package com.zhuoyu.delivery.collaboration.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.application.CollaborationTokenCodec;
import com.zhuoyu.delivery.collaboration.identity.repository.ProjectInvitationRepository;
import com.zhuoyu.delivery.collaboration.identity.repository.ProviderIdentityBindingRepository;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.project.domain.AccessibleProject;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ProviderIdentityBindingApplicationServiceTest {

    private static final Instant NOW = Instant.parse("2026-07-13T06:00:00Z");

    @Test
    void locksConsumesAndBindsInvitationWithoutStoringRawProviderSubject() {
        ProjectInvitationRepository invitations = mock(ProjectInvitationRepository.class);
        ProviderIdentityBindingRepository bindings = mock(ProviderIdentityBindingRepository.class);
        UserAccountRepository users = mock(UserAccountRepository.class);
        ProjectAccessApplicationService projectAccess = mock(ProjectAccessApplicationService.class);
        CollaborationTokenCodec tokenCodec = new CollaborationTokenCodec();
        String rawInvitation = "one-time-invitation";
        when(invitations.findForUpdate(tokenCodec.sha256(rawInvitation))).thenReturn(Optional.of(invitation("ISSUED")));
        when(bindings.find(any(), any(), any())).thenReturn(Optional.empty());
        when(bindings.findByUser(any(), any(), any())).thenReturn(Optional.empty());
        when(users.findById(9L)).thenReturn(Optional.of(activeUser()));
        when(projectAccess.requireAccessibleProject(9L, 503L)).thenReturn(project());
        when(invitations.markConsumed(31L, expectedSubjectHash(), NOW)).thenReturn(true);
        var service = service(invitations, bindings, users, projectAccess, tokenCodec);

        var verified = service.consumeHashedInvitation(
            CollaborationIdentityProvider.WECHAT_MINIPROGRAM,
            "wx-app-id-original-case",
            "raw-openid-never-store",
            tokenCodec.sha256(rawInvitation),
            "+8613800138000"
        );

        assertThat(verified.userId()).isEqualTo(9L);
        assertThat(verified.projectId()).isEqualTo(503L);
        assertThat(verified.target()).isEqualTo("BIM");
        ArgumentCaptor<ProviderIdentityBindingRepository.NewBinding> saved =
            ArgumentCaptor.forClass(ProviderIdentityBindingRepository.NewBinding.class);
        verify(bindings).insert(saved.capture());
        assertThat(saved.getValue().provider()).isEqualTo(CollaborationIdentityProvider.WECHAT_MINIPROGRAM);
        assertThat(saved.getValue().tenantKey()).isEqualTo("wx-app-id-original-case");
        assertThat(saved.getValue().subjectHash()).isEqualTo(expectedSubjectHash());
        assertThat(saved.getValue().subjectHash()).doesNotContain("raw-openid-never-store");
        verify(invitations).markConsumed(31L, expectedSubjectHash(), NOW);
    }

    @Test
    void rejectsAlreadyConsumedInvitationBeforeIssuingAnotherIdentity() {
        ProjectInvitationRepository invitations = mock(ProjectInvitationRepository.class);
        ProviderIdentityBindingRepository bindings = mock(ProviderIdentityBindingRepository.class);
        UserAccountRepository users = mock(UserAccountRepository.class);
        ProjectAccessApplicationService projectAccess = mock(ProjectAccessApplicationService.class);
        CollaborationTokenCodec tokenCodec = new CollaborationTokenCodec();
        when(invitations.findForUpdate(tokenCodec.sha256("replayed"))).thenReturn(Optional.of(invitation("CONSUMED")));
        var service = service(invitations, bindings, users, projectAccess, tokenCodec);

        assertThatThrownBy(() -> service.consumeInvitation(
            CollaborationIdentityProvider.WECHAT_MINIPROGRAM,
            "wx-app-id-original-case",
            "raw-openid-never-store",
            "replayed"
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_INVITATION_INVALID");
    }

    @Test
    void wecomProfilePhoneMustMatchInvitationTargetWhenProviderReturnsMobile() {
        ProjectInvitationRepository invitations = mock(ProjectInvitationRepository.class);
        ProviderIdentityBindingRepository bindings = mock(ProviderIdentityBindingRepository.class);
        UserAccountRepository users = mock(UserAccountRepository.class);
        ProjectAccessApplicationService projectAccess = mock(ProjectAccessApplicationService.class);
        CollaborationTokenCodec tokenCodec = new CollaborationTokenCodec();
        String tokenHash = tokenCodec.sha256("wecom-invite");
        when(invitations.findForUpdate(tokenHash)).thenReturn(Optional.of(invitation(
            "ISSUED", CollaborationIdentityProvider.WECOM
        )));
        when(users.findById(9L)).thenReturn(Optional.of(activeUser()));
        when(projectAccess.requireAccessibleProject(9L, 503L)).thenReturn(project());
        var service = service(invitations, bindings, users, projectAccess, tokenCodec);

        assertThatThrownBy(() -> service.consumeHashedInvitation(
            CollaborationIdentityProvider.WECOM,
            "corp-id-original-case",
            "wecom-user-id",
            tokenHash,
            "13900139000"
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_INVITATION_PHONE_MISMATCH");
    }

    @Test
    void wecomCanCreateFirstBindingFromExactVerifiedPhoneWithoutInvitation() {
        ProjectInvitationRepository invitations = mock(ProjectInvitationRepository.class);
        ProviderIdentityBindingRepository bindings = mock(ProviderIdentityBindingRepository.class);
        UserAccountRepository users = mock(UserAccountRepository.class);
        ProjectAccessApplicationService projectAccess = mock(ProjectAccessApplicationService.class);
        CollaborationTokenCodec tokenCodec = new CollaborationTokenCodec();
        String subjectHash = new ProviderSubjectHasher("test-subject-pepper")
            .hash("WECOM", "corp-id-original-case", "wecom-user-id");
        when(bindings.find(CollaborationIdentityProvider.WECOM, "corp-id-original-case", subjectHash))
            .thenReturn(Optional.empty());
        when(users.findByPhoneNumber("13800138000")).thenReturn(Optional.of(activeUser()));
        when(bindings.findByUser(CollaborationIdentityProvider.WECOM, "corp-id-original-case", 9L))
            .thenReturn(Optional.empty());
        when(users.findById(9L)).thenReturn(Optional.of(activeUser()));
        when(projectAccess.requireAccessibleProject(9L, 503L)).thenReturn(project());
        var service = service(invitations, bindings, users, projectAccess, tokenCodec);

        assertThat(service.resolveOrBindWeComIdentity(
            "corp-id-original-case", "wecom-user-id", "+8613800138000", 503L
        )).isEqualTo(9L);

        ArgumentCaptor<ProviderIdentityBindingRepository.NewBinding> saved =
            ArgumentCaptor.forClass(ProviderIdentityBindingRepository.NewBinding.class);
        verify(bindings).insert(saved.capture());
        assertThat(saved.getValue().boundVia()).isEqualTo("PHONE_MATCH");
        assertThat(saved.getValue().subjectHash()).isEqualTo(subjectHash);
    }

    @Test
    void wecomInvitationCannotCreateFirstBindingWhenContactApiOmitsMobile() {
        ProjectInvitationRepository invitations = mock(ProjectInvitationRepository.class);
        ProviderIdentityBindingRepository bindings = mock(ProviderIdentityBindingRepository.class);
        UserAccountRepository users = mock(UserAccountRepository.class);
        ProjectAccessApplicationService projectAccess = mock(ProjectAccessApplicationService.class);
        CollaborationTokenCodec tokenCodec = new CollaborationTokenCodec();
        String tokenHash = tokenCodec.sha256("wecom-no-mobile");
        when(invitations.findForUpdate(tokenHash)).thenReturn(Optional.of(invitation(
            "ISSUED", CollaborationIdentityProvider.WECOM
        )));
        when(users.findById(9L)).thenReturn(Optional.of(activeUser()));
        when(projectAccess.requireAccessibleProject(9L, 503L)).thenReturn(project());
        when(bindings.find(any(), any(), any())).thenReturn(Optional.empty());
        when(bindings.findByUser(any(), any(), any())).thenReturn(Optional.empty());
        var service = service(invitations, bindings, users, projectAccess, tokenCodec);

        assertThatThrownBy(() -> service.consumeHashedInvitation(
            CollaborationIdentityProvider.WECOM,
            "corp-id-original-case",
            "wecom-user-id",
            tokenHash,
            null
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_WECOM_PHONE_REQUIRED");
    }

    private ProviderIdentityBindingApplicationService service(
        ProjectInvitationRepository invitations,
        ProviderIdentityBindingRepository bindings,
        UserAccountRepository users,
        ProjectAccessApplicationService projectAccess,
        CollaborationTokenCodec tokenCodec
    ) {
        return new ProviderIdentityBindingApplicationService(
            invitations,
            bindings,
            users,
            projectAccess,
            tokenCodec,
            new ProviderSubjectHasher("test-subject-pepper"),
            new PhoneNumberNormalizer(),
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
    }

    private ProjectInvitationRepository.ProjectInvitation invitation(String status) {
        return invitation(status, CollaborationIdentityProvider.WECHAT_MINIPROGRAM);
    }

    private ProjectInvitationRepository.ProjectInvitation invitation(
        String status,
        CollaborationIdentityProvider provider
    ) {
        return new ProjectInvitationRepository.ProjectInvitation(
            31L, 503L, 9L, expectedPhoneHash(), provider,
            "BIM", 12L, status, NOW.plusSeconds(900), 7L
        );
    }

    private String expectedSubjectHash() {
        return new ProviderSubjectHasher("test-subject-pepper").hash(
            "WECHAT_MINIPROGRAM", "wx-app-id-original-case", "raw-openid-never-store"
        );
    }

    private String expectedPhoneHash() {
        return new ProviderSubjectHasher("test-subject-pepper").hash(
            "PHONE", "COLLABORATION_INVITATION", "+8613800138000"
        );
    }

    private UserAccount activeUser() {
        return new UserAccount(9L, "invitee", "hash", "受邀人", "ACTIVE", "13800138000", "项目部", null);
    }

    private AccessibleProject project() {
        return new AccessibleProject(503L, "CTOWER", "C塔项目", "BUILDING", "ACTIVE", "张经理",
            "DELIVERY_ENGINEER", "参与人");
    }
}
