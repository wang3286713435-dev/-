package com.zhuoyu.delivery.mobile.auth;

import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.project.domain.AccessibleProject;
import com.zhuoyu.delivery.core.rbac.application.PermissionApplicationService;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.mobile.api.MobileDtos.MobileSessionDto;
import com.zhuoyu.delivery.mobile.api.MobileDtos.PasswordLoginRequest;
import com.zhuoyu.delivery.mobile.security.MobileRequestGuard;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MobilePasswordAuthService {

    private static final String FIELD_UPLOAD_PERMISSION = "DATA_STEWARD_FIELD_UPLOAD";

    private final MobilePasswordCredentialVerifier credentials;
    private final ProjectAccessApplicationService projects;
    private final PermissionApplicationService permissions;
    private final MobileSessionService sessions;
    private final UserAccountRepository accounts;
    private final MobileRequestGuard requestGuard;

    public MobilePasswordAuthService(
        MobilePasswordCredentialVerifier credentials,
        ProjectAccessApplicationService projects,
        PermissionApplicationService permissions,
        MobileSessionService sessions,
        UserAccountRepository accounts,
        MobileRequestGuard requestGuard
    ) {
        this.credentials = credentials;
        this.projects = projects;
        this.permissions = permissions;
        this.sessions = sessions;
        this.accounts = accounts;
        this.requestGuard = requestGuard;
    }

    @Transactional
    public MobileSessionDto login(PasswordLoginRequest request, String remoteAddress) {
        String rateKey = MobileRequestGuard.rateKey(remoteAddress, "password-login");
        String failureKey = MobileRequestGuard.rateKey(
            remoteAddress,
            normalizedLoginName(request.loginName())
        );
        return requestGuard.execute(
            MobileRequestGuard.Operation.PASSWORD_LOGIN,
            rateKey,
            failureKey,
            null,
            () -> authenticateAndIssue(request),
            session -> new MobileRequestGuard.AuditAttribution(
                session.employeeId(),
                session.currentProjectId()
            )
        );
    }

    private MobileSessionDto authenticateAndIssue(PasswordLoginRequest request) {
        var authenticated = credentials.verify(request.loginName(), request.password());
        Long currentProjectId = firstUploadProject(authenticated.id());
        if (currentProjectId == null) {
            throw MobilePasswordLoginFailure.rejected();
        }
        var employee = accounts.findByIdForUpdate(authenticated.id())
            .filter(locked -> sameAuthenticatedAccount(authenticated, locked))
            .orElseThrow(MobilePasswordLoginFailure::rejected);
        MobileSessionDto session = sessions.issue(employee.id(), request.device(), currentProjectId);
        accounts.updateLastLoginAt(employee.id());
        return session;
    }

    private boolean sameAuthenticatedAccount(
        UserAccount authenticated,
        UserAccount locked
    ) {
        return "ACTIVE".equalsIgnoreCase(locked.status())
            && locked.accountType() == UserAccountType.COMPANY
            && Objects.equals(locked.id(), authenticated.id())
            && Objects.equals(locked.authVersion(), authenticated.authVersion())
            && Objects.equals(locked.passwordHash(), authenticated.passwordHash());
    }

    private String normalizedLoginName(String loginName) {
        return loginName == null ? "anonymous" : loginName.trim().toLowerCase(Locale.ROOT);
    }

    private Long firstUploadProject(Long employeeId) {
        List<AccessibleProject> accessible = projects.listAccessibleProjects(employeeId);
        if (accessible == null || accessible.isEmpty()) {
            return null;
        }
        Set<Long> checkedProjects = new LinkedHashSet<>();
        for (AccessibleProject project : accessible) {
            if (project == null
                || project.id() == null
                || !"ACTIVE".equalsIgnoreCase(project.status())
                || !checkedProjects.add(project.id())) {
                continue;
            }
            List<String> granted = permissions.listPermissionCodes(employeeId, project.id());
            if (granted != null && granted.contains(FIELD_UPLOAD_PERMISSION)) {
                return project.id();
            }
        }
        return null;
    }
}
