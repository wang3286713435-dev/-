package com.zhuoyu.delivery.collaboration.project.gateway;

import java.util.List;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcCoreProjectMembershipSource implements CoreProjectMembershipSource {

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public JdbcCoreProjectMembershipSource(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public boolean hasActiveProjectAccess(Long projectId, Long userId) {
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
        return jdbcTemplate.query("""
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
            ORDER BY upr.user_id, r.code
            """, new MapSqlParameterSource("projectId", projectId), (resultSet, rowNum) ->
            new CoreProjectMemberRole(
                resultSet.getLong("user_id"),
                resultSet.getString("role_code")
            )
        );
    }
}
