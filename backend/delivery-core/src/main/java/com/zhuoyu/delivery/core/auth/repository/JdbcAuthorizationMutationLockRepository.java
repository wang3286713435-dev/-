package com.zhuoyu.delivery.core.auth.repository;

import java.util.Collection;
import java.util.List;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcAuthorizationMutationLockRepository {

    private final NamedParameterJdbcTemplate jdbc;
    private final String shareLockClause;

    public JdbcAuthorizationMutationLockRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.shareLockClause = shareLockClause(jdbc);
    }

    public boolean lockUserForUpdate(Long userId) {
        return lockUsersForUpdate(List.of(userId)).size() == 1;
    }

    public List<Long> lockUsersForUpdate(Collection<Long> userIds) {
        List<Long> normalized = normalizedIds(userIds);
        if (normalized.isEmpty()) {
            return List.of();
        }
        return jdbc.queryForList("""
            SELECT id
            FROM core_users
            WHERE id IN (:userIds)
            ORDER BY id
            FOR UPDATE
            """, new MapSqlParameterSource("userIds", normalized), Long.class);
    }

    public List<Long> lockActiveCompanyUsersForUpdate(Collection<Long> userIds) {
        return lockActiveUsersForUpdate(userIds, List.of("COMPANY"));
    }

    public List<Long> lockCompanyUsersForUpdate(Collection<Long> userIds) {
        List<Long> normalized = normalizedIds(userIds);
        if (normalized.isEmpty()) {
            return List.of();
        }
        return jdbc.queryForList("""
            SELECT id
            FROM core_users
            WHERE id IN (:userIds)
              AND account_type = 'COMPANY'
              AND deleted = 0
            ORDER BY id
            FOR UPDATE
            """, new MapSqlParameterSource("userIds", normalized), Long.class);
    }

    public List<Long> lockActiveInvitationUsersForUpdate(Collection<Long> userIds) {
        return lockActiveUsersForUpdate(userIds, List.of("COLLAB_EXTERNAL"));
    }

    private List<Long> lockActiveUsersForUpdate(
        Collection<Long> userIds,
        Collection<String> accountTypes
    ) {
        List<Long> normalized = normalizedIds(userIds);
        if (normalized.isEmpty()) {
            return List.of();
        }
        return jdbc.queryForList("""
            SELECT id
            FROM core_users
            WHERE id IN (:userIds)
              AND status = 'ACTIVE'
              AND account_type IN (:accountTypes)
              AND deleted = 0
            ORDER BY id
            FOR UPDATE
            """, new MapSqlParameterSource()
            .addValue("userIds", normalized)
            .addValue("accountTypes", accountTypes), Long.class);
    }

    public void lockSuperAdminMutex() {
        List<Long> rows = jdbc.queryForList("""
            SELECT id
            FROM core_system_roles
            WHERE code = 'SUPER_ADMIN'
              AND deleted = 0
            FOR UPDATE
            """, new MapSqlParameterSource(), Long.class);
        if (rows.size() != 1) {
            throw new IllegalStateException("Core SUPER_ADMIN role is not configured");
        }
    }

    public void lockProjectsForShare(Collection<Long> projectIds) {
        List<Long> normalized = normalizedIds(projectIds);
        if (normalized.isEmpty()) {
            return;
        }
        jdbc.queryForList("""
            SELECT id
            FROM core_projects
            WHERE id IN (:projectIds)
            ORDER BY id
            """ + shareLockClause,
            new MapSqlParameterSource("projectIds", normalized), Long.class);
    }

    public List<Long> lockActiveProjectsForShare(Collection<Long> projectIds) {
        List<Long> normalized = normalizedIds(projectIds);
        if (normalized.isEmpty()) {
            return List.of();
        }
        return jdbc.queryForList("""
            SELECT id
            FROM core_projects
            WHERE id IN (:projectIds)
              AND deleted = 0
              AND status = 'ACTIVE'
              AND COALESCE(asset_status, 'ACTIVE') <> 'ARCHIVED'
            ORDER BY id
            """ + shareLockClause,
            new MapSqlParameterSource("projectIds", normalized), Long.class);
    }

    public List<Long> lockAllProjectsForShare() {
        return jdbc.queryForList("""
            SELECT id
            FROM core_projects
            ORDER BY id
            """ + shareLockClause, new MapSqlParameterSource(), Long.class);
    }

    public List<Long> lockAllActiveProjectsForShare() {
        return jdbc.queryForList("""
            SELECT id
            FROM core_projects
            WHERE deleted = 0
              AND status = 'ACTIVE'
              AND COALESCE(asset_status, 'ACTIVE') <> 'ARCHIVED'
            ORDER BY id
            """ + shareLockClause, new MapSqlParameterSource(), Long.class);
    }

    public List<Long> findActiveProjectIds(Collection<Long> projectIds) {
        List<Long> normalized = normalizedIds(projectIds);
        if (normalized.isEmpty()) {
            return List.of();
        }
        return jdbc.queryForList("""
            SELECT id
            FROM core_projects
            WHERE id IN (:projectIds)
              AND deleted = 0
              AND status = 'ACTIVE'
              AND COALESCE(asset_status, 'ACTIVE') <> 'ARCHIVED'
            ORDER BY id
            """, new MapSqlParameterSource("projectIds", normalized), Long.class);
    }

    public void lockRolesForShare(Collection<Long> roleIds) {
        List<Long> normalized = normalizedIds(roleIds);
        if (normalized.isEmpty()) {
            return;
        }
        jdbc.queryForList("""
            SELECT id
            FROM core_roles
            WHERE id IN (:roleIds)
            ORDER BY id
            """ + shareLockClause,
            new MapSqlParameterSource("roleIds", normalized), Long.class);
    }

    public List<Long> lockActiveTemplateRolesForShare(Collection<Long> roleIds) {
        List<Long> normalized = normalizedIds(roleIds);
        if (normalized.isEmpty()) {
            return List.of();
        }
        return jdbc.queryForList("""
            SELECT id
            FROM core_roles
            WHERE id IN (:roleIds)
              AND deleted = 0
              AND template_status = 'ACTIVE'
              AND template_type IN ('SYSTEM_DEFAULT', 'CUSTOM')
            ORDER BY id
            """ + shareLockClause,
            new MapSqlParameterSource("roleIds", normalized), Long.class);
    }

    public List<Long> lockActiveRolesForShare(Collection<Long> roleIds) {
        List<Long> normalized = normalizedIds(roleIds);
        if (normalized.isEmpty()) {
            return List.of();
        }
        return jdbc.queryForList("""
            SELECT id
            FROM core_roles
            WHERE id IN (:roleIds)
              AND deleted = 0
              AND template_status = 'ACTIVE'
            ORDER BY id
            """ + shareLockClause,
            new MapSqlParameterSource("roleIds", normalized), Long.class);
    }

    public List<Long> lockAllRolesForShare() {
        return jdbc.queryForList("""
            SELECT id
            FROM core_roles
            ORDER BY id
            """ + shareLockClause, new MapSqlParameterSource(), Long.class);
    }

    public List<Long> findActiveTemplateRoleIds(Collection<Long> roleIds) {
        List<Long> normalized = normalizedIds(roleIds);
        if (normalized.isEmpty()) {
            return List.of();
        }
        return jdbc.queryForList("""
            SELECT id
            FROM core_roles
            WHERE id IN (:roleIds)
              AND deleted = 0
              AND template_status = 'ACTIVE'
              AND template_type IN ('SYSTEM_DEFAULT', 'CUSTOM')
            ORDER BY id
            """, new MapSqlParameterSource("roleIds", normalized), Long.class);
    }

    public void lockProjectAssignmentsForUpdate(
        Collection<Long> userIds,
        Collection<Long> projectIds
    ) {
        List<Long> normalizedUsers = normalizedIds(userIds);
        List<Long> normalizedProjects = normalizedIds(projectIds);
        if (normalizedUsers.isEmpty() || normalizedProjects.isEmpty()) {
            return;
        }
        jdbc.queryForList("""
            SELECT id
            FROM core_user_project_roles
            WHERE user_id IN (:userIds)
              AND project_id IN (:projectIds)
            ORDER BY user_id, project_id, role_id, id
            FOR UPDATE
            """, new MapSqlParameterSource()
            .addValue("userIds", normalizedUsers)
            .addValue("projectIds", normalizedProjects), Long.class);
    }

    public void lockAllProjectAssignmentsForUpdate(Collection<Long> userIds) {
        List<Long> normalizedUsers = normalizedIds(userIds);
        if (normalizedUsers.isEmpty()) {
            return;
        }
        jdbc.queryForList("""
            SELECT id
            FROM core_user_project_roles
            WHERE user_id IN (:userIds)
            ORDER BY user_id, project_id, role_id, id
            FOR UPDATE
            """, new MapSqlParameterSource("userIds", normalizedUsers), Long.class);
    }

    public void lockSystemAssignmentsForUpdate(Collection<Long> userIds) {
        List<Long> normalized = normalizedIds(userIds);
        if (normalized.isEmpty()) {
            return;
        }
        jdbc.queryForList("""
            SELECT id
            FROM core_user_system_roles
            WHERE user_id IN (:userIds)
            ORDER BY user_id, system_role_id, id
            FOR UPDATE
            """, new MapSqlParameterSource("userIds", normalized), Long.class);
    }

    private static List<Long> normalizedIds(Collection<Long> ids) {
        if (ids == null) {
            return List.of();
        }
        return ids.stream().filter(java.util.Objects::nonNull).distinct().sorted().toList();
    }

    private static String shareLockClause(NamedParameterJdbcTemplate jdbc) {
        var classicJdbc = jdbc.getJdbcTemplate();
        if (classicJdbc == null) {
            return "\nFOR SHARE";
        }
        var dataSource = classicJdbc.getDataSource();
        if (dataSource == null) {
            return "\nFOR SHARE";
        }
        try (var connection = dataSource.getConnection()) {
            return connection.getMetaData().getDatabaseProductName().contains("H2")
                ? "\nFOR UPDATE"
                : "\nFOR SHARE";
        } catch (java.sql.SQLException exception) {
            throw new IllegalStateException("Unable to identify database lock dialect", exception);
        }
    }

}
