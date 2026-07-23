package com.zhuoyu.delivery.mobile.security;

import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

@Component
public class MobilePrincipalAccessor {

    public CurrentMobileSession requireCurrent() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null
            || !(authentication.getPrincipal() instanceof AuthenticatedPrincipal principal)
            || !(authentication.getDetails() instanceof MobileSessionIdentity session)) {
            throw new BusinessException("MOBILE_AUTH_REQUIRED", "请使用移动端会话登录", HttpStatus.UNAUTHORIZED);
        }
        return new CurrentMobileSession(principal, session);
    }

    public record CurrentMobileSession(AuthenticatedPrincipal principal, MobileSessionIdentity session) {
    }
}
