package com.zhuoyu.delivery.core.systemrole.application;

import com.zhuoyu.delivery.core.auth.application.UnifiedSessionRevocationService;
import com.zhuoyu.delivery.core.systemrole.repository.SystemRoleRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SystemRoleApplicationService {

    private final SystemRoleRepository repository;
    private final UnifiedSessionRevocationService sessionRevocations;

    public SystemRoleApplicationService(
        SystemRoleRepository repository,
        UnifiedSessionRevocationService sessionRevocations
    ) {
        this.repository = repository;
        this.sessionRevocations = sessionRevocations;
    }

    public boolean isSuperAdmin(Long userId) {
        return repository.hasActiveRole(userId, SystemRoleRepository.SUPER_ADMIN);
    }

    public boolean isCompanyManagement(Long userId) {
        return repository.hasEffectiveRole(userId, SystemRoleRepository.COMPANY_MANAGEMENT);
    }

    public void requireSuperAdmin(Long userId) {
        if (!isSuperAdmin(userId)) {
            throw new BusinessException(
                "CORE_SYSTEM_ROLE_MANAGE_FORBIDDEN",
                "仅超级管理员可执行该操作",
                HttpStatus.FORBIDDEN
            );
        }
    }

    public List<String> listSystemRoleCodes(Long userId) {
        return List.copyOf(repository.findActiveRoleCodes(userId));
    }

    @Transactional
    public List<String> updateSuperAdmin(
        Long operatorId,
        Long userId,
        boolean enabled,
        boolean confirmed
    ) {
        requireSuperAdmin(operatorId);
        if (!confirmed) {
            throw new BusinessException(
                "CORE_SYSTEM_ROLE_CONFIRMATION_REQUIRED",
                "修改系统角色需要明确确认",
                HttpStatus.BAD_REQUEST
            );
        }
        if (!repository.isActiveCompanyUser(userId)) {
            throw new BusinessException(
                "CORE_SYSTEM_ROLE_TARGET_INVALID",
                "系统角色只能授予启用中的公司员工",
                HttpStatus.BAD_REQUEST
            );
        }
        boolean changed;
        if (enabled) {
            changed = repository.grantSuperAdmin(userId, operatorId);
        } else {
            if (!repository.hasActiveRole(userId, SystemRoleRepository.SUPER_ADMIN)) {
                return listSystemRoleCodes(userId);
            }
            if (repository.countActiveRole(SystemRoleRepository.SUPER_ADMIN) <= 1) {
                throw new BusinessException(
                    "CORE_SUPER_ADMIN_LAST_ROLE_FORBIDDEN",
                    "必须至少保留一名启用中的超级管理员",
                    HttpStatus.CONFLICT
                );
            }
            changed = repository.revokeSuperAdminAndSystemProjectGrants(userId, operatorId);
        }
        if (changed) {
            sessionRevocations.revokeAllTerminals(
                userId,
                operatorId,
                "SYSTEM_ROLE_CHANGED"
            );
        }
        return listSystemRoleCodes(userId);
    }

    @Transactional
    public void grantActiveSuperAdminsToProject(Long projectId, Long operatorId) {
        repository.grantActiveSuperAdminsToProject(projectId, operatorId);
    }

    @Transactional
    public void invalidateAuthorizationSessions(Long userId, Long operatorId) {
        sessionRevocations.revokeAllTerminals(
            userId,
            operatorId,
            "PROJECT_ROLE_CHANGED"
        );
    }
}
