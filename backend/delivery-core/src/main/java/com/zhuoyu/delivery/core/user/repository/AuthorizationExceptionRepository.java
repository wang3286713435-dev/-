package com.zhuoyu.delivery.core.user.repository;

import com.zhuoyu.delivery.core.user.dto.EmployeePermissionDenialItem;
import com.zhuoyu.delivery.core.user.dto.EmployeePermissionDenialResponse;
import com.zhuoyu.delivery.core.user.dto.EmployeeProjectDenialItem;
import com.zhuoyu.delivery.core.user.dto.EmployeeProjectDenialResponse;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class AuthorizationExceptionRepository {

    private final NamedParameterJdbcTemplate jdbc;

    public AuthorizationExceptionRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<EmployeeProjectDenialResponse> findProjectDenials(Long userId) {
        return jdbc.query("""
            SELECT denial.project_id, project.code AS project_code,
                   project.name AS project_name, denial.reason
            FROM core_user_project_denials denial
            JOIN core_projects project
              ON project.id = denial.project_id
             AND project.deleted = 0
            WHERE denial.user_id = :userId
              AND denial.deleted = 0
            ORDER BY project.id
            """, new MapSqlParameterSource("userId", userId), (rs, rowNum) ->
            new EmployeeProjectDenialResponse(
                rs.getLong("project_id"),
                rs.getString("project_code"),
                rs.getString("project_name"),
                rs.getString("reason")
            ));
    }

    public List<EmployeePermissionDenialResponse> findPermissionDenials(Long userId) {
        return jdbc.query("""
            SELECT permission.code AS permission_code,
                   permission.name AS permission_name,
                   permission.module_code,
                   denial.project_id,
                   project.code AS project_code,
                   project.name AS project_name,
                   denial.reason
            FROM core_user_permission_denials denial
            JOIN core_permissions permission
              ON permission.id = denial.permission_id
             AND permission.deleted = 0
            LEFT JOIN core_projects project
              ON project.id = denial.project_id
             AND project.deleted = 0
            WHERE denial.user_id = :userId
              AND denial.deleted = 0
            ORDER BY permission.module_code, permission.code, denial.project_scope_id
            """, new MapSqlParameterSource("userId", userId), (rs, rowNum) -> {
            Long projectId = rs.getObject("project_id", Long.class);
            return new EmployeePermissionDenialResponse(
                rs.getString("permission_code"),
                rs.getString("permission_name"),
                rs.getString("module_code"),
                projectId,
                rs.getString("project_code"),
                rs.getString("project_name"),
                rs.getString("reason")
            );
        });
    }

    public Set<Long> findActiveProjectIds(Collection<Long> projectIds) {
        if (projectIds == null || projectIds.isEmpty()) {
            return Set.of();
        }
        return Set.copyOf(jdbc.queryForList("""
            SELECT id
            FROM core_projects
            WHERE id IN (:projectIds)
              AND deleted = 0
              AND status = 'ACTIVE'
              AND COALESCE(asset_status, 'ACTIVE') <> 'ARCHIVED'
            """, new MapSqlParameterSource("projectIds", projectIds), Long.class));
    }

    public Map<String, Long> findActivePermissionIds(Collection<String> permissionCodes) {
        if (permissionCodes == null || permissionCodes.isEmpty()) {
            return Map.of();
        }
        return jdbc.query("""
            SELECT code, id
            FROM core_permissions
            WHERE code IN (:permissionCodes)
              AND deleted = 0
            """, new MapSqlParameterSource("permissionCodes", permissionCodes),
            (rs, rowNum) -> Map.entry(rs.getString("code"), rs.getLong("id")))
            .stream()
            .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    public void replaceProjectDenials(
        Long userId,
        List<EmployeeProjectDenialItem> denials,
        Long operatorId
    ) {
        var base = new MapSqlParameterSource()
            .addValue("userId", userId)
            .addValue("operatorId", operatorId);
        jdbc.update("""
            UPDATE core_user_project_denials
            SET deleted = 1,
                revoked_at = CURRENT_TIMESTAMP(6),
                revoked_by = :operatorId,
                updated_by = :operatorId
            WHERE user_id = :userId
              AND deleted = 0
            """, base);
        for (EmployeeProjectDenialItem denial : denials) {
            jdbc.update("""
                INSERT INTO core_user_project_denials (
                    user_id, project_id, reason, created_by, updated_by, deleted
                ) VALUES (
                    :userId, :projectId, :reason, :operatorId, :operatorId, 0
                )
                ON DUPLICATE KEY UPDATE
                    reason = VALUES(reason),
                    deleted = 0,
                    revoked_at = NULL,
                    revoked_by = NULL,
                    updated_by = :operatorId
                """, new MapSqlParameterSource()
                .addValue("userId", userId)
                .addValue("projectId", denial.projectId())
                .addValue("reason", denial.reason())
                .addValue("operatorId", operatorId));
        }
    }

    public void replacePermissionDenials(
        Long userId,
        List<EmployeePermissionDenialItem> denials,
        Map<String, Long> permissionIds,
        Long operatorId
    ) {
        var base = new MapSqlParameterSource()
            .addValue("userId", userId)
            .addValue("operatorId", operatorId);
        jdbc.update("""
            UPDATE core_user_permission_denials
            SET deleted = 1,
                revoked_at = CURRENT_TIMESTAMP(6),
                revoked_by = :operatorId,
                updated_by = :operatorId
            WHERE user_id = :userId
              AND deleted = 0
            """, base);
        for (EmployeePermissionDenialItem denial : denials) {
            jdbc.update("""
                INSERT INTO core_user_permission_denials (
                    user_id, permission_id, project_id, reason,
                    created_by, updated_by, deleted
                ) VALUES (
                    :userId, :permissionId, :projectId, :reason,
                    :operatorId, :operatorId, 0
                )
                ON DUPLICATE KEY UPDATE
                    reason = VALUES(reason),
                    deleted = 0,
                    revoked_at = NULL,
                    revoked_by = NULL,
                    updated_by = :operatorId
                """, new MapSqlParameterSource()
                .addValue("userId", userId)
                .addValue("permissionId", permissionIds.get(denial.permissionCode()))
                .addValue("projectId", denial.projectId())
                .addValue("reason", denial.reason())
                .addValue("operatorId", operatorId));
        }
    }
}
