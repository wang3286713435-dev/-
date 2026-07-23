package com.zhuoyu.delivery.mobile.auth;

import com.zhuoyu.delivery.collaboration.identity.provider.WeChatMiniProgramClient;
import org.springframework.stereotype.Component;

@Component
public class CollaborationWechatGateway implements MobileWechatGateway {

    private final WeChatMiniProgramClient client;

    public CollaborationWechatGateway(WeChatMiniProgramClient client) {
        this.client = client;
    }

    @Override
    public WechatIdentity exchangeCode(String code) {
        var identity = client.exchangeCode(code);
        return new WechatIdentity(identity.openId());
    }

    @Override
    public WechatPhone exchangePhoneCode(String phoneCode) {
        var phone = client.exchangePhoneCode(phoneCode);
        return new WechatPhone(phone.purePhoneNumber(), phone.countryCode());
    }
}
