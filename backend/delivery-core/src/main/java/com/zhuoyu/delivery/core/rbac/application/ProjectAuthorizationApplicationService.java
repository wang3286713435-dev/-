package com.zhuoyu.delivery.core.rbac.application;

import com.zhuoyu.delivery.core.rbac.domain.ScopedPermissionGrant;
import com.zhuoyu.delivery.core.rbac.repository.PermissionRepository;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class ProjectAuthorizationApplicationService implements AuthorizationGateway {

    private static final Set<String> SUPPORTED_SCOPES = Set.of(
        "SELF", "UNIT", "DISCIPLINE", "SHARED", "PROJECT"
    );

    private static final Set<String> MEMBER_PERMISSIONS = Set.of(
        "CORE_PROJECT_SWITCH", "DATA_STEWARD_ASSET_READ", "DATA_STEWARD_FILE_READ",
        "DATA_STEWARD_FILE_PREVIEW", "DATA_STEWARD_FILE_DOWNLOAD", "DATA_STEWARD_MODEL_READ",
        "DATA_STEWARD_FIELD_UPLOAD",
        "COLLAB:ENTER:PROJECT", "TEAM:VIEW:PROJECT",
        "CHAT:VIEW:PROJECT", "CHAT:SEND:PROJECT", "CHAT:MENTION:PROJECT",
        "FILE:LIST:PROJECT", "FILE:VIEW:PROJECT", "FILE:DOWNLOAD:PROJECT", "FILE:SHARE:PROJECT",
        "BIM:LIST:PROJECT", "BIM:VIEW_METADATA:PROJECT", "BIM:VIEW_LIGHTWEIGHT:PROJECT",
        "BIM:DOWNLOAD_IFC:PROJECT", "BIM:DOWNLOAD_RVT:PROJECT",
        "DRAWING:VIEW:PROJECT", "DRAWING:DOWNLOAD:PROJECT",
        "FILE:UPLOAD", "FILE:UPLOAD_VERSION", "FILE:CREATE_DIR", "FILE:COPY", "FILE:MOVE",
        "FILE:RENAME", "FILE:SWITCH_CURRENT", "FILE:TRASH", "FILE:RESTORE", "FILE:ZIP");

    private final boolean simpleProjectMembership;
    private final PermissionRepository repository;
    private final SystemRoleApplicationService systemRoles;

    public ProjectAuthorizationApplicationService(
        PermissionRepository repository,
        SystemRoleApplicationService systemRoles
    ) {
        this(repository, systemRoles, false);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public ProjectAuthorizationApplicationService(PermissionRepository repository,
        SystemRoleApplicationService systemRoles,
        @org.springframework.beans.factory.annotation.Value("${delivery.authorization.simple-project-membership:false}") boolean simpleProjectMembership) {
        this.simpleProjectMembership = simpleProjectMembership;
        this.repository = repository;
        this.systemRoles = systemRoles;
    }

    @Override
    public boolean usesSimpleProjectMembership() { return simpleProjectMembership; }

    @Override
    public AuthorizationDecision authorize(
        Long userId,
        Long projectId,
        String permissionCode,
        String requestedDataScope
    ) {
        if (userId == null || userId <= 0) {
            return AuthorizationDecision.denied("CORE_ACCOUNT_INACTIVE", 0L);
        }
        String normalizedPermission = normalize(permissionCode);
        String normalizedScope = normalize(requestedDataScope);
        if (normalizedPermission.isEmpty() || !SUPPORTED_SCOPES.contains(normalizedScope)) {
            return AuthorizationDecision.denied("CORE_PROJECT_PERMISSION_FORBIDDEN", 0L);
        }
        EffectiveAuthorization effective = resolveEffectiveAuthorization(userId, projectId);
        if (effective.denialReason() != null) {
            return AuthorizationDecision.denied(effective.denialReason(), effective.authVersion());
        }
        if (effective.deniedPermissionCodes().contains(normalizedPermission)) {
            return AuthorizationDecision.denied(
                "CORE_PERMISSION_DENIED_BY_EXCEPTION",
                effective.authVersion()
            );
        }
        Set<String> effectiveScopes = effective.permissions().stream()
            .filter(permission -> permission.code().equals(normalizedPermission))
            .flatMap(permission -> permission.dataScopes().stream())
            .map(ProjectAuthorizationApplicationService::normalize)
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
        boolean allowed = effectiveScopes.stream()
            .anyMatch(grantedScope -> scopeAllows(grantedScope, normalizedScope));
        return allowed
            ? AuthorizationDecision.allowed(
                effectiveScopes,
                effective.authVersion(),
                effective.sourceSummary()
            )
            : AuthorizationDecision.denied(
                "CORE_PROJECT_PERMISSION_FORBIDDEN",
                effective.authVersion()
            );
    }

    @Override
    public List<ScopedPermissionGrant> listEffectivePermissions(Long userId, Long projectId) {
        return resolveEffectiveAuthorization(userId, projectId).permissions();
    }

    @Override
    public boolean isAllowed(Long userId, Long projectId, String permissionCode, String requestedScope) {
        return authorize(userId, projectId, permissionCode, requestedScope).allowed();
    }

    @Override
    public void requireAllowed(Long userId, Long projectId, String permissionCode, String requestedScope) {
        AuthorizationDecision decision = authorize(
            userId,
            projectId,
            permissionCode,
            requestedScope
        );
        if (!decision.allowed()) {
            throw new BusinessException(
                decision.reasonCode(),
                denialMessage(decision.reasonCode()),
                HttpStatus.FORBIDDEN
            );
        }
    }

    @Override
    public Set<Long> listAllowedProjectIds(
        Long userId,
        Collection<Long> projectIds,
        String permissionCode,
        String requestedScope
    ) {
        LinkedHashSet<Long> requestedProjectIds = new LinkedHashSet<>();
        if (projectIds != null) {
            projectIds.stream().filter(java.util.Objects::nonNull).forEach(requestedProjectIds::add);
        }
        if (simpleProjectMembership) {
            return requestedProjectIds.stream().filter(id -> authorize(userId, id, permissionCode, requestedScope).allowed())
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        }
        if (requestedProjectIds.isEmpty()) {
            return Set.of();
        }
        String normalizedPermission = normalize(permissionCode);
        String normalizedScope = normalize(requestedScope);
        if (normalizedPermission.isEmpty() || !SUPPORTED_SCOPES.contains(normalizedScope)) {
            return Set.of();
        }
        if (userId == null || repository.findActiveUserAuthVersion(userId).isEmpty()) {
            return Set.of();
        }
        if (systemRoles.isSuperAdmin(userId)) {
            if (!repository.existsActivePermission(normalizedPermission)) {
                return Set.of();
            }
            Set<Long> activeProjectIds = new HashSet<>(
                repository.findActiveProjectIds(List.copyOf(requestedProjectIds))
            );
            LinkedHashSet<Long> allowedProjectIds = new LinkedHashSet<>();
            requestedProjectIds.stream()
                .filter(activeProjectIds::contains)
                .forEach(allowedProjectIds::add);
            return Collections.unmodifiableSet(allowedProjectIds);
        }
        boolean companyManagement = systemRoles.isCompanyManagement(userId);
        Set<Long> deniedProjectIds = safeSet(repository.findDeniedProjectIds(
            userId,
            List.copyOf(requestedProjectIds),
            normalizedPermission
        ));
        if (companyManagement) {
            if (!repository.existsActivePermission(normalizedPermission)) {
                return Set.of();
            }
            Set<Long> activeProjectIds = new HashSet<>(
                repository.findActiveProjectIds(List.copyOf(requestedProjectIds))
            );
            LinkedHashSet<Long> allowedProjectIds = new LinkedHashSet<>();
            requestedProjectIds.stream()
                .filter(activeProjectIds::contains)
                .filter(projectId -> !deniedProjectIds.contains(projectId))
                .forEach(allowedProjectIds::add);
            return Collections.unmodifiableSet(allowedProjectIds);
        }
        Map<Long, List<String>> scopesByProject = repository.findEffectiveScopesByUserAndProjects(
            userId,
            List.copyOf(requestedProjectIds),
            normalizedPermission
        );
        LinkedHashSet<Long> allowedProjectIds = new LinkedHashSet<>();
        requestedProjectIds.forEach(projectId -> {
            if (deniedProjectIds.contains(projectId)) {
                return;
            }
            boolean allowed = scopesByProject.getOrDefault(projectId, List.of()).stream()
                .map(ProjectAuthorizationApplicationService::normalize)
                .anyMatch(grantedScope -> scopeAllows(grantedScope, normalizedScope));
            if (allowed) {
                allowedProjectIds.add(projectId);
            }
        });
        return Collections.unmodifiableSet(allowedProjectIds);
    }

    @Override
    public Set<Long> listAllowedUserIds(
        Long projectId,
        Collection<Long> userIds,
        String permissionCode,
        String requestedScope
    ) {
        if (projectId == null || projectId <= 0) {
            return Set.of();
        }
        LinkedHashSet<Long> requestedUserIds = new LinkedHashSet<>();
        if (userIds != null) {
            userIds.stream().filter(java.util.Objects::nonNull).forEach(requestedUserIds::add);
        }
        if (simpleProjectMembership) {
            return requestedUserIds.stream().filter(id -> authorize(id, projectId, permissionCode, requestedScope).allowed())
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        }
        if (requestedUserIds.isEmpty()) {
            return Set.of();
        }
        String normalizedPermission = normalize(permissionCode);
        String normalizedScope = normalize(requestedScope);
        if (normalizedPermission.isEmpty() || !SUPPORTED_SCOPES.contains(normalizedScope)) {
            return Set.of();
        }
        Set<Long> allowed = new HashSet<>(repository.findAllowedUserIdsForProject(
            projectId,
            List.copyOf(requestedUserIds),
            normalizedPermission,
            normalizedScope
        ));
        LinkedHashSet<Long> ordered = new LinkedHashSet<>();
        requestedUserIds.stream().filter(allowed::contains).forEach(ordered::add);
        return Collections.unmodifiableSet(ordered);
    }

    private static <T> Set<T> safeSet(Set<T> values) {
        return values == null ? Set.of() : values;
    }

    private static boolean scopeAllows(String grantedScope, String requestedScope) {
        if ("PROJECT".equals(grantedScope)) {
            return true;
        }
        if (grantedScope.equals(requestedScope)) {
            return true;
        }
        return "SELF".equals(requestedScope)
            && List.of("UNIT", "DISCIPLINE", "SHARED").contains(grantedScope);
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    }

    private static String denialMessage(String reasonCode) {
        return switch (reasonCode) {
            case "CORE_ACCOUNT_INACTIVE" -> "当前账号已停用或不存在";
            case "CORE_PROJECT_ACCESS_DENIED_BY_EXCEPTION" ->
                "当前账号已被单独禁止访问该项目";
            case "CORE_PERMISSION_DENIED_BY_EXCEPTION" ->
                "当前账号已被单独禁止执行该功能";
            default -> "当前项目角色没有执行该操作的权限";
        };
    }

    private EffectiveAuthorization resolveEffectiveAuthorization(Long userId, Long projectId) {
        if (userId == null || userId <= 0) {
            return EffectiveAuthorization.denied(0L, "CORE_ACCOUNT_INACTIVE");
        }
        var authVersion = repository.findActiveUserAuthVersion(userId);
        if (authVersion.isEmpty()) {
            return EffectiveAuthorization.denied(0L, "CORE_ACCOUNT_INACTIVE");
        }
        if (projectId != null && (projectId <= 0 || !repository.isActiveProject(projectId))) {
            return EffectiveAuthorization.denied(
                authVersion.get(),
                "CORE_PROJECT_PERMISSION_FORBIDDEN"
            );
        }
        boolean superAdmin = systemRoles.isSuperAdmin(userId);
        if (superAdmin) {
            return EffectiveAuthorization.allowed(
                authVersion.get(),
                repository.findAllEffective(),
                Set.of("SUPER_ADMIN"),
                Set.of()
            );
        }
        if (simpleProjectMembership) {
            if (projectId == null || !repository.hasActiveProjectMembership(userId, projectId)
                || repository.isProjectDenied(userId, projectId)) {
                return EffectiveAuthorization.denied(authVersion.get(), "CORE_PROJECT_PERMISSION_FORBIDDEN");
            }
            Set<String> denied = new HashSet<>(safeSet(repository.findDeniedPermissionCodes(userId, projectId)));
            // Old DataHub and collaboration names describe the same read/download action.
            for (Set<String> aliases : List.of(
                Set.of("DATA_STEWARD_FILE_READ", "FILE:LIST:PROJECT", "FILE:VIEW:PROJECT"),
                Set.of("DATA_STEWARD_FILE_DOWNLOAD", "FILE:DOWNLOAD:PROJECT"))) {
                if (aliases.stream().anyMatch(denied::contains)) { denied.addAll(aliases); }
            }
            return EffectiveAuthorization.allowed(authVersion.get(), repository.findAllEffective().stream()
                .filter(grant -> MEMBER_PERMISSIONS.contains(grant.code()) && !denied.contains(grant.code()))
                .map(grant -> new ScopedPermissionGrant(grant.code(), grant.name(), List.of("PROJECT"))).toList(),
                Set.of("PROJECT_MEMBER"), denied);
        }
        boolean companyManagement = systemRoles.isCompanyManagement(userId);
        if (projectId != null && repository.isProjectDenied(userId, projectId)) {
            return EffectiveAuthorization.denied(
                authVersion.get(),
                "CORE_PROJECT_ACCESS_DENIED_BY_EXCEPTION"
            );
        }
        Set<String> deniedPermissionCodes = safeSet(
            repository.findDeniedPermissionCodes(userId, projectId)
        );
        List<ScopedPermissionGrant> granted;
        Set<String> sourceSummary;
        if (companyManagement) {
            granted = repository.findAllEffective();
            sourceSummary = Set.of("COMPANY_MANAGEMENT");
        } else if (projectId != null) {
            granted = repository.findEffectiveByUserAndProject(userId, projectId);
            sourceSummary = granted.isEmpty() ? Set.of() : Set.of("PROJECT_ROLE");
        } else {
            granted = List.of();
            sourceSummary = Set.of();
        }
        List<ScopedPermissionGrant> effectivePermissions = granted.stream()
            .filter(permission -> !deniedPermissionCodes.contains(permission.code()))
            .toList();
        return EffectiveAuthorization.allowed(
            authVersion.get(),
            effectivePermissions,
            sourceSummary,
            deniedPermissionCodes
        );
    }

    private record EffectiveAuthorization(
        long authVersion,
        List<ScopedPermissionGrant> permissions,
        Set<String> sourceSummary,
        Set<String> deniedPermissionCodes,
        String denialReason
    ) {
        private static EffectiveAuthorization allowed(
            long authVersion,
            List<ScopedPermissionGrant> permissions,
            Set<String> sourceSummary,
            Set<String> deniedPermissionCodes
        ) {
            return new EffectiveAuthorization(
                authVersion,
                List.copyOf(permissions),
                Set.copyOf(sourceSummary),
                Set.copyOf(deniedPermissionCodes),
                null
            );
        }

        private static EffectiveAuthorization denied(long authVersion, String reasonCode) {
            return new EffectiveAuthorization(
                authVersion,
                List.of(),
                Set.of(),
                Set.of(),
                reasonCode
            );
        }
    }
}
