package com.zhuoyu.delivery.collaboration.identity;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Locale;
import org.springframework.http.HttpStatus;

public enum CollaborationIdentityProvider {
    WECOM,
    WECHAT_MINIPROGRAM;

    public static CollaborationIdentityProvider from(String value) {
        try {
            return valueOf(value == null ? "" : value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new BusinessException(
                "COLLABORATION_INVITATION_PROVIDER_INVALID",
                "不支持的协同身份类型",
                HttpStatus.BAD_REQUEST
            );
        }
    }
}
