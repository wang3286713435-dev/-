package com.zhuoyu.delivery.core.rbac.application;

import com.zhuoyu.delivery.core.rbac.repository.PermissionRepository;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class PermissionApplicationService {

    private final PermissionRepository permissionRepository;
    private final AuthorizationGateway projectAuthorization;

    public PermissionApplicationService(
        PermissionRepository permissionRepository,
        AuthorizationGateway projectAuthorization
    ) {
        this.permissionRepository = permissionRepository;
        this.projectAuthorization = projectAuthorization;
    }

    public List<String> listPermissionCodes(Long userId, Long projectId) {
        return projectAuthorization.listEffectivePermissions(userId, projectId).stream()
            .map(permission -> permission.code())
            .toList();
    }

    public List<String> listPermissionCodes(Long userId) {
        if (projectAuthorization.usesSimpleProjectMembership()) { return listPermissionCodes(userId, null); }
        return permissionRepository.findByUser(userId).stream()
            .map(permission -> permission.code())
            .toList();
    }
}
