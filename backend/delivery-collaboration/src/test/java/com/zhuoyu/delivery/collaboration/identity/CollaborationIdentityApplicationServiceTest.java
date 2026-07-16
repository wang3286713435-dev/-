package com.zhuoyu.delivery.collaboration.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.application.CollaborationApplicationService;
import com.zhuoyu.delivery.collaboration.application.CollaborationApplicationService.IssuedLaunch;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos.LaunchRequest;
import com.zhuoyu.delivery.collaboration.application.CollaborationTokenCodec;
import com.zhuoyu.delivery.collaboration.config.CollaborationIdentityProperties;
import com.zhuoyu.delivery.collaboration.identity.ProviderIdentityBindingApplicationService.VerifiedInvitation;
import com.zhuoyu.delivery.collaboration.identity.provider.WeChatMiniProgramClient;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class CollaborationIdentityApplicationServiceTest {

    @Test
    void realWechatIdentityConsumesInviteThenReusesNormalLaunchChain() {
        WeChatMiniProgramClient wechat = mock(WeChatMiniProgramClient.class);
        ProviderIdentityBindingApplicationService bindings = mock(ProviderIdentityBindingApplicationService.class);
        CollaborationApplicationService collaboration = mock(CollaborationApplicationService.class);
        CollaborationIdentityProperties properties = new CollaborationIdentityProperties();
        properties.getWechat().setAppId("wx-app-id-original-case");
        when(wechat.exchangeCode("wx.login-code"))
            .thenReturn(new WeChatMiniProgramClient.WeChatIdentity("provider-openid"));
        when(wechat.exchangePhoneCode("one-use-phone-code"))
            .thenReturn(new WeChatMiniProgramClient.WeChatPhone("13800138000", "86"));
        CollaborationTokenCodec tokenCodec = new CollaborationTokenCodec();
        when(bindings.consumeHashedInvitation(
            CollaborationIdentityProvider.WECHAT_MINIPROGRAM,
            "wx-app-id-original-case",
            "provider-openid",
            tokenCodec.sha256("one-time-invite"),
            "+8613800138000"
        )).thenReturn(new VerifiedInvitation(9L, 503L, "BIM", 12L));
        Instant expiresAt = Instant.parse("2026-07-13T06:02:00Z");
        when(collaboration.issueLaunchForVerifiedUser(9L, 503L, new LaunchRequest("BIM", 12L)))
            .thenReturn(new IssuedLaunch("web-launch-id", expiresAt, "/p/503/bim?jobId=12"));
        var service = new CollaborationIdentityApplicationService(
            wechat, bindings, collaboration, properties, tokenCodec, new PhoneNumberNormalizer()
        );

        var response = service.exchangeWechatCode(
            new IdentityDtos.WeChatCodeExchangeRequest("wx.login-code", "one-use-phone-code", "one-time-invite")
        );

        assertThat(response.webViewLaunchId()).isEqualTo("web-launch-id");
        assertThat(response.expiresAt()).isEqualTo(expiresAt);
        verify(collaboration).issueLaunchForVerifiedUser(9L, 503L, new LaunchRequest("BIM", 12L));
    }
}
