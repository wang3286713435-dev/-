package com.zhuoyu.delivery.collaboration.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.application.CollaborationApplicationService;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos.LaunchRequest;
import com.zhuoyu.delivery.collaboration.application.CollaborationTokenCodec;
import com.zhuoyu.delivery.collaboration.application.InMemoryCollaborationStore;
import com.zhuoyu.delivery.collaboration.config.CollaborationIdentityProperties;
import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.collaboration.identity.ProviderIdentityBindingApplicationService.VerifiedInvitation;
import com.zhuoyu.delivery.collaboration.identity.provider.WeComApiClient;
import com.zhuoyu.delivery.collaboration.identity.repository.ProjectInvitationRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class WeComIdentityApplicationServiceTest {

    @Test
    void oauthStateLocksInvitationThenFailsClosedBecauseSidLessLaunchIsDisabled() {
        Instant now = Instant.parse("2026-07-13T06:00:00Z");
        WeComApiClient wecom = mock(WeComApiClient.class);
        ProviderIdentityBindingApplicationService bindings = mock(ProviderIdentityBindingApplicationService.class);
        CollaborationApplicationService collaboration = mock(CollaborationApplicationService.class);
        ProjectInvitationRepository invitations = mock(ProjectInvitationRepository.class);
        InMemoryCollaborationStore store = new InMemoryCollaborationStore();
        CollaborationTokenCodec tokenCodec = new CollaborationTokenCodec();
        CollaborationIdentityProperties identityProperties = new CollaborationIdentityProperties();
        identityProperties.getWecom().setCorpId("corp-id-original-case");
        CollaborationProperties collaborationProperties = new CollaborationProperties();
        String rawInvite = "one-time-wecom-invite";
        String inviteHash = tokenCodec.sha256(rawInvite);
        when(invitations.findByTokenHash(inviteHash)).thenReturn(Optional.of(new ProjectInvitationRepository.ProjectInvitation(
            31L, 503L, 9L, "phone-hash", CollaborationIdentityProvider.WECOM,
            "BIM", 12L, "ISSUED", now.plusSeconds(1800), 7L
        )));
        when(wecom.authorizeUri(anyString())).thenAnswer(invocation -> URI.create(
            "https://open.weixin.qq.com/connect/oauth2/authorize?state=" + invocation.getArgument(0)
        ));
        when(wecom.exchangeCode("one-use-wecom-code"))
            .thenReturn(new WeComApiClient.WeComIdentity("wecom-user-id", "13800138000", 1));
        when(bindings.consumeHashedInvitation(
            CollaborationIdentityProvider.WECOM,
            "corp-id-original-case",
            "wecom-user-id",
            inviteHash,
            "13800138000"
        )).thenReturn(new VerifiedInvitation(9L, 503L, "BIM", 12L));
        when(collaboration.issueLaunchForVerifiedUser(9L, 503L, new LaunchRequest("BIM", 12L)))
            .thenThrow(new BusinessException("FEATURE_DISABLED", "当前功能未开放", HttpStatus.FORBIDDEN));
        var service = new WeComIdentityApplicationService(
            wecom, bindings, collaboration, invitations, store, tokenCodec,
            identityProperties, collaborationProperties, Clock.fixed(now, ZoneOffset.UTC)
        );

        assertThatThrownBy(() -> service.start(new IdentityDtos.WeComStartRequest(rawInvite, 503L, "BIM", 12L)))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_WECOM_STATE_INVALID");

        var start = service.start(new IdentityDtos.WeComStartRequest(rawInvite, null, null, null));
        assertThat(start.authorizeUri().toString()).contains("state=" + start.state());
        assertThat(start.expiresAt()).isEqualTo(now.plusSeconds(300));
        assertThat(store.consumeOAuthState(tokenCodec.sha256(start.state()), now)).get()
            .satisfies(state -> {
                assertThat(state.invitationTokenHash()).isEqualTo(inviteHash);
                assertThat(state.projectId()).isEqualTo(503L);
                assertThat(state.target()).isEqualTo("BIM");
                assertThat(state.jobId()).isEqualTo(12L);
            });

        // Recreate the one-use state because the explicit assertion above consumed it.
        start = service.start(new IdentityDtos.WeComStartRequest(rawInvite, null, null, null));
        String consumedState = start.state();
        assertThatThrownBy(() -> service.callback("one-use-wecom-code", consumedState, consumedState))
            .isInstanceOf(BusinessException.class)
            .satisfies(error -> assertThat(((BusinessException) error).getStatus()).isEqualTo(HttpStatus.FORBIDDEN))
            .extracting("code")
            .isEqualTo("FEATURE_DISABLED");
        verify(collaboration).issueLaunchForVerifiedUser(9L, 503L, new LaunchRequest("BIM", 12L));
        assertThatThrownBy(() -> service.callback("another-code", consumedState, consumedState))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_WECOM_STATE_INVALID");
    }
}
