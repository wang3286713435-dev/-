package com.zhuoyu.delivery.core.systemrole.application;

import com.zhuoyu.delivery.core.auth.application.UnifiedSessionRevocationService;
import com.zhuoyu.delivery.core.auth.application.AuthorizationMutationLockService;
import com.zhuoyu.delivery.core.systemrole.repository.SystemRoleRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Collection;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SystemRoleApplicationService {

    private final SystemRoleRepository repository;
    private final UnifiedSessionRevocationService sessionRevocations;
    private final AuthorizationMutationLockService authorizationLocks;

    public SystemRoleApplicationService(
        SystemRoleRepository repository,
        UnifiedSessionRevocationService sessionRevocations,
        AuthorizationMutationLockService authorizationLocks
    ) {
        this.repository = repository;
        this.sessionRevocations = sessionRevocations;
        this.authorizationLocks = authorizationLocks;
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

    public void requireManagement(Long userId) {
        if (!isSuperAdmin(userId) && !isCompanyManagement(userId)) {
            throw new BusinessException(
                "CORE_MANAGEMENT_ACCESS_FORBIDDEN",
                "仅公司管理层或超级管理员可执行该操作",
                HttpStatus.FORBIDDEN
            );
        }
    }

    public void requireCanManageEmployee(Long operatorId, Long targetUserId) {
        if (isSuperAdmin(operatorId)) {
            return;
        }
        if (!isCompanyManagement(operatorId)) {
            throw new BusinessException(
                "CORE_MANAGEMENT_ACCESS_FORBIDDEN",
                "仅公司管理层或超级管理员可执行该操作",
                HttpStatus.FORBIDDEN
            );
        }
        if (isSuperAdmin(targetUserId)) {
            throw new BusinessException(
                "CORE_MANAGEMENT_ROLE_CHANGE_FORBIDDEN",
                "公司管理层不能修改超级管理员账号",
                HttpStatus.FORBIDDEN
            );
        }
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void lockSuperAdminManagementWrite(
        Long operatorId,
        Collection<Long> targetUserIds
    ) {
        authorizationLocks.lockSuperAdminMutex();
        authorizationLocks.lockAllExistingProjectsForSuperAdminMutation();
        List<Long> userIds = java.util.stream.Stream.concat(
                java.util.stream.Stream.of(operatorId),
                targetUserIds == null
                    ? java.util.stream.Stream.empty()
                    : targetUserIds.stream()
            )
            .filter(java.util.Objects::nonNull)
            .distinct()
            .sorted()
            .toList();
        authorizationLocks.lockCompanyUsersForManagementMutation(userIds);
        requireSuperAdmin(operatorId);
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void lockManagementWrite(Long operatorId, Collection<Long> targetUserIds) {
        authorizationLocks.lockSuperAdminMutex();
        authorizationLocks.lockAllExistingProjectsForSuperAdminMutation();
        List<Long> targets = targetUserIds == null
            ? List.of()
            : targetUserIds.stream()
                .filter(java.util.Objects::nonNull)
                .distinct()
                .sorted()
                .toList();
        List<Long> lockedUsers = java.util.stream.Stream.concat(
                java.util.stream.Stream.of(operatorId),
                targets.stream()
            )
            .filter(java.util.Objects::nonNull)
            .distinct()
            .sorted()
            .toList();
        authorizationLocks.lockCompanyUsersForManagementMutation(lockedUsers);
        boolean superAdmin = isSuperAdmin(operatorId);
        if (!superAdmin) {
            if (!isCompanyManagement(operatorId)) {
                throw new BusinessException(
                    "CORE_MANAGEMENT_ACCESS_FORBIDDEN",
                    "仅公司管理层或超级管理员可执行该操作",
                    HttpStatus.FORBIDDEN
                );
            }
            boolean targetsSuperAdmin = targets.stream()
                .anyMatch(target -> repository.hasActiveRole(target, SystemRoleRepository.SUPER_ADMIN));
            if (targetsSuperAdmin) {
                throw new BusinessException(
                    "CORE_MANAGEMENT_ROLE_CHANGE_FORBIDDEN",
                    "公司管理层不能修改超级管理员账号",
                    HttpStatus.FORBIDDEN
                );
            }
        }
    }

    public List<String> listSystemRoleCodes(Long userId) {
        return List.copyOf(repository.findActiveRoleCodes(userId));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<String> updateSuperAdmin(
        Long operatorId,
        Long userId,
        boolean enabled,
        boolean confirmed
    ) {
        if (!confirmed) {
            throw new BusinessException(
                "CORE_SYSTEM_ROLE_CONFIRMATION_REQUIRED",
                "修改系统角色需要明确确认",
                HttpStatus.BAD_REQUEST
            );
        }
        authorizationLocks.lockSuperAdminMutex();
        List<Long> projectIds =
            authorizationLocks.lockAllActiveProjectsForSuperAdminMutation();
        Long projectAdminRoleId = repository.findProjectAdminRoleId();
        List<Long> lockedUsers = java.util.stream.Stream.of(operatorId, userId)
            .distinct()
            .sorted()
            .toList();
        authorizationLocks.lockUsersForSuperAdminMutation(lockedUsers);
        requireSuperAdmin(operatorId);
        authorizationLocks.lockSuperAdminChildren(
            List.of(userId),
            projectIds,
            projectAdminRoleId
        );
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
        authorizationLocks.lockSuperAdminMutex();
        authorizationLocks.lockProjectsForSuperAdminMutation(List.of(projectId));
        FrozenSuperAdmins frozen = freezeActiveSuperAdminsAfterProjectLocked();
        materializeFrozenProjectGrant(frozen, projectId, operatorId);
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void lockSuperAdminProjectMutation() {
        authorizationLocks.lockSuperAdminMutex();
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void lockAllExistingProjectsBeforeSuperAdminUsers() {
        authorizationLocks.lockAllExistingProjectsForSuperAdminMutation();
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public FrozenSuperAdmins freezeActiveSuperAdminsAfterProjectLocked() {
        List<Long> userIds = repository.findActiveRoleUserIds(
            SystemRoleRepository.SUPER_ADMIN
        );
        authorizationLocks.lockUsersForSuperAdminMutation(userIds);
        return new FrozenSuperAdmins(
            List.copyOf(userIds),
            repository.findProjectAdminRoleId()
        );
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void materializeFrozenProjectGrant(
        FrozenSuperAdmins frozen,
        Long projectId,
        Long operatorId
    ) {
        authorizationLocks.lockSuperAdminChildren(
            frozen.userIds(),
            List.of(projectId),
            frozen.projectAdminRoleId()
        );
        repository.grantUsersProjectAdmin(frozen.userIds(), projectId, operatorId);
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void lockAccountStateChange(Long userId, boolean becomingActive) {
        if (becomingActive) {
            sessionRevocations.lockAuthorizationChange(userId);
            return;
        }
        authorizationLocks.lockSuperAdminMutex();
        authorizationLocks.lockUsersForSuperAdminMutation(List.of(userId));
        boolean assignedAfterLock = repository.hasAssignedRole(
            userId,
            SystemRoleRepository.SUPER_ADMIN
        );
        if (!becomingActive
            && assignedAfterLock
            && repository.hasActiveRole(userId, SystemRoleRepository.SUPER_ADMIN)
            && repository.countActiveRole(SystemRoleRepository.SUPER_ADMIN) <= 1) {
            throw new BusinessException(
                "CORE_SUPER_ADMIN_LAST_ROLE_FORBIDDEN",
                "必须至少保留一名启用中的超级管理员",
                HttpStatus.CONFLICT
            );
        }
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void lockAccountDeletion(Long userId) {
        authorizationLocks.lockSuperAdminMutex();
        authorizationLocks.lockAccountDeletion(userId);
        if (repository.hasActiveRole(userId, SystemRoleRepository.SUPER_ADMIN)
            && repository.countActiveRole(SystemRoleRepository.SUPER_ADMIN) <= 1) {
            throw new BusinessException(
                "CORE_SUPER_ADMIN_LAST_ROLE_FORBIDDEN",
                "必须至少保留一名启用中的超级管理员",
                HttpStatus.CONFLICT
            );
        }
    }

    @Transactional
    public void invalidateAuthorizationSessions(Long userId, Long operatorId) {
        sessionRevocations.revokeAllTerminals(
            userId,
            operatorId,
            "PROJECT_ROLE_CHANGED"
        );
    }

    public record FrozenSuperAdmins(List<Long> userIds, Long projectAdminRoleId) {
    }
}
