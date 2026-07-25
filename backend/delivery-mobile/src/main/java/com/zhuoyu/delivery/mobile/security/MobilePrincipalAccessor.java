package com.zhuoyu.delivery.mobile.security;

import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

@Component
public class MobilePrincipalAccessor {

    private final UserAccountRepository userAccounts;

    public MobilePrincipalAccessor(UserAccountRepository userAccounts) {
        this.userAccounts = userAccounts;
    }

    public CurrentMobileSession requireCurrent() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null
            || !(authentication.getPrincipal() instanceof AuthenticatedPrincipal principal)
            || !(authentication.getDetails() instanceof MobileSessionIdentity session)) {
            throw new BusinessException(
                MobileAuthorizationErrorCodes.SESSION_EXPIRED,
                "移动会话已失效，请重新登录",
                HttpStatus.UNAUTHORIZED
            );
        }
        var account = userAccounts.findById(principal.userId())
            .orElseThrow(MobilePrincipalAccessor::sessionExpired);
        if (!"ACTIVE".equalsIgnoreCase(account.status())
            || account.accountType() != UserAccountType.COMPANY) {
            throw new BusinessException(
                MobileAuthorizationErrorCodes.ACCOUNT_DISABLED,
                "当前员工账号不可用",
                HttpStatus.FORBIDDEN
            );
        }
        if (!account.authVersion().equals(principal.authVersion())) {
            throw sessionExpired();
        }
        return new CurrentMobileSession(principal, session);
    }

    private static BusinessException sessionExpired() {
        return new BusinessException(
            MobileAuthorizationErrorCodes.SESSION_EXPIRED,
            "移动会话已失效，请重新登录",
            HttpStatus.UNAUTHORIZED
        );
    }

    public record CurrentMobileSession(AuthenticatedPrincipal principal, MobileSessionIdentity session) {
    }
}
