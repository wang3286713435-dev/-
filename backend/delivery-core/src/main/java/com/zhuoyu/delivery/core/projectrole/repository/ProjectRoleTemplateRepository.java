package com.zhuoyu.delivery.core.projectrole.repository;

import com.zhuoyu.delivery.core.projectrole.dto.ProjectPermissionResponse;
import com.zhuoyu.delivery.core.projectrole.dto.ProjectRolePermissionResponse;
import com.zhuoyu.delivery.core.projectrole.dto.ProjectRoleTemplateChangeItem;
import com.zhuoyu.delivery.core.projectrole.dto.ProjectRoleTemplatePermissionItem;
import com.zhuoyu.delivery.core.projectrole.dto.ProjectRoleTemplateResponse;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class ProjectRoleTemplateRepository {

    private final NamedParameterJdbcTemplate jdbc;

    public ProjectRoleTemplateRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<ProjectRoleTemplateResponse> findTemplates() {
        List<TemplateRecord> templates = jdbc.query("""
            SELECT id, code, name, description, template_type, template_status,
                   is_protected, sort_order, row_version
            FROM core_roles
            WHERE deleted = 0
              AND template_type IN ('SYSTEM_DEFAULT', 'CUSTOM')
            ORDER BY sort_order, code
            """, new MapSqlParameterSource(), ProjectRoleTemplateRepository::mapTemplate);
        if (templates.isEmpty()) {
            return List.of();
        }

        List<String> roleCodes = templates.stream().map(TemplateRecord::code).toList();
        Map<String, List<ProjectRolePermissionResponse>> permissions = findPermissionsByRole(roleCodes);
        Map<String, Long> assignmentCounts = findAssignmentCounts(roleCodes);
        return templates.stream()
            .map(template -> new ProjectRoleTemplateResponse(
                template.code(),
                template.name(),
                template.description(),
                template.type(),
                template.status(),
                template.protectedTemplate(),
                template.sortOrder(),
                permissions.getOrDefault(template.code(), List.of()),
                assignmentCounts.getOrDefault(template.code(), 0L),
                template.rowVersion()
            ))
            .toList();
    }

    public Optional<ProjectRoleTemplateResponse> findTemplate(String roleCode) {
        return findTemplates().stream()
            .filter(template -> template.code().equals(roleCode))
            .findFirst();
    }

    public List<ProjectPermissionResponse> findPermissions() {
        return jdbc.query("""
            SELECT code, name, module_code
            FROM core_permissions
            WHERE deleted = 0
            ORDER BY module_code, code
            """, new MapSqlParameterSource(), (resultSet, rowNum) ->
            new ProjectPermissionResponse(
                resultSet.getString("code"),
                resultSet.getString("name"),
                resultSet.getString("module_code"),
                resultSet.getString("code")
            ));
    }

    public Optional<TemplateVersionRecord> findTemplateVersion(String roleCode) {
        return queryTemplateVersion(roleCode, false).stream().findFirst();
    }

    public Optional<TemplateVersionRecord> lockTemplate(String roleCode) {
        return queryTemplateVersion(roleCode, true).stream().findFirst();
    }

    public Map<String, Long> findPermissionIds(Collection<String> permissionCodes) {
        if (permissionCodes == null || permissionCodes.isEmpty()) {
            return Map.of();
        }
        return jdbc.query("""
            SELECT code, id
            FROM core_permissions
            WHERE code IN (:permissionCodes)
              AND deleted = 0
            ORDER BY code
            """, new MapSqlParameterSource("permissionCodes", permissionCodes),
            (rs, rowNum) -> Map.entry(rs.getString("code"), rs.getLong("id")))
            .stream()
            .collect(java.util.stream.Collectors.toUnmodifiableMap(
                Map.Entry::getKey,
                Map.Entry::getValue
            ));
    }

    public List<Long> findAssignedUserIds(String roleCode) {
        return jdbc.query("""
            SELECT DISTINCT assignment.user_id
            FROM core_user_project_roles assignment
            JOIN core_roles role
              ON role.id = assignment.role_id
             AND role.deleted = 0
            WHERE role.code = :roleCode
              AND assignment.deleted = 0
            ORDER BY assignment.user_id
            """, new MapSqlParameterSource("roleCode", roleCode),
            (rs, rowNum) -> rs.getLong("user_id"));
    }

    public long findAssignedProjectCount(String roleCode) {
        Long count = jdbc.queryForObject("""
            SELECT COUNT(DISTINCT assignment.project_id)
            FROM core_user_project_roles assignment
            JOIN core_roles role
              ON role.id = assignment.role_id
             AND role.deleted = 0
            WHERE role.code = :roleCode
              AND assignment.deleted = 0
            """, new MapSqlParameterSource("roleCode", roleCode), Long.class);
        return count == null ? 0L : count;
    }

    public Long insertCustomTemplate(
        ProjectRoleTemplateChangeItem change,
        Long operatorId
    ) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update("""
            INSERT INTO core_roles (
                code, name, description, template_type, template_status,
                is_protected, sort_order, row_version,
                created_by, updated_by, deleted
            ) VALUES (
                :code, :name, :description, 'CUSTOM', :status,
                0,
                (SELECT COALESCE(MAX(existing.sort_order), 0) + 10
                 FROM core_roles existing),
                1, :operatorId, :operatorId, 0
            )
            """, templateParameters(change, operatorId), keyHolder);
        Number key = keyHolder.getKey();
        return key == null ? null : key.longValue();
    }

    public void updateCustomTemplate(
        Long roleId,
        ProjectRoleTemplateChangeItem change,
        long expectedVersion,
        Long operatorId
    ) {
        int updated = jdbc.update("""
            UPDATE core_roles
            SET name = :name,
                description = :description,
                template_status = :status,
                row_version = row_version + 1,
                updated_by = :operatorId
            WHERE id = :roleId
              AND template_type = 'CUSTOM'
              AND is_protected = 0
              AND deleted = 0
              AND row_version = :expectedVersion
            """, templateParameters(change, operatorId)
            .addValue("roleId", roleId)
            .addValue("expectedVersion", expectedVersion));
        if (updated != 1) {
            throw new org.springframework.dao.OptimisticLockingFailureException(
                "project role template version changed"
            );
        }
    }

    public void replacePermissions(
        Long roleId,
        List<ProjectRoleTemplatePermissionItem> permissions,
        Map<String, Long> permissionIds,
        Long operatorId
    ) {
        jdbc.update("""
            UPDATE core_role_permissions
            SET deleted = 1,
                updated_by = :operatorId
            WHERE role_id = :roleId
              AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("roleId", roleId)
            .addValue("operatorId", operatorId));
        for (ProjectRoleTemplatePermissionItem permission : permissions) {
            jdbc.update("""
                INSERT INTO core_role_permissions (
                    role_id, permission_id, data_scope,
                    created_by, updated_by, deleted
                ) VALUES (
                    :roleId, :permissionId, :dataScope,
                    :operatorId, :operatorId, 0
                )
                ON DUPLICATE KEY UPDATE
                    data_scope = VALUES(data_scope),
                    updated_by = VALUES(updated_by),
                    deleted = 0
                """, new MapSqlParameterSource()
                .addValue("roleId", roleId)
                .addValue("permissionId", permissionIds.get(permission.permissionCode()))
                .addValue("dataScope", permission.dataScope())
                .addValue("operatorId", operatorId));
        }
    }

    private Map<String, List<ProjectRolePermissionResponse>> findPermissionsByRole(
        Collection<String> roleCodes
    ) {
        List<RolePermissionRecord> rows = jdbc.query("""
            SELECT role.code AS role_code,
                   permission.code AS permission_code,
                   permission.name AS permission_name,
                   permission.module_code,
                   assignment.data_scope
            FROM core_roles role
            JOIN core_role_permissions assignment
              ON assignment.role_id = role.id
             AND assignment.deleted = 0
            JOIN core_permissions permission
              ON permission.id = assignment.permission_id
             AND permission.deleted = 0
            WHERE role.deleted = 0
              AND role.code IN (:roleCodes)
            ORDER BY role.sort_order, permission.module_code, permission.code
            """, new MapSqlParameterSource("roleCodes", roleCodes),
            ProjectRoleTemplateRepository::mapRolePermission);

        Map<String, List<ProjectRolePermissionResponse>> result = new LinkedHashMap<>();
        for (String roleCode : roleCodes) {
            result.put(roleCode, rows.stream()
                .filter(row -> row.roleCode().equals(roleCode))
                .map(RolePermissionRecord::permission)
                .toList());
        }
        return result;
    }

    private Map<String, Long> findAssignmentCounts(Collection<String> roleCodes) {
        List<Map.Entry<String, Long>> rows = jdbc.query("""
            SELECT COALESCE(alias.canonical_role_code, assigned_role.code) AS role_code,
                   COUNT(DISTINCT assignment.id) AS assignment_count
            FROM core_user_project_roles assignment
            JOIN core_roles assigned_role
              ON assigned_role.id = assignment.role_id
             AND assigned_role.deleted = 0
            LEFT JOIN core_role_aliases alias
              ON alias.alias_code = assigned_role.code
             AND alias.deleted = 0
            WHERE assignment.deleted = 0
              AND COALESCE(alias.canonical_role_code, assigned_role.code) IN (:roleCodes)
            GROUP BY COALESCE(alias.canonical_role_code, assigned_role.code)
            """, new MapSqlParameterSource("roleCodes", roleCodes),
            (resultSet, rowNum) -> Map.entry(
                resultSet.getString("role_code"),
                resultSet.getLong("assignment_count")
            ));
        Map<String, Long> result = new LinkedHashMap<>();
        rows.forEach(entry -> result.put(entry.getKey(), entry.getValue()));
        return result;
    }

    private static TemplateRecord mapTemplate(ResultSet resultSet, int rowNum) throws SQLException {
        return new TemplateRecord(
            resultSet.getLong("id"),
            resultSet.getString("code"),
            resultSet.getString("name"),
            resultSet.getString("description"),
            resultSet.getString("template_type"),
            resultSet.getString("template_status"),
            resultSet.getBoolean("is_protected"),
            resultSet.getInt("sort_order"),
            resultSet.getLong("row_version")
        );
    }

    private List<TemplateVersionRecord> queryTemplateVersion(
        String roleCode,
        boolean forUpdate
    ) {
        String sql = """
            SELECT id, code, name, template_type, template_status,
                   is_protected, row_version
            FROM core_roles
            WHERE code = :roleCode
              AND deleted = 0
            """ + (forUpdate ? " FOR UPDATE" : "");
        return jdbc.query(
            sql,
            new MapSqlParameterSource("roleCode", roleCode),
            (rs, rowNum) -> new TemplateVersionRecord(
                rs.getLong("id"),
                rs.getString("code"),
                rs.getString("name"),
                rs.getString("template_type"),
                rs.getString("template_status"),
                rs.getBoolean("is_protected"),
                rs.getLong("row_version")
            )
        );
    }

    private static MapSqlParameterSource templateParameters(
        ProjectRoleTemplateChangeItem change,
        Long operatorId
    ) {
        return new MapSqlParameterSource()
            .addValue("code", change.code())
            .addValue("name", change.name())
            .addValue("description", change.description())
            .addValue("status", change.status())
            .addValue("operatorId", operatorId);
    }

    private static RolePermissionRecord mapRolePermission(ResultSet resultSet, int rowNum)
        throws SQLException {
        String permissionCode = resultSet.getString("permission_code");
        return new RolePermissionRecord(
            resultSet.getString("role_code"),
            new ProjectRolePermissionResponse(
                permissionCode,
                resultSet.getString("permission_name"),
                resultSet.getString("module_code"),
                permissionCode,
                resultSet.getString("data_scope")
            )
        );
    }

    private record TemplateRecord(
        long id,
        String code,
        String name,
        String description,
        String type,
        String status,
        boolean protectedTemplate,
        int sortOrder,
        long rowVersion
    ) {
    }

    public record TemplateVersionRecord(
        Long id,
        String code,
        String name,
        String type,
        String status,
        boolean protectedTemplate,
        long rowVersion
    ) {
    }

    private record RolePermissionRecord(
        String roleCode,
        ProjectRolePermissionResponse permission
    ) {
    }
}
