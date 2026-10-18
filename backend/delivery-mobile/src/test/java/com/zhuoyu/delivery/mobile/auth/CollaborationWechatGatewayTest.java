package com.zhuoyu.delivery.mobile.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.identity.provider.WeChatMiniProgramClient;
import org.junit.jupiter.api.Test;

class CollaborationWechatGatewayTest {

    @Test
    void delegatesToTheExistingFailClosedWechatClient() {
        WeChatMiniProgramClient client = mock(WeChatMiniProgramClient.class);
        when(client.exchangeCode("code")).thenReturn(new WeChatMiniProgramClient.WeChatIdentity("openid-1"));
        when(client.exchangePhoneCode("phone-code"))
            .thenReturn(new WeChatMiniProgramClient.WeChatPhone("13800138000", "86"));
        CollaborationWechatGateway gateway = new CollaborationWechatGateway(client);

        assertThat(gateway.exchangeCode("code").openId()).isEqualTo("openid-1");
        assertThat(gateway.exchangePhoneCode("phone-code"))
            .isEqualTo(new MobileWechatGateway.WechatPhone("13800138000", "86"));
    }
}
