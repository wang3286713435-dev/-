package com.zhuoyu.delivery.core.rbac.application;

import com.zhuoyu.delivery.core.rbac.domain.ScopedPermissionGrant;
import com.zhuoyu.delivery.core.rbac.repository.PermissionRepository;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.List;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class ProjectAuthorizationApplicationService {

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
        return repository.findEffectiveByUserAndProject(userId, projectId);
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
