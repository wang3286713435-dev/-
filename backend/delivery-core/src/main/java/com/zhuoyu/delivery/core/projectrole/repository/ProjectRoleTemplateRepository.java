package com.zhuoyu.delivery.core.projectrole.repository;

import com.zhuoyu.delivery.core.projectrole.dto.ProjectPermissionResponse;
import com.zhuoyu.delivery.core.projectrole.dto.ProjectRolePermissionResponse;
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
import org.springframework.stereotype.Repository;

@Repository
public class ProjectRoleTemplateRepository {

    private final NamedParameterJdbcTemplate jdbc;

    public ProjectRoleTemplateRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<ProjectRoleTemplateResponse> findTemplates() {
        List<TemplateRecord> templates = jdbc.query("""
            SELECT code, name, description, template_type, template_status,
                   is_protected, sort_order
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
                assignmentCounts.getOrDefault(template.code(), 0L)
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
            resultSet.getString("code"),
            resultSet.getString("name"),
            resultSet.getString("description"),
            resultSet.getString("template_type"),
            resultSet.getString("template_status"),
            resultSet.getBoolean("is_protected"),
            resultSet.getInt("sort_order")
        );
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
        String code,
        String name,
        String description,
        String type,
        String status,
        boolean protectedTemplate,
        int sortOrder
    ) {
    }

    private record RolePermissionRecord(
        String roleCode,
        ProjectRolePermissionResponse permission
    ) {
    }
}
