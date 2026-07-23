package com.zhuoyu.delivery.mobile.security;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

@Component
public class MobilePrincipalAccessor {

    private final SecurityPrincipalAccessor principals;

    public MobilePrincipalAccessor(SecurityPrincipalAccessor principals) {
        this.principals = principals;
    }

    public CurrentMobileSession requireCurrent() {
        AuthenticatedPrincipal principal = principals.requireCurrentPrincipal();
        Object details = SecurityContextHolder.getContext().getAuthentication().getDetails();
        if (!(details instanceof MobileSessionIdentity session)) {
            throw new BusinessException("MOBILE_AUTH_REQUIRED", "请使用移动端会话登录", HttpStatus.UNAUTHORIZED);
        }
        return new CurrentMobileSession(principal, session);
    }

    public record CurrentMobileSession(AuthenticatedPrincipal principal, MobileSessionIdentity session) {
    }
}
