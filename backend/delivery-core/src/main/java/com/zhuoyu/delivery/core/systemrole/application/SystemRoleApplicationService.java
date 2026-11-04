package com.zhuoyu.delivery.core.systemrole.application;

import com.zhuoyu.delivery.core.auth.application.UnifiedSessionRevocationService;
import com.zhuoyu.delivery.core.auth.application.AuthorizationMutationLockService;
import com.zhuoyu.delivery.core.systemrole.repository.SystemRoleRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SystemRoleApplicationService {

    @org.springframework.beans.factory.annotation.Value("${delivery.authorization.simple-project-membership:false}")
    private boolean simpleProjectMembership;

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
        return (!simpleProjectMembership || repository.isActiveCompanyUser(userId))
            && repository.hasActiveRole(userId, SystemRoleRepository.SUPER_ADMIN);
    }

    public boolean isCompanyManagement(Long userId) {
        return !simpleProjectMembership && repository.hasEffectiveRole(userId, SystemRoleRepository.COMPANY_MANAGEMENT);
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
        if (isSuperAdmin(targetUserId) || isCompanyManagement(targetUserId)) {
            throw new BusinessException(
                "CORE_MANAGEMENT_ROLE_CHANGE_FORBIDDEN",
                "公司管理层不能修改超级管理员或其他管理层账号",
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
            boolean targetsProtectedManagement = targets.stream()
                .anyMatch(target ->
                    repository.hasActiveRole(target, SystemRoleRepository.SUPER_ADMIN)
                        || repository.hasEffectiveRole(
                            target,
                            SystemRoleRepository.COMPANY_MANAGEMENT
                        ));
            if (targetsProtectedManagement) {
                throw new BusinessException(
                    "CORE_MANAGEMENT_ROLE_CHANGE_FORBIDDEN",
                    "公司管理层不能修改超级管理员或其他管理层账号",
                    HttpStatus.FORBIDDEN
                );
            }
        }
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void lockRoleTemplateWrite(
        Long operatorId,
        Collection<Long> affectedUserIds
    ) {
        authorizationLocks.lockSuperAdminMutex();
        authorizationLocks.lockAllExistingProjectsForSuperAdminMutation();
        List<Long> lockedUsers = java.util.stream.Stream.concat(
                java.util.stream.Stream.of(operatorId),
                affectedUserIds == null
                    ? java.util.stream.Stream.empty()
                    : affectedUserIds.stream()
            )
            .filter(java.util.Objects::nonNull)
            .distinct()
            .sorted()
            .toList();
        authorizationLocks.lockUsersForAuthorizationMutation(lockedUsers);
        requireManagement(operatorId);
    }

    public List<String> listSystemRoleCodes(Long userId) {
        if (simpleProjectMembership) {
            return isSuperAdmin(userId) ? List.of("SUPER_ADMIN") : List.of("EMPLOYEE");
        }
        return List.copyOf(repository.findActiveRoleCodes(userId));
    }

    public List<String> listDirectSystemRoleCodes(Long userId) {
        return List.copyOf(repository.findDirectActiveRoleCodes(userId));
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public boolean replaceDirectSystemRolesAfterLock(
        Long operatorId,
        Long userId,
        List<String> requestedRoleCodes
    ) {
        Set<String> desired = requestedRoleCodes == null
            ? Set.of()
            : Set.copyOf(requestedRoleCodes);
        if (simpleProjectMembership && desired.stream().anyMatch(code -> !"SUPER_ADMIN".equals(code))) {
            throw new BusinessException("CORE_SYSTEM_ROLE_INVALID", "当前权限模式仅支持管理员与员工", HttpStatus.BAD_REQUEST);
        }
        if (!Set.of(
            SystemRoleRepository.SUPER_ADMIN,
            SystemRoleRepository.COMPANY_MANAGEMENT
        ).containsAll(desired)) {
            throw new BusinessException(
                "CORE_SYSTEM_ROLE_INVALID",
                "当前系统角色不受支持",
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
        Set<String> current = Set.copyOf(repository.findDirectActiveRoleCodes(userId));
        if (current.contains(SystemRoleRepository.SUPER_ADMIN)
            && !desired.contains(SystemRoleRepository.SUPER_ADMIN)
            && repository.countActiveRole(SystemRoleRepository.SUPER_ADMIN) <= 1) {
            throw new BusinessException(
                "CORE_SUPER_ADMIN_LAST_ROLE_FORBIDDEN",
                "必须至少保留一名启用中的超级管理员",
                HttpStatus.CONFLICT
            );
        }
        boolean changed = false;
        if (desired.contains(SystemRoleRepository.SUPER_ADMIN)
            && !current.contains(SystemRoleRepository.SUPER_ADMIN)) {
            changed |= repository.grantSuperAdmin(userId, operatorId);
        } else if (!desired.contains(SystemRoleRepository.SUPER_ADMIN)
            && current.contains(SystemRoleRepository.SUPER_ADMIN)) {
            changed |= repository.revokeSuperAdminAndSystemProjectGrants(userId, operatorId);
        }
        if (desired.contains(SystemRoleRepository.COMPANY_MANAGEMENT)
            && !current.contains(SystemRoleRepository.COMPANY_MANAGEMENT)) {
            changed |= repository.grantDirectCompanyManagement(userId, operatorId);
        } else if (!desired.contains(SystemRoleRepository.COMPANY_MANAGEMENT)
            && current.contains(SystemRoleRepository.COMPANY_MANAGEMENT)) {
            changed |= repository.revokeDirectCompanyManagement(userId, operatorId);
        }
        return changed;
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
        invalidateAuthorizationSessions(userId, operatorId, "PROJECT_ROLE_CHANGED");
    }

    public void invalidateAuthorizationSessions(
        Long userId,
        Long operatorId,
        String reason
    ) {
        sessionRevocations.revokeAllTerminals(
            userId,
            operatorId,
            reason
        );
    }

    public record FrozenSuperAdmins(List<Long> userIds, Long projectAdminRoleId) {
    }
}
