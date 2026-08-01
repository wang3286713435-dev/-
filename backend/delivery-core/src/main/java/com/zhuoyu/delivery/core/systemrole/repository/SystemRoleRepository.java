package com.zhuoyu.delivery.core.systemrole.repository;

import java.util.List;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class SystemRoleRepository {

    public static final String SUPER_ADMIN = "SUPER_ADMIN";
    public static final String COMPANY_MANAGEMENT = "COMPANY_MANAGEMENT";
    public static final String SYSTEM_SUPER_ADMIN_SOURCE = "SYSTEM_SUPER_ADMIN";

    private final NamedParameterJdbcTemplate jdbc;

    public SystemRoleRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean hasActiveRole(Long userId, String roleCode) {
        Integer count = jdbc.queryForObject("""
            SELECT COUNT(1)
            FROM core_user_system_roles assignment
            JOIN core_system_roles role
              ON role.id = assignment.system_role_id
             AND role.deleted = 0
            JOIN core_users employee
              ON employee.id = assignment.user_id
             AND employee.status = 'ACTIVE'
             AND employee.deleted = 0
            WHERE assignment.user_id = :userId
              AND assignment.deleted = 0
              AND role.code = :roleCode
            """, new MapSqlParameterSource()
            .addValue("userId", userId)
            .addValue("roleCode", roleCode), Integer.class);
        return count != null && count > 0;
    }

    public List<String> findActiveRoleCodes(Long userId) {
        return jdbc.query("""
            SELECT effective.code
            FROM (
                SELECT role.code
                FROM core_user_system_roles assignment
                JOIN core_system_roles role
                  ON role.id = assignment.system_role_id
                 AND role.deleted = 0
                JOIN core_users employee
                  ON employee.id = assignment.user_id
                 AND employee.status = 'ACTIVE'
                 AND employee.deleted = 0
                WHERE assignment.user_id = :userId
                  AND assignment.deleted = 0
                UNION
                SELECT role.code
                FROM core_users employee
                JOIN core_organization_units organization
                  ON organization.id = employee.organization_unit_id
                 AND organization.status = 'ACTIVE'
                JOIN core_organization_unit_system_roles assignment
                  ON assignment.organization_unit_id = organization.id
                 AND assignment.deleted = 0
                JOIN core_system_roles role
                  ON role.id = assignment.system_role_id
                 AND role.deleted = 0
                WHERE employee.id = :userId
                  AND employee.status = 'ACTIVE'
                  AND employee.deleted = 0
            ) effective
            ORDER BY effective.code
            """, new MapSqlParameterSource("userId", userId),
            (resultSet, rowNum) -> resultSet.getString("code"));
    }

    public List<String> findDirectActiveRoleCodes(Long userId) {
        return jdbc.query("""
            SELECT role.code
            FROM core_user_system_roles assignment
            JOIN core_system_roles role
              ON role.id = assignment.system_role_id
             AND role.deleted = 0
            WHERE assignment.user_id = :userId
              AND assignment.deleted = 0
            ORDER BY role.code
            """, new MapSqlParameterSource("userId", userId),
            (resultSet, rowNum) -> resultSet.getString("code"));
    }

    public boolean hasEffectiveRole(Long userId, String roleCode) {
        Integer count = jdbc.queryForObject("""
            SELECT COUNT(1)
            FROM (
                SELECT assignment.user_id
                FROM core_user_system_roles assignment
                JOIN core_system_roles role
                  ON role.id = assignment.system_role_id
                 AND role.deleted = 0
                WHERE assignment.user_id = :userId
                  AND assignment.deleted = 0
                  AND role.code = :roleCode
                UNION
                SELECT employee.id
                FROM core_users employee
                JOIN core_organization_units organization
                  ON organization.id = employee.organization_unit_id
                 AND organization.status = 'ACTIVE'
                JOIN core_organization_unit_system_roles assignment
                  ON assignment.organization_unit_id = organization.id
                 AND assignment.deleted = 0
                JOIN core_system_roles role
                  ON role.id = assignment.system_role_id
                 AND role.deleted = 0
                WHERE employee.id = :userId
                  AND role.code = :roleCode
            ) effective
            JOIN core_users employee
              ON employee.id = effective.user_id
             AND employee.status = 'ACTIVE'
             AND employee.deleted = 0
            """, new MapSqlParameterSource()
            .addValue("userId", userId)
            .addValue("roleCode", roleCode), Integer.class);
        return count != null && count > 0;
    }

    public int countActiveRole(String roleCode) {
        Integer count = jdbc.queryForObject("""
            SELECT COUNT(1)
            FROM core_user_system_roles assignment
            JOIN core_system_roles role
              ON role.id = assignment.system_role_id
             AND role.deleted = 0
            JOIN core_users employee
              ON employee.id = assignment.user_id
             AND employee.status = 'ACTIVE'
             AND employee.deleted = 0
            WHERE assignment.deleted = 0
              AND role.code = :roleCode
            """, new MapSqlParameterSource("roleCode", roleCode), Integer.class);
        return count == null ? 0 : count;
    }

    public List<Long> findActiveRoleUserIds(String roleCode) {
        return jdbc.queryForList("""
            SELECT assignment.user_id
            FROM core_user_system_roles assignment
            JOIN core_system_roles role
              ON role.id = assignment.system_role_id
             AND role.deleted = 0
            JOIN core_users employee
              ON employee.id = assignment.user_id
             AND employee.status = 'ACTIVE'
             AND employee.deleted = 0
            WHERE assignment.deleted = 0
              AND role.code = :roleCode
            ORDER BY assignment.user_id
            """, new MapSqlParameterSource("roleCode", roleCode), Long.class);
    }

    public boolean hasAssignedRole(Long userId, String roleCode) {
        Integer count = jdbc.queryForObject("""
            SELECT COUNT(1)
            FROM core_user_system_roles assignment
            JOIN core_system_roles role
              ON role.id = assignment.system_role_id
             AND role.deleted = 0
            WHERE assignment.user_id = :userId
              AND assignment.deleted = 0
              AND role.code = :roleCode
            """, new MapSqlParameterSource()
            .addValue("userId", userId)
            .addValue("roleCode", roleCode), Integer.class);
        return count != null && count > 0;
    }

    public Long findProjectAdminRoleId() {
        return jdbc.queryForList("""
            SELECT id
            FROM core_roles
            WHERE code = 'PROJECT_ADMIN'
              AND deleted = 0
            """, new MapSqlParameterSource(), Long.class).stream()
            .findFirst()
            .orElseThrow(() -> new IllegalStateException(
                "Core PROJECT_ADMIN role is not configured"
            ));
    }

    public List<Long> findActiveProjectIds() {
        return jdbc.queryForList("""
            SELECT id
            FROM core_projects
            WHERE status = 'ACTIVE'
              AND deleted = 0
              AND COALESCE(asset_status, 'ACTIVE') <> 'ARCHIVED'
            ORDER BY id
            """, new MapSqlParameterSource(), Long.class);
    }

    public boolean isActiveCompanyUser(Long userId) {
        Integer count = jdbc.queryForObject("""
            SELECT COUNT(1)
            FROM core_users
            WHERE id = :userId
              AND account_type = 'COMPANY'
              AND status = 'ACTIVE'
              AND deleted = 0
            """, new MapSqlParameterSource("userId", userId), Integer.class);
        return count != null && count == 1;
    }

    public boolean grantSuperAdmin(Long userId, Long operatorId) {
        boolean alreadyActive = hasActiveRole(userId, SUPER_ADMIN);
        jdbc.update("""
            INSERT INTO core_user_system_roles (
                user_id, system_role_id, assignment_source, created_by, updated_by, deleted
            )
            SELECT :userId, role.id, 'MANUAL', :operatorId, :operatorId, 0
            FROM core_system_roles role
            WHERE role.code = 'SUPER_ADMIN' AND role.deleted = 0
            ON DUPLICATE KEY UPDATE
                assignment_source = 'MANUAL',
                deleted = 0,
                updated_by = :operatorId
            """, parameters(userId, operatorId));
        grantProjectAdminToUserForAllActiveProjects(userId, operatorId);
        return !alreadyActive;
    }

    public boolean revokeSuperAdminAndSystemProjectGrants(Long userId, Long operatorId) {
        int revoked = jdbc.update("""
            UPDATE core_user_system_roles assignment
            JOIN core_system_roles role ON role.id = assignment.system_role_id
            SET assignment.deleted = 1,
                assignment.updated_by = :operatorId
            WHERE assignment.user_id = :userId
              AND assignment.deleted = 0
              AND role.code = 'SUPER_ADMIN'
              AND role.deleted = 0
            """, parameters(userId, operatorId));
        jdbc.update("""
            UPDATE core_user_project_roles
            SET deleted = 1,
                updated_by = :operatorId
            WHERE user_id = :userId
              AND grant_source = 'SYSTEM_SUPER_ADMIN'
              AND deleted = 0
            """, parameters(userId, operatorId));
        return revoked > 0;
    }

    public boolean grantDirectCompanyManagement(Long userId, Long operatorId) {
        boolean alreadyActive = findDirectActiveRoleCodes(userId)
            .contains(COMPANY_MANAGEMENT);
        jdbc.update("""
            INSERT INTO core_user_system_roles (
                user_id, system_role_id, assignment_source, created_by, updated_by, deleted
            )
            SELECT :userId, role.id, 'MANUAL', :operatorId, :operatorId, 0
            FROM core_system_roles role
            WHERE role.code = 'COMPANY_MANAGEMENT'
              AND role.deleted = 0
            ON DUPLICATE KEY UPDATE
                assignment_source = 'MANUAL',
                deleted = 0,
                updated_by = :operatorId
            """, parameters(userId, operatorId));
        return !alreadyActive;
    }

    public boolean revokeDirectCompanyManagement(Long userId, Long operatorId) {
        return jdbc.update("""
            UPDATE core_user_system_roles assignment
            JOIN core_system_roles role ON role.id = assignment.system_role_id
            SET assignment.deleted = 1,
                assignment.updated_by = :operatorId
            WHERE assignment.user_id = :userId
              AND assignment.deleted = 0
              AND role.code = 'COMPANY_MANAGEMENT'
              AND role.deleted = 0
            """, parameters(userId, operatorId)) > 0;
    }

    public void grantActiveSuperAdminsToProject(Long projectId, Long operatorId) {
        grantUsersProjectAdmin(findActiveRoleUserIds(SUPER_ADMIN), projectId, operatorId);
    }

    public void grantUsersProjectAdmin(
        List<Long> userIds,
        Long projectId,
        Long operatorId
    ) {
        if (userIds == null || userIds.isEmpty()) {
            return;
        }
        jdbc.update("""
            INSERT INTO core_user_project_roles (
                user_id, project_id, role_id, grant_source, created_by, updated_by, deleted
            )
            SELECT employee.id, :projectId, project_admin.id,
                   'SYSTEM_SUPER_ADMIN', :operatorId, :operatorId, 0
            FROM core_users employee
            JOIN core_roles project_admin
              ON project_admin.code = 'PROJECT_ADMIN'
             AND project_admin.deleted = 0
            WHERE employee.id IN (:userIds)
             AND employee.status = 'ACTIVE'
             AND employee.deleted = 0
            ON DUPLICATE KEY UPDATE
                deleted = 0,
                updated_by = VALUES(updated_by)
            """, new MapSqlParameterSource()
            .addValue("userIds", userIds)
            .addValue("projectId", projectId)
            .addValue("operatorId", operatorId));
    }

    private void grantProjectAdminToUserForAllActiveProjects(Long userId, Long operatorId) {
        jdbc.update("""
            INSERT INTO core_user_project_roles (
                user_id, project_id, role_id, grant_source, created_by, updated_by, deleted
            )
            SELECT :userId, project.id, project_admin.id,
                   'SYSTEM_SUPER_ADMIN', :operatorId, :operatorId, 0
            FROM core_projects project
            JOIN core_roles project_admin
              ON project_admin.code = 'PROJECT_ADMIN'
             AND project_admin.deleted = 0
            WHERE project.status = 'ACTIVE'
              AND project.deleted = 0
              AND COALESCE(project.asset_status, 'ACTIVE') <> 'ARCHIVED'
            ON DUPLICATE KEY UPDATE
                deleted = 0,
                updated_by = VALUES(updated_by)
            """, parameters(userId, operatorId));
    }

    private MapSqlParameterSource parameters(Long userId, Long operatorId) {
        return new MapSqlParameterSource()
            .addValue("userId", userId)
            .addValue("operatorId", operatorId);
    }
}
