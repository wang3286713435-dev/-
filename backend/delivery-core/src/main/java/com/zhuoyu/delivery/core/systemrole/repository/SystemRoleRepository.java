package com.zhuoyu.delivery.core.systemrole.repository;

import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class SystemRoleRepository {

    public static final String SUPER_ADMIN = "SUPER_ADMIN";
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
            ORDER BY role.code
            """, new MapSqlParameterSource("userId", userId),
            (resultSet, rowNum) -> resultSet.getString("code"));
    }

    public int countActiveRole(String roleCode) {
        List<Long> assignments = jdbc.query("""
            SELECT assignment.id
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
            ORDER BY assignment.id
            FOR UPDATE
            """, new MapSqlParameterSource("roleCode", roleCode),
            (resultSet, rowNum) -> resultSet.getLong("id"));
        return assignments.size();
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

    public void grantActiveSuperAdminsToProject(Long projectId, Long operatorId) {
        jdbc.update("""
            INSERT INTO core_user_project_roles (
                user_id, project_id, role_id, grant_source, created_by, updated_by, deleted
            )
            SELECT assignment.user_id, :projectId, project_admin.id,
                   'SYSTEM_SUPER_ADMIN', :operatorId, :operatorId, 0
            FROM core_user_system_roles assignment
            JOIN core_system_roles system_role
              ON system_role.id = assignment.system_role_id
             AND system_role.code = 'SUPER_ADMIN'
             AND system_role.deleted = 0
            JOIN core_users employee
              ON employee.id = assignment.user_id
             AND employee.status = 'ACTIVE'
             AND employee.deleted = 0
            JOIN core_roles project_admin
              ON project_admin.code = 'PROJECT_ADMIN'
             AND project_admin.deleted = 0
            WHERE assignment.deleted = 0
            ON DUPLICATE KEY UPDATE
                deleted = 0,
                updated_by = VALUES(updated_by)
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("operatorId", operatorId));
    }

    public void bumpUserAuthVersionAndRevokeMobileSessions(Long userId, Long operatorId) {
        var now = java.sql.Timestamp.from(Instant.now());
        jdbc.update("""
            UPDATE core_users
            SET auth_version = auth_version + 1,
                updated_by = :operatorId
            WHERE id = :userId AND deleted = 0
            """, parameters(userId, operatorId));
        jdbc.update("""
            UPDATE collab_project_members
            SET auth_version = auth_version + 1
            WHERE user_id = :userId
              AND status = 'ACTIVE'
            """, new MapSqlParameterSource("userId", userId));
        jdbc.update("""
            UPDATE mobile_device_sessions
            SET status = 'REVOKED',
                revoked_at = :now,
                updated_at = :now
            WHERE user_id = :userId
              AND status = 'ACTIVE'
            """, new MapSqlParameterSource()
            .addValue("userId", userId)
            .addValue("now", now));
        jdbc.update("""
            UPDATE collab_launch_tickets
            SET status = 'REVOKED'
            WHERE user_id = :userId
              AND status = 'ISSUED'
            """, new MapSqlParameterSource("userId", userId));
        jdbc.update("""
            UPDATE collab_lobby_sessions
            SET status = 'REVOKED',
                revoked_at = :now
            WHERE user_id = :userId
              AND status = 'ACTIVE'
            """, new MapSqlParameterSource()
            .addValue("userId", userId)
            .addValue("now", now));
        jdbc.update("""
            UPDATE collab_workspace_sessions
            SET status = 'REVOKED',
                revoked_at = :now
            WHERE user_id = :userId
              AND status = 'ACTIVE'
            """, new MapSqlParameterSource()
            .addValue("userId", userId)
            .addValue("now", now));
        jdbc.update("""
            UPDATE collab_viewer_sessions
            SET status = 'REVOKED',
                revoked_at = :now
            WHERE user_id = :userId
              AND status = 'ACTIVE'
            """, new MapSqlParameterSource()
            .addValue("userId", userId)
            .addValue("now", now));
        jdbc.update("""
            UPDATE collab_asset_access_sessions
            SET status = 'REVOKED',
                revoked_at = :now
            WHERE user_id = :userId
              AND status = 'ACTIVE'
            """, new MapSqlParameterSource()
            .addValue("userId", userId)
            .addValue("now", now));
        jdbc.update("""
            UPDATE collab_model_upload_sessions
            SET status = 'ABORTED',
                aborted_at = :now
            WHERE user_id = :userId
              AND status IN ('PREPARED', 'UPLOADED')
            """, new MapSqlParameterSource()
            .addValue("userId", userId)
            .addValue("now", now));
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
