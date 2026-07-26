package com.zhuoyu.delivery.mobile.auth;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.http.HttpStatus;

final class MobilePasswordLoginFailure {

    static final String CODE = "MOBILE_AUTH_INVALID_CREDENTIAL";
    static final String MESSAGE = "账号无法登录，请确认账号密码和项目权限";

    private MobilePasswordLoginFailure() {
    }

    static BusinessException rejected() {
        return new BusinessException(CODE, MESSAGE, HttpStatus.UNAUTHORIZED);
    }
}
