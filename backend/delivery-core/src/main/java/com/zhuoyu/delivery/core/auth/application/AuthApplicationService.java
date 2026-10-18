package com.zhuoyu.delivery.core.auth.application;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.core.auth.domain.TokenClaims;
import com.zhuoyu.delivery.core.auth.domain.WebSession;
import com.zhuoyu.delivery.core.auth.dto.LoginRequest;
import com.zhuoyu.delivery.core.auth.dto.RefreshTokenRequest;
import com.zhuoyu.delivery.core.auth.dto.RegisterRequest;
import com.zhuoyu.delivery.core.auth.dto.RegisterResponse;
import com.zhuoyu.delivery.core.auth.dto.SessionTokenResponse;
import com.zhuoyu.delivery.core.auth.infrastructure.JwtTokenProvider;
import com.zhuoyu.delivery.core.auth.infrastructure.WebSessionSecrets;
import com.zhuoyu.delivery.core.auth.repository.WebSessionStore;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import io.jsonwebtoken.JwtException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthApplicationService {

    private final UserAccountRepository userAccountRepository;
    private final ProjectAccessApplicationService projectAccessApplicationService;
    private final JwtTokenProvider jwtTokenProvider;
    private final PasswordEncoder passwordEncoder;
    private final AuditLogApplicationService auditLogApplicationService;
    private final WebSessionStore webSessionStore;

    public AuthApplicationService(
        UserAccountRepository userAccountRepository,
        ProjectAccessApplicationService projectAccessApplicationService,
        JwtTokenProvider jwtTokenProvider,
        PasswordEncoder passwordEncoder,
        AuditLogApplicationService auditLogApplicationService,
        WebSessionStore webSessionStore
    ) {
        this.userAccountRepository = userAccountRepository;
        this.projectAccessApplicationService = projectAccessApplicationService;
        this.jwtTokenProvider = jwtTokenProvider;
        this.passwordEncoder = passwordEncoder;
        this.auditLogApplicationService = auditLogApplicationService;
        this.webSessionStore = webSessionStore;
    }

    @Transactional
    public RegisterResponse register(RegisterRequest request) {
        String phoneNumber = normalizePhoneNumber(request.phoneNumber());
        String username = normalizeOptionalUsername(request.username(), phoneNumber);
        userAccountRepository.findByUsername(username).ifPresent(existing -> {
            throw new BusinessException("CORE_AUTH_USERNAME_DUPLICATED", "用户名已存在", HttpStatus.CONFLICT);
        });
        userAccountRepository.findByUsername(phoneNumber).ifPresent(existing -> {
            throw new BusinessException("CORE_AUTH_PHONE_DUPLICATED", "手机号已注册", HttpStatus.CONFLICT);
        });
        userAccountRepository.findByPhoneNumber(phoneNumber).ifPresent(existing -> {
            throw new BusinessException("CORE_AUTH_PHONE_DUPLICATED", "手机号已注册", HttpStatus.CONFLICT);
        });
        String displayName = request.displayName().trim();
        String departmentName = request.departmentName() == null ? null : request.departmentName().trim();
        Long userId;
        try {
            userId = userAccountRepository.insertRegisteredEmployee(
                username,
                phoneNumber,
                passwordEncoder.encode(request.password()),
                displayName,
                departmentName
            );
        } catch (DuplicateKeyException exception) {
            throw new BusinessException("CORE_AUTH_ACCOUNT_DUPLICATED", "用户名或手机号已存在", HttpStatus.CONFLICT);
        }
        auditLogApplicationService.record(
            null,
            "core.auth.register",
            "USER",
            String.valueOf(userId),
            userId,
            Map.of("username", username, "phoneNumber", phoneNumber, "projectAuthorized", false)
        );
        return new RegisterResponse(userId, username, phoneNumber, displayName, departmentName, "ACTIVE", false);
    }

    @Transactional
    public SessionTokenResponse login(LoginRequest request) {
        String loginName = normalizeLoginName(request.username());
        var user = userAccountRepository.findByUsernameOrPhoneNumber(loginName)
            .orElseThrow(() -> new BusinessException("CORE_AUTH_INVALID_CREDENTIAL", "用户名或密码错误", HttpStatus.UNAUTHORIZED));
        if (!"ACTIVE".equalsIgnoreCase(user.status())) {
            throw new BusinessException("CORE_AUTH_DISABLED", "当前账号已停用", HttpStatus.FORBIDDEN);
        }
        if (!passwordEncoder.matches(request.password(), user.passwordHash())) {
            throw new BusinessException("CORE_AUTH_INVALID_CREDENTIAL", "用户名或密码错误", HttpStatus.UNAUTHORIZED);
        }
        requireCompanyAccount(user);
        List<com.zhuoyu.delivery.core.project.domain.AccessibleProject> projects =
            projectAccessApplicationService.listAccessibleProjects(user.id());
        Long currentProjectId = projects.isEmpty() ? null : projects.getFirst().id();
        user = requireLockedLoginCandidate(user);
        String sessionId = WebSessionSecrets.newSessionId();
        SessionTokenResponse response = jwtTokenProvider.issueTokens(
            user.id(),
            user.username(),
            currentProjectId,
            user.authVersion(),
            sessionId
        );
        webSessionStore.create(new WebSession(
            sessionId,
            user.id(),
            user.authVersion(),
            WebSessionSecrets.sha256Base64Url(response.refreshToken()),
            WebSession.ACTIVE,
            response.refreshTokenExpiresAt()
        ));
        userAccountRepository.updateLastLoginAt(user.id());
        auditLogApplicationService.record(
            currentProjectId,
            "core.auth.login",
            "USER",
            String.valueOf(user.id()),
            user.id(),
            Map.of("username", user.username())
        );
        return response;
    }

    private UserAccount requireLockedLoginCandidate(UserAccount authenticated) {
        UserAccount locked = userAccountRepository.findByIdForUpdate(authenticated.id())
            .orElseThrow(() -> new BusinessException(
                "CORE_AUTH_INVALID_CREDENTIAL",
                "用户名或密码错误",
                HttpStatus.UNAUTHORIZED
            ));
        if (!"ACTIVE".equalsIgnoreCase(locked.status())) {
            throw new BusinessException("CORE_AUTH_DISABLED", "当前账号已停用", HttpStatus.FORBIDDEN);
        }
        requireCompanyAccount(locked);
        if (!Objects.equals(locked.authVersion(), authenticated.authVersion())
            || !Objects.equals(locked.passwordHash(), authenticated.passwordHash())) {
            throw new BusinessException(
                "CORE_AUTH_INVALID_CREDENTIAL",
                "用户名或密码错误",
                HttpStatus.UNAUTHORIZED
            );
        }
        return locked;
    }

    @Transactional
    public SessionTokenResponse refresh(RefreshTokenRequest request) {
        TokenClaims claims;
        try {
            claims = jwtTokenProvider.parseRefreshToken(request.refreshToken());
        } catch (JwtException | IllegalArgumentException exception) {
            throw invalidRefreshToken();
        }
        String sessionId = claims.sessionId();
        if (sessionId == null || sessionId.isBlank()) {
            throw invalidRefreshToken();
        }
        Instant now = Instant.now();
        String presentedRefreshTokenHash = WebSessionSecrets.sha256Base64Url(request.refreshToken());
        WebSession session = webSessionStore.findActive(sessionId)
            .orElseThrow(this::invalidRefreshToken);
        if (
            !session.userId().equals(claims.userId())
            || !session.accountAuthVersion().equals(claims.authVersion())
            || !session.expiresAt().isAfter(now)
            || !WebSessionSecrets.constantTimeEquals(
                session.refreshTokenHash(),
                presentedRefreshTokenHash
            )
        ) {
            throw invalidRefreshToken();
        }
        var user = userAccountRepository.findById(claims.userId())
            .orElseThrow(() -> new BusinessException("CORE_AUTH_UNAUTHORIZED", "当前用户不存在", HttpStatus.UNAUTHORIZED));
        if (!"ACTIVE".equalsIgnoreCase(user.status())) {
            throw new BusinessException("CORE_AUTH_DISABLED", "当前账号已停用", HttpStatus.FORBIDDEN);
        }
        if (
            !user.authVersion().equals(claims.authVersion())
            || !user.authVersion().equals(session.accountAuthVersion())
        ) {
            throw new BusinessException(
                "CORE_AUTH_SESSION_EXPIRED",
                "登录状态已失效，请重新登录",
                HttpStatus.UNAUTHORIZED
            );
        }
        requireCompanyAccount(user);
        List<com.zhuoyu.delivery.core.project.domain.AccessibleProject> projects =
            projectAccessApplicationService.listAccessibleProjects(user.id());
        Long claimProjectId = claims.currentProjectId();
        Long projectId;
        if (projects.isEmpty()) {
            projectId = null;
        } else if (claimProjectId == null) {
            projectId = projects.getFirst().id();
        } else {
            projectId = projects.stream()
                .filter(project -> project.id().equals(claimProjectId))
                .findFirst()
                .map(com.zhuoyu.delivery.core.project.domain.AccessibleProject::id)
                .orElse(projects.getFirst().id());
        }
        SessionTokenResponse response = jwtTokenProvider.issueTokens(
            user.id(),
            user.username(),
            projectId,
            user.authVersion(),
            sessionId
        );
        String replacementRefreshTokenHash = WebSessionSecrets.sha256Base64Url(response.refreshToken());
        Instant rotationTime = Instant.now();
        if (!webSessionStore.rotateRefreshToken(
            sessionId,
            presentedRefreshTokenHash,
            replacementRefreshTokenHash,
            response.refreshTokenExpiresAt(),
            rotationTime
        )) {
            throw invalidRefreshToken();
        }
        return response;
    }

    @Transactional
    public SessionTokenResponse switchProject(
        AuthenticatedPrincipal principal,
        Long projectId,
        String refreshToken
    ) {
        var user = userAccountRepository.findById(principal.userId())
            .orElseThrow(() -> new BusinessException("CORE_AUTH_UNAUTHORIZED", "当前用户不存在", HttpStatus.UNAUTHORIZED));
        if (!"ACTIVE".equalsIgnoreCase(user.status())) {
            throw new BusinessException("CORE_AUTH_DISABLED", "当前账号已停用", HttpStatus.FORBIDDEN);
        }
        requireCompanyAccount(user);
        TokenClaims refreshClaims = parseRefreshTokenForProjectSwitch(refreshToken);
        Instant now = Instant.now();
        String sessionId = principal.sessionId();
        String presentedRefreshTokenHash = WebSessionSecrets.sha256Base64Url(refreshToken);
        WebSession session = requireCurrentWebSession(sessionId, user, now);
        if (
            !Objects.equals(principal.authVersion(), user.authVersion())
            || !Objects.equals(refreshClaims.userId(), principal.userId())
            || !Objects.equals(refreshClaims.authVersion(), principal.authVersion())
            || !Objects.equals(refreshClaims.sessionId(), sessionId)
            || !Objects.equals(refreshClaims.currentProjectId(), principal.currentProjectId())
            || !WebSessionSecrets.constantTimeEquals(
                session.refreshTokenHash(),
                presentedRefreshTokenHash
            )
        ) {
            throw invalidRefreshToken();
        }
        var project = projectAccessApplicationService.requireAccessibleProject(
            principal.userId(),
            projectId
        );
        SessionTokenResponse response = jwtTokenProvider.issueTokens(
            user.id(),
            user.username(),
            project.id(),
            user.authVersion(),
            sessionId
        );
        if (!webSessionStore.rotateRefreshToken(
            sessionId,
            presentedRefreshTokenHash,
            WebSessionSecrets.sha256Base64Url(response.refreshToken()),
            response.refreshTokenExpiresAt(),
            Instant.now()
        )) {
            throw invalidRefreshToken();
        }
        auditLogApplicationService.record(
            project.id(),
            "core.project.switch",
            "PROJECT",
            String.valueOf(project.id()),
            user.id(),
            Map.of("projectCode", project.code(), "projectName", project.name())
        );
        return response;
    }

    private TokenClaims parseRefreshTokenForProjectSwitch(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) {
            throw invalidRefreshToken();
        }
        try {
            return jwtTokenProvider.parseRefreshToken(refreshToken);
        } catch (JwtException | IllegalArgumentException exception) {
            throw invalidRefreshToken();
        }
    }

    private WebSession requireCurrentWebSession(
        String sessionId,
        UserAccount user,
        Instant now
    ) {
        if (sessionId == null || sessionId.isBlank()) {
            throw invalidRefreshToken();
        }
        WebSession session = webSessionStore.findActive(sessionId)
            .orElseThrow(this::invalidRefreshToken);
        if (
            !session.userId().equals(user.id())
            || !session.accountAuthVersion().equals(user.authVersion())
            || session.refreshTokenHash() == null
            || session.refreshTokenHash().isBlank()
            || !session.expiresAt().isAfter(now)
        ) {
            throw invalidRefreshToken();
        }
        return session;
    }

    @Transactional
    public void logout(Long userId, Long currentProjectId, String sessionId) {
        if (
            sessionId == null
            || sessionId.isBlank()
            || !webSessionStore.revokeCurrent(
                sessionId,
                userId,
                Instant.now(),
                "USER_LOGOUT"
            )
        ) {
            throw new BusinessException(
                "CORE_AUTH_INVALID_TOKEN",
                "登录状态无效或已退出",
                HttpStatus.UNAUTHORIZED
            );
        }
        auditLogApplicationService.record(
            currentProjectId,
            "core.auth.logout",
            "USER",
            String.valueOf(userId),
            userId,
            Map.of()
        );
    }

    private String normalizePhoneNumber(String phoneNumber) {
        return phoneNumber == null ? "" : phoneNumber.trim();
    }

    private void requireCompanyAccount(UserAccount user) {
        if (user.accountType() != UserAccountType.COMPANY) {
            throw new BusinessException(
                "CORE_AUTH_ACCOUNT_TYPE_FORBIDDEN",
                "协同外部账号只能使用项目协同平台",
                HttpStatus.FORBIDDEN
            );
        }
    }

    private String normalizeLoginName(String username) {
        return username == null ? "" : username.trim();
    }

    private String normalizeOptionalUsername(String username, String fallbackPhoneNumber) {
        if (username == null || username.isBlank()) {
            return fallbackPhoneNumber;
        }
        String normalized = username.trim();
        if (!normalized.matches("^[A-Za-z][A-Za-z0-9._-]{2,31}$")) {
            throw new BusinessException(
                "CORE_AUTH_USERNAME_INVALID",
                "用户名需以字母开头，支持字母、数字、点、下划线和短横线，长度 3-32 位",
                HttpStatus.BAD_REQUEST
            );
        }
        return normalized;
    }

    private BusinessException invalidRefreshToken() {
        return new BusinessException(
            "CORE_AUTH_INVALID_TOKEN",
            "refresh token 无效或已过期",
            HttpStatus.UNAUTHORIZED
        );
    }
}
