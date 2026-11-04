package com.zhuoyu.delivery.collaboration.project.gateway;

import java.util.List;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcCoreProjectMembershipSource implements CoreProjectMembershipSource {

    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final String shareLockClause;
    private com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway authorization;
    private com.zhuoyu.delivery.core.systemrole.repository.SystemRoleRepository systemRoles;

    @org.springframework.beans.factory.annotation.Autowired
    public void setSharedAuthorization(com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway authorization,
        com.zhuoyu.delivery.core.systemrole.repository.SystemRoleRepository systemRoles) {
        this.authorization = authorization;
        this.systemRoles = systemRoles;
    }

    private boolean simpleMode() { return authorization != null && authorization.usesSimpleProjectMembership(); }

    public JdbcCoreProjectMembershipSource(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
        this.shareLockClause = shareLockClause(jdbcTemplate);
    }

    @Override
    public boolean hasActiveProjectAccess(Long projectId, Long userId) {
        if (simpleMode()) { return authorization.isAllowed(userId, projectId, "CORE_PROJECT_SWITCH", "PROJECT"); }
        Long count = jdbcTemplate.queryForObject("""
            SELECT COUNT(*)
            FROM core_user_project_roles upr
            JOIN core_roles r ON r.id = upr.role_id
                AND r.deleted = 0
            JOIN core_users u ON u.id = upr.user_id
                AND u.deleted = 0
                AND u.status = 'ACTIVE'
                AND u.account_type = 'COMPANY'
            JOIN core_projects p ON p.id = upr.project_id
                AND p.deleted = 0
                AND p.status = 'ACTIVE'
                AND COALESCE(p.asset_status, 'ACTIVE') <> 'ARCHIVED'
            WHERE upr.project_id = :projectId
              AND upr.user_id = :userId
              AND upr.deleted = 0
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("userId", userId), Long.class);
        return count != null && count > 0;
    }

    @Override
    public boolean isActiveProjectAdmin(Long projectId, Long userId) {
        if (simpleMode()) { return authorization.isAllowed(userId, projectId, "TEAM:MANAGE:PROJECT", "PROJECT"); }
        Long count = jdbcTemplate.queryForObject("""
            SELECT COUNT(*)
            FROM core_user_project_roles upr
            JOIN core_roles r ON r.id = upr.role_id
                AND r.deleted = 0
                AND r.code = 'PROJECT_ADMIN'
            JOIN core_users u ON u.id = upr.user_id
                AND u.deleted = 0
                AND u.status = 'ACTIVE'
                AND u.account_type = 'COMPANY'
            JOIN core_projects p ON p.id = upr.project_id
                AND p.deleted = 0
                AND p.status = 'ACTIVE'
                AND COALESCE(p.asset_status, 'ACTIVE') <> 'ARCHIVED'
            WHERE upr.project_id = :projectId
              AND upr.user_id = :userId
              AND upr.deleted = 0
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("userId", userId), Long.class);
        return count != null && count > 0;
    }

    @Override
    public List<String> findActiveProjectMemberRoles(Long projectId, Long userId) {
        if (simpleMode()) { return queryActiveProjectMembers(projectId, List.of(userId)).stream()
            .map(CoreProjectMemberRole::roleCode).toList(); }
        return jdbcTemplate.queryForList("""
            SELECT r.code
            FROM core_user_project_roles upr
            JOIN core_roles r ON r.id = upr.role_id AND r.deleted = 0
            JOIN core_users u ON u.id = upr.user_id
                AND u.deleted = 0
                AND u.status = 'ACTIVE'
                AND u.account_type = 'COMPANY'
            JOIN core_projects p ON p.id = upr.project_id
                AND p.deleted = 0
                AND p.status = 'ACTIVE'
                AND COALESCE(p.asset_status, 'ACTIVE') <> 'ARCHIVED'
            WHERE upr.project_id = :projectId
              AND upr.user_id = :userId
              AND upr.deleted = 0
            ORDER BY r.code
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("userId", userId), String.class);
    }

    @Override
    public List<CoreProjectMemberRole> findActiveProjectMembers(Long projectId) {
        return queryActiveProjectMembers(projectId, null);
    }

    @Override
    public List<CoreProjectMemberRole> lockActiveProjectMembersInOrder(
        Long projectId,
        List<Long> userIds
    ) {
        List<Long> normalizedUserIds = userIds == null
            ? List.of()
            : userIds.stream().filter(java.util.Objects::nonNull).distinct().sorted().toList();
        if (normalizedUserIds.isEmpty()) {
            return List.of();
        }
        return lockAuthorizationRows(projectId, normalizedUserIds);
    }

    private List<CoreProjectMemberRole> lockAuthorizationRows(
        Long projectId,
        List<Long> normalizedUserIds
    ) {
        jdbcTemplate.queryForList("""
            SELECT id
            FROM core_users
            WHERE id IN (:userIds)
            ORDER BY id
            """ + shareLockClause,
            new MapSqlParameterSource("userIds", normalizedUserIds), Long.class);
        return queryActiveProjectMembers(projectId, normalizedUserIds);
    }

    @Override
    public List<CoreProjectMemberRole> lockAllProjectMembersInOrder(Long projectId) {
        List<Long> userIds = jdbcTemplate.queryForList("""
            SELECT DISTINCT user_id
            FROM core_user_project_roles
            WHERE project_id = :projectId
            ORDER BY user_id
            """, new MapSqlParameterSource("projectId", projectId), Long.class);
        if (simpleMode()) {
            var all = new java.util.TreeSet<>(userIds);
            all.addAll(systemRoles.findActiveRoleUserIds("SUPER_ADMIN"));
            userIds = List.copyOf(all);
        }
        if (userIds.isEmpty()) { return List.of(); }
        return lockAuthorizationRows(projectId, userIds);
    }

    @Override
    public void lockProjectForShare(Long projectId) {
        jdbcTemplate.queryForList("""
            SELECT id
            FROM core_projects
            WHERE id = :projectId
            """ + shareLockClause,
            new MapSqlParameterSource("projectId", projectId), Long.class);
    }

    @Override
    public void lockProjectForUpdate(Long projectId) {
        jdbcTemplate.queryForList("""
            SELECT id
            FROM core_projects
            WHERE id = :projectId
            FOR UPDATE
            """, new MapSqlParameterSource("projectId", projectId), Long.class);
    }

    private List<CoreProjectMemberRole> queryActiveProjectMembers(
        Long projectId,
        List<Long> userIds
    ) {
        String userFilter = userIds == null ? "" : " AND upr.user_id IN (:userIds)\n";
        String authorizationLock = userIds == null ? "" : shareLockClause;
        MapSqlParameterSource parameters = new MapSqlParameterSource("projectId", projectId);
        if (userIds != null) {
            parameters.addValue("userIds", userIds);
        }
        List<CoreProjectMemberRole> rows = jdbcTemplate.query("""
            SELECT upr.user_id, r.code AS role_code
            FROM core_user_project_roles upr
            JOIN core_roles r ON r.id = upr.role_id AND r.deleted = 0
            JOIN core_users u ON u.id = upr.user_id
                AND u.deleted = 0
                AND u.status = 'ACTIVE'
                AND u.account_type = 'COMPANY'
            JOIN core_projects p ON p.id = upr.project_id
                AND p.deleted = 0
                AND p.status = 'ACTIVE'
                AND COALESCE(p.asset_status, 'ACTIVE') <> 'ARCHIVED'
            WHERE upr.project_id = :projectId
              AND upr.deleted = 0
            """ + userFilter + """
            ORDER BY upr.user_id, r.code
            """ + authorizationLock, parameters, (resultSet, rowNum) ->
            new CoreProjectMemberRole(
                resultSet.getLong("user_id"),
                resultSet.getString("role_code")
            )
        );
        if (!simpleMode()) { return rows; }
        var candidates = new java.util.TreeSet<Long>();
        rows.forEach(row -> candidates.add(row.userId()));
        systemRoles.findActiveRoleUserIds("SUPER_ADMIN").stream()
            .filter(id -> userIds == null || userIds.contains(id)).forEach(candidates::add);
        return candidates.stream()
            .filter(id -> authorization.isAllowed(id, projectId, "CORE_PROJECT_SWITCH", "PROJECT"))
            .map(id -> new CoreProjectMemberRole(id,
                authorization.isAllowed(id, projectId, "TEAM:MANAGE:PROJECT", "PROJECT") ? "PROJECT_ADMIN" : "PARTICIPANT"))
            .toList();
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
