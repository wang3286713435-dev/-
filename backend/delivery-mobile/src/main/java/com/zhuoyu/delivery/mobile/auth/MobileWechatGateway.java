package com.zhuoyu.delivery.mobile.auth;

public interface MobileWechatGateway {

    WechatIdentity exchangeCode(String code);

    WechatPhone exchangePhoneCode(String phoneCode);

    record WechatIdentity(String openId) {
    }

    record WechatPhone(String purePhoneNumber, String countryCode) {
    }
}
