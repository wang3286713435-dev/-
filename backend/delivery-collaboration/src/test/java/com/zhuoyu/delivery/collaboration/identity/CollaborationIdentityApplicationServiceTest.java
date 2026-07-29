package com.zhuoyu.delivery.collaboration.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.application.CollaborationApplicationService;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos.LaunchRequest;
import com.zhuoyu.delivery.collaboration.application.CollaborationTokenCodec;
import com.zhuoyu.delivery.collaboration.config.CollaborationIdentityProperties;
import com.zhuoyu.delivery.collaboration.identity.ProviderIdentityBindingApplicationService.VerifiedInvitation;
import com.zhuoyu.delivery.collaboration.identity.provider.WeChatMiniProgramClient;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class CollaborationIdentityApplicationServiceTest {

    @Test
    void realWechatIdentityFailsClosedAfterVerifiedInviteBecauseSidLessLaunchIsDisabled() {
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
        when(collaboration.issueLaunchForVerifiedUser(9L, 503L, new LaunchRequest("BIM", 12L)))
            .thenThrow(new BusinessException("FEATURE_DISABLED", "当前功能未开放", HttpStatus.FORBIDDEN));
        var service = new CollaborationIdentityApplicationService(
            wechat, bindings, collaboration, properties, tokenCodec, new PhoneNumberNormalizer()
        );

        assertThatThrownBy(() -> service.exchangeWechatCode(
            new IdentityDtos.WeChatCodeExchangeRequest("wx.login-code", "one-use-phone-code", "one-time-invite")
        ))
            .isInstanceOf(BusinessException.class)
            .satisfies(error -> assertThat(((BusinessException) error).getStatus()).isEqualTo(HttpStatus.FORBIDDEN))
            .extracting("code")
            .isEqualTo("FEATURE_DISABLED");
        verify(collaboration).issueLaunchForVerifiedUser(9L, 503L, new LaunchRequest("BIM", 12L));
    }
}
