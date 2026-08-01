package com.zhuoyu.delivery.core.auth.application;

import com.zhuoyu.delivery.core.auth.repository.JdbcAuthorizationMutationLockRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Collection;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthorizationMutationLockService {

    private final JdbcAuthorizationMutationLockRepository repository;

    public AuthorizationMutationLockService(
        JdbcAuthorizationMutationLockRepository repository
    ) {
        this.repository = repository;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void lockProjectRoleChange(
        Long userId,
        Collection<Long> desiredProjectIds,
        Collection<Long> desiredRoleIds
    ) {
        if (desiredProjectIds == null || desiredProjectIds.isEmpty()) {
            repository.lockAllProjectsForShare();
            requireActiveCompanyUsers(List.of(userId));
            repository.lockAllProjectAssignmentsForUpdate(List.of(userId));
            return;
        }
        List<Long> projects = normalized(desiredProjectIds);
        List<Long> roles = normalized(desiredRoleIds);
        repository.lockAllProjectsForShare();
        requireAllPresent(
            projects,
            repository.lockActiveProjectsForShare(projects),
            "CORE_PROJECT_ROLE_ASSIGN_FORBIDDEN",
            "只能授权当前可用项目"
        );
        requireActiveCompanyUsers(List.of(userId));
        requireAllPresent(
            roles,
            repository.lockActiveTemplateRolesForShare(roles),
            "CORE_PROJECT_ROLE_INVALID",
            "项目角色不存在或已停用"
        );
        repository.lockAllProjectAssignmentsForUpdate(List.of(userId));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void lockProjectRoleGrant(Long userId, Long projectId, Long roleId) {
        lockProjectRoleGrant(userId, projectId, roleId, false);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void lockInvitationProjectRoleGrant(
        Long userId,
        Long projectId,
        Long roleId
    ) {
        lockProjectRoleGrant(userId, projectId, roleId, true);
    }

    private void lockProjectRoleGrant(
        Long userId,
        Long projectId,
        Long roleId,
        boolean invitationAccount
    ) {
        requireAllPresent(
            List.of(projectId),
            repository.lockActiveProjectsForShare(List.of(projectId)),
            "CORE_PROJECT_ROLE_ASSIGN_FORBIDDEN",
            "只能授权当前可用项目"
        );
        if (invitationAccount) {
            requireActiveInvitationUsers(List.of(userId));
        } else {
            requireActiveCompanyUsers(List.of(userId));
        }
        requireAllPresent(
            List.of(roleId),
            repository.lockActiveRolesForShare(List.of(roleId)),
            "CORE_PROJECT_ROLE_INVALID",
            "项目角色不存在或已停用"
        );
        repository.lockProjectAssignmentsForUpdate(List.of(userId), List.of(projectId));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void lockProjectRoleCreationPrerequisites(
        Collection<Long> projectIds,
        Collection<Long> roleIds
    ) {
        List<Long> projects = normalized(projectIds);
        List<Long> roles = normalized(roleIds);
        repository.lockAllProjectsForShare();
        requireAllPresent(
            projects,
            repository.lockActiveProjectsForShare(projects),
            "CORE_PROJECT_ROLE_ASSIGN_FORBIDDEN",
            "只能授权当前可用项目"
        );
        requireAllPresent(
            roles,
            repository.lockActiveRolesForShare(roles),
            "CORE_PROJECT_ROLE_INVALID",
            "项目角色不存在或已停用"
        );
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void lockAccountDeletion(Long userId) {
        repository.lockAllProjectsForShare();
        requireUser(repository.lockUserForUpdate(userId));
        repository.lockAllProjectAssignmentsForUpdate(List.of(userId));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void lockSuperAdminMutex() {
        repository.lockSuperAdminMutex();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void lockUsersForSuperAdminMutation(Collection<Long> userIds) {
        List<Long> normalized = normalized(userIds);
        requireActiveCompanyUsers(normalized);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void lockCompanyUsersForManagementMutation(Collection<Long> userIds) {
        List<Long> normalized = normalized(userIds);
        if (repository.lockCompanyUsersForUpdate(normalized).size() != normalized.size()) {
            throw userNotFound();
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void lockUsersForAuthorizationMutation(Collection<Long> userIds) {
        List<Long> normalized = normalized(userIds);
        if (repository.lockUsersForUpdate(normalized).size() != normalized.size()) {
            throw userNotFound();
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void lockProjectsForSuperAdminMutation(Collection<Long> projectIds) {
        List<Long> normalizedProjects = normalized(projectIds);
        requireAllPresent(
            normalizedProjects,
            repository.lockActiveProjectsForShare(normalizedProjects),
            "CORE_PROJECT_ROLE_ASSIGN_FORBIDDEN",
            "只能授权当前可用项目"
        );
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void lockAllExistingProjectsForSuperAdminMutation() {
        repository.lockAllProjectsForShare();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public List<Long> lockAllActiveProjectsForSuperAdminMutation() {
        return List.copyOf(repository.lockAllActiveProjectsForShare());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void lockSuperAdminChildren(
        Collection<Long> userIds,
        Collection<Long> projectIds,
        Long projectAdminRoleId
    ) {
        List<Long> normalizedUsers = normalized(userIds);
        List<Long> normalizedProjects = normalized(projectIds);
        requireActiveCompanyUsers(normalizedUsers);
        requireAllPresent(
            normalizedProjects,
            repository.lockActiveProjectsForShare(normalizedProjects),
            "CORE_PROJECT_ROLE_ASSIGN_FORBIDDEN",
            "只能授权当前可用项目"
        );
        requireAllPresent(
            List.of(projectAdminRoleId),
            repository.lockActiveRolesForShare(List.of(projectAdminRoleId)),
            "CORE_PROJECT_ROLE_INVALID",
            "项目管理员角色不存在或已停用"
        );
        repository.lockSystemAssignmentsForUpdate(normalizedUsers);
        repository.lockProjectAssignmentsForUpdate(normalizedUsers, normalizedProjects);
    }

    private static List<Long> normalized(Collection<Long> ids) {
        return ids == null
            ? List.of()
            : ids.stream().filter(java.util.Objects::nonNull).distinct().sorted().toList();
    }

    private static void requireUser(boolean present) {
        if (!present) {
            throw userNotFound();
        }
    }

    private void requireActiveCompanyUsers(List<Long> userIds) {
        if (repository.lockActiveCompanyUsersForUpdate(userIds).size() != userIds.size()) {
            throw userNotFound();
        }
    }

    private void requireActiveInvitationUsers(List<Long> userIds) {
        if (repository.lockActiveInvitationUsersForUpdate(userIds).size()
            != userIds.size()) {
            throw userNotFound();
        }
    }

    private static void requireAllPresent(
        List<Long> requested,
        List<Long> present,
        String code,
        String message
    ) {
        if (!present.containsAll(requested) || present.size() != requested.size()) {
            throw new BusinessException(code, message, HttpStatus.BAD_REQUEST);
        }
    }

    private static BusinessException userNotFound() {
        return new BusinessException(
            "CORE_USER_NOT_FOUND",
            "员工账号不存在",
            HttpStatus.NOT_FOUND
        );
    }
}
