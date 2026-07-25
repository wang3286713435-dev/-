package com.zhuoyu.delivery.core.auth.application;

import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

@Component
public class SecurityPrincipalAccessor {

    private final UserAccountRepository userAccountRepository;

    public SecurityPrincipalAccessor(UserAccountRepository userAccountRepository) {
        this.userAccountRepository = userAccountRepository;
    }

    public AuthenticatedPrincipal requireCurrentPrincipal() {
        return requireCurrentCompanyPrincipal();
    }

    public AuthenticatedPrincipal requireCurrentCompanyPrincipal() {
        CurrentIdentity identity = requireCurrentIdentity();
        if (identity.user().accountType() != UserAccountType.COMPANY) {
            throw new BusinessException(
                "CORE_AUTH_ACCOUNT_TYPE_FORBIDDEN",
                "协同外部账号只能使用项目协同平台",
                HttpStatus.FORBIDDEN
            );
        }
        return identity.principal();
    }

    /**
     * Validates only that the authenticated account exists and is active.
     * Collaboration callers must still validate their project-scoped session,
     * membership and permissions before using the returned identity.
     */
    public AuthenticatedPrincipal requireCurrentActivePrincipal() {
        return requireCurrentIdentity().principal();
    }

    private CurrentIdentity requireCurrentIdentity() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof AuthenticatedPrincipal principal)) {
            throw new BusinessException("CORE_AUTH_UNAUTHORIZED", "请先登录", HttpStatus.UNAUTHORIZED);
        }
        var user = userAccountRepository.findById(principal.userId())
            .orElseThrow(() -> new BusinessException("CORE_AUTH_UNAUTHORIZED", "当前用户不存在", HttpStatus.UNAUTHORIZED));
        if (!"ACTIVE".equalsIgnoreCase(user.status())) {
            throw new BusinessException("CORE_AUTH_DISABLED", "当前账号已停用", HttpStatus.FORBIDDEN);
        }
        if (!user.authVersion().equals(principal.authVersion())) {
            throw new BusinessException(
                "CORE_AUTH_SESSION_EXPIRED",
                "登录状态已失效，请重新登录",
                HttpStatus.UNAUTHORIZED
            );
        }
        return new CurrentIdentity(principal, user);
    }

    private record CurrentIdentity(AuthenticatedPrincipal principal, UserAccount user) {
    }
}
