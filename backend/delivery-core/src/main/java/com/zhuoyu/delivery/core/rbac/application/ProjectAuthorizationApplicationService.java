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
public class ProjectAuthorizationApplicationService {

    private static final Set<String> SUPPORTED_SCOPES = Set.of(
        "SELF", "UNIT", "DISCIPLINE", "SHARED", "PROJECT"
    );

    private final PermissionRepository repository;
    private final SystemRoleApplicationService systemRoles;

    public ProjectAuthorizationApplicationService(
        PermissionRepository repository,
        SystemRoleApplicationService systemRoles
    ) {
        this.repository = repository;
        this.systemRoles = systemRoles;
    }

    public List<ScopedPermissionGrant> listEffectivePermissions(Long userId, Long projectId) {
        if (systemRoles.isSuperAdmin(userId)) {
            if (!repository.isActiveProject(projectId)) {
                return List.of();
            }
            return repository.findAllEffective();
        }
        boolean companyManagement = systemRoles.isCompanyManagement(userId);
        if ((companyManagement && !repository.isActiveProject(projectId))
            || repository.isProjectDenied(userId, projectId)) {
            return List.of();
        }
        Set<String> deniedPermissionCodes = safeSet(
            repository.findDeniedPermissionCodes(userId, projectId)
        );
        List<ScopedPermissionGrant> granted = companyManagement
            ? repository.findAllEffective()
            : repository.findEffectiveByUserAndProject(userId, projectId);
        return granted.stream()
            .filter(permission -> !deniedPermissionCodes.contains(permission.code()))
            .toList();
    }

    public boolean isAllowed(Long userId, Long projectId, String permissionCode, String requestedScope) {
        String normalizedPermission = normalize(permissionCode);
        String normalizedScope = normalize(requestedScope);
        return listEffectivePermissions(userId, projectId).stream()
            .filter(permission -> permission.code().equals(normalizedPermission))
            .flatMap(permission -> permission.dataScopes().stream())
            .map(ProjectAuthorizationApplicationService::normalize)
            .anyMatch(grantedScope -> scopeAllows(grantedScope, normalizedScope));
    }

    public void requireAllowed(Long userId, Long projectId, String permissionCode, String requestedScope) {
        if (!isAllowed(userId, projectId, permissionCode, requestedScope)) {
            throw new BusinessException(
                "CORE_PROJECT_PERMISSION_FORBIDDEN",
                "当前项目角色没有执行该操作的权限",
                HttpStatus.FORBIDDEN
            );
        }
    }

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
        if (requestedProjectIds.isEmpty()) {
            return Set.of();
        }
        String normalizedPermission = normalize(permissionCode);
        String normalizedScope = normalize(requestedScope);
        if (normalizedPermission.isEmpty() || !SUPPORTED_SCOPES.contains(normalizedScope)) {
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
}
