package com.zhuoyu.delivery.core.rbac.repository;

import com.zhuoyu.delivery.core.rbac.domain.PermissionGrant;
import com.zhuoyu.delivery.core.rbac.domain.ScopedPermissionGrant;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class PermissionRepository {

    private static final RowMapper<PermissionGrant> PERMISSION_ROW_MAPPER = PermissionRepository::mapPermission;

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public PermissionRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public boolean hasActiveProjectMembership(Long userId, Long projectId) {
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM core_user_project_roles upr
                JOIN core_users u ON u.id=upr.user_id AND u.deleted=0 AND u.status='ACTIVE' AND u.account_type='COMPANY'
                JOIN core_projects p ON p.id=upr.project_id AND p.deleted=0 AND p.status='ACTIVE'
                    AND COALESCE(p.asset_status,'ACTIVE') <> 'ARCHIVED'
                JOIN core_roles r ON r.id=upr.role_id AND r.deleted=0 AND r.template_status='ACTIVE'
                WHERE upr.user_id=:userId AND upr.project_id=:projectId AND upr.deleted=0)
            """, new MapSqlParameterSource("userId", userId).addValue("projectId", projectId), Boolean.class));
    }

    public Optional<Long> findActiveUserAuthVersion(Long userId) {
        List<Long> versions = jdbcTemplate.query("""
            SELECT auth_version
            FROM core_users
            WHERE id = :userId
              AND status = 'ACTIVE'
              AND deleted = 0
            """, new MapSqlParameterSource("userId", userId),
            (resultSet, rowNum) -> resultSet.getLong("auth_version"));
        return versions.stream().findFirst();
    }

    public List<PermissionGrant> findByUserAndProject(Long userId, Long projectId) {
        String sql = """
            SELECT DISTINCT p.code, p.name
            FROM core_user_project_roles upr
            JOIN core_projects project ON project.id = upr.project_id
                AND project.deleted = 0
                AND project.status = 'ACTIVE'
                AND COALESCE(project.asset_status, 'ACTIVE') <> 'ARCHIVED'
            JOIN core_roles r ON r.id = upr.role_id
                AND r.deleted = 0
                AND r.template_status = 'ACTIVE'
            JOIN core_role_permissions rp ON rp.role_id = upr.role_id AND rp.deleted = 0
            JOIN core_permissions p ON p.id = rp.permission_id AND p.deleted = 0
            WHERE upr.user_id = :userId AND upr.project_id = :projectId AND upr.deleted = 0
            ORDER BY p.code
            """;
        MapSqlParameterSource parameters = new MapSqlParameterSource()
            .addValue("userId", userId)
            .addValue("projectId", projectId);
        return jdbcTemplate.query(sql, parameters, PERMISSION_ROW_MAPPER);
    }

    public List<PermissionGrant> findByUser(Long userId) {
        String sql = """
            SELECT DISTINCT p.code, p.name
            FROM core_user_project_roles upr
            JOIN core_projects project ON project.id = upr.project_id
                AND project.deleted = 0
                AND project.status = 'ACTIVE'
                AND COALESCE(project.asset_status, 'ACTIVE') <> 'ARCHIVED'
            JOIN core_roles r ON r.id = upr.role_id
                AND r.deleted = 0
                AND r.template_status = 'ACTIVE'
            JOIN core_role_permissions rp ON rp.role_id = upr.role_id AND rp.deleted = 0
            JOIN core_permissions p ON p.id = rp.permission_id AND p.deleted = 0
            WHERE upr.user_id = :userId AND upr.deleted = 0
            ORDER BY p.code
            """;
        return jdbcTemplate.query(sql, new MapSqlParameterSource("userId", userId), PERMISSION_ROW_MAPPER);
    }

    public List<ScopedPermissionGrant> findEffectiveByUserAndProject(Long userId, Long projectId) {
        String sql = """
            SELECT permission.code, permission.name,
                   GROUP_CONCAT(
                       DISTINCT assignment.data_scope
                       ORDER BY FIELD(assignment.data_scope, 'PROJECT', 'SHARED', 'DISCIPLINE', 'UNIT', 'SELF')
                       SEPARATOR ','
                   ) AS data_scopes
            FROM core_user_project_roles user_role
            JOIN core_projects project ON project.id = user_role.project_id
                AND project.deleted = 0
                AND project.status = 'ACTIVE'
                AND COALESCE(project.asset_status, 'ACTIVE') <> 'ARCHIVED'
            JOIN core_roles role ON role.id = user_role.role_id
                AND role.deleted = 0
                AND role.template_status = 'ACTIVE'
            JOIN core_role_permissions assignment ON assignment.role_id = role.id
                AND assignment.deleted = 0
            JOIN core_permissions permission ON permission.id = assignment.permission_id
                AND permission.deleted = 0
            WHERE user_role.user_id = :userId
              AND user_role.project_id = :projectId
              AND user_role.deleted = 0
            GROUP BY permission.id, permission.code, permission.name
            ORDER BY permission.code
            """;
        return jdbcTemplate.query(
            sql,
            new MapSqlParameterSource()
                .addValue("userId", userId)
                .addValue("projectId", projectId),
            PermissionRepository::mapScopedPermission
        );
    }

    public Map<Long, List<String>> findEffectiveScopesByUserAndProjects(
        Long userId,
        Collection<Long> projectIds,
        String permissionCode
    ) {
        if (projectIds == null || projectIds.isEmpty()) {
            return Map.of();
        }
        List<ProjectPermissionScope> rows = jdbcTemplate.query("""
            SELECT DISTINCT user_role.project_id, assignment.data_scope
            FROM core_user_project_roles user_role
            JOIN core_projects project ON project.id = user_role.project_id
                AND project.deleted = 0
                AND project.status = 'ACTIVE'
                AND COALESCE(project.asset_status, 'ACTIVE') <> 'ARCHIVED'
            JOIN core_roles role ON role.id = user_role.role_id
                AND role.deleted = 0
                AND role.template_status = 'ACTIVE'
            JOIN core_role_permissions assignment ON assignment.role_id = role.id
                AND assignment.deleted = 0
            JOIN core_permissions permission ON permission.id = assignment.permission_id
                AND permission.deleted = 0
            WHERE user_role.user_id = :userId
              AND user_role.project_id IN (:projectIds)
              AND user_role.deleted = 0
              AND permission.code = :permissionCode
            ORDER BY user_role.project_id,
                     FIELD(assignment.data_scope, 'PROJECT', 'SHARED', 'DISCIPLINE', 'UNIT', 'SELF')
            """,
            new MapSqlParameterSource()
                .addValue("userId", userId)
                .addValue("projectIds", projectIds)
                .addValue("permissionCode", permissionCode),
            (resultSet, rowNum) -> new ProjectPermissionScope(
                resultSet.getLong("project_id"),
                resultSet.getString("data_scope")
            )
        );
        Map<Long, LinkedHashSet<String>> scopesByProject = new LinkedHashMap<>();
        rows.forEach(row -> scopesByProject
            .computeIfAbsent(row.projectId(), ignored -> new LinkedHashSet<>())
            .add(row.dataScope()));
        Map<Long, List<String>> result = new LinkedHashMap<>();
        scopesByProject.forEach((projectId, scopes) -> result.put(projectId, List.copyOf(scopes)));
        return result;
    }

    public List<Long> findAllowedUserIdsForProject(
        Long projectId,
        Collection<Long> userIds,
        String permissionCode,
        String requestedScope
    ) {
        if (userIds == null || userIds.isEmpty()) {
            return List.of();
        }
        return jdbcTemplate.query("""
            SELECT DISTINCT candidate.id
            FROM core_users candidate
            JOIN core_projects project
              ON project.id = :projectId
             AND project.deleted = 0
             AND project.status = 'ACTIVE'
             AND COALESCE(project.asset_status, 'ACTIVE') <> 'ARCHIVED'
            WHERE candidate.id IN (:userIds)
              AND candidate.account_type = 'COMPANY'
              AND candidate.status = 'ACTIVE'
              AND candidate.deleted = 0
              AND EXISTS (
                  SELECT 1
                  FROM core_permissions catalog_permission
                  WHERE catalog_permission.code = :permissionCode
                    AND catalog_permission.deleted = 0
              )
              AND (
                  EXISTS (
                      SELECT 1
                      FROM core_user_system_roles system_assignment
                      JOIN core_system_roles system_role
                        ON system_role.id = system_assignment.system_role_id
                       AND system_role.code = 'SUPER_ADMIN'
                       AND system_role.deleted = 0
                      WHERE system_assignment.user_id = candidate.id
                        AND system_assignment.deleted = 0
                  )
                  OR (
                      NOT EXISTS (
                          SELECT 1
                          FROM core_user_project_denials project_denial
                          WHERE project_denial.user_id = candidate.id
                            AND project_denial.project_id = project.id
                            AND project_denial.deleted = 0
                      )
                      AND NOT EXISTS (
                          SELECT 1
                          FROM core_user_permission_denials permission_denial
                          JOIN core_permissions denied_permission
                            ON denied_permission.id = permission_denial.permission_id
                           AND denied_permission.deleted = 0
                           AND denied_permission.code = :permissionCode
                          WHERE permission_denial.user_id = candidate.id
                            AND permission_denial.deleted = 0
                            AND (
                                permission_denial.project_id IS NULL
                                OR permission_denial.project_id = project.id
                            )
                      )
                      AND (
                          EXISTS (
                              SELECT 1
                              FROM core_user_project_roles user_role
                              JOIN core_roles role
                                ON role.id = user_role.role_id
                               AND role.deleted = 0
                               AND role.template_status = 'ACTIVE'
                              JOIN core_role_permissions assignment
                                ON assignment.role_id = role.id
                               AND assignment.deleted = 0
                              JOIN core_permissions permission
                                ON permission.id = assignment.permission_id
                               AND permission.deleted = 0
                              WHERE user_role.user_id = candidate.id
                                AND user_role.project_id = project.id
                                AND user_role.deleted = 0
                                AND permission.code = :permissionCode
                                AND (
                                    assignment.data_scope = 'PROJECT'
                                    OR assignment.data_scope = :requestedScope
                                    OR (
                                        :requestedScope = 'SELF'
                                        AND assignment.data_scope IN (
                                            'UNIT', 'DISCIPLINE', 'SHARED'
                                        )
                                    )
                                )
                          )
                          OR EXISTS (
                              SELECT 1
                              FROM core_user_system_roles management_assignment
                              JOIN core_system_roles management_role
                                ON management_role.id = management_assignment.system_role_id
                               AND management_role.code = 'COMPANY_MANAGEMENT'
                               AND management_role.deleted = 0
                              WHERE management_assignment.user_id = candidate.id
                                AND management_assignment.deleted = 0
                          )
                          OR EXISTS (
                              SELECT 1
                              FROM core_organization_units organization
                              JOIN core_organization_unit_system_roles organization_assignment
                                ON organization_assignment.organization_unit_id = organization.id
                               AND organization_assignment.deleted = 0
                              JOIN core_system_roles inherited_role
                                ON inherited_role.id = organization_assignment.system_role_id
                               AND inherited_role.code = 'COMPANY_MANAGEMENT'
                               AND inherited_role.deleted = 0
                              WHERE organization.id = candidate.organization_unit_id
                                AND organization.status = 'ACTIVE'
                          )
                      )
                  )
              )
            ORDER BY candidate.id
            """,
            new MapSqlParameterSource()
                .addValue("projectId", projectId)
                .addValue("userIds", userIds)
                .addValue("permissionCode", permissionCode)
                .addValue("requestedScope", requestedScope),
            (resultSet, rowNum) -> resultSet.getLong("id")
        );
    }

    public List<ScopedPermissionGrant> findAllEffective() {
        return jdbcTemplate.query("""
            SELECT code, name, 'PROJECT' AS data_scopes
            FROM core_permissions
            WHERE deleted = 0
            ORDER BY code
            """, new MapSqlParameterSource(), PermissionRepository::mapScopedPermission);
    }

    public Set<String> findDeniedPermissionCodes(Long userId, Long projectId) {
        return Set.copyOf(jdbcTemplate.query("""
            SELECT DISTINCT permission.code
            FROM core_user_permission_denials denial
            JOIN core_permissions permission
              ON permission.id = denial.permission_id
             AND permission.deleted = 0
            WHERE denial.user_id = :userId
              AND denial.deleted = 0
              AND (denial.project_id IS NULL OR denial.project_id = :projectId)
            ORDER BY permission.code
            """, new MapSqlParameterSource()
            .addValue("userId", userId)
            .addValue("projectId", projectId),
            (resultSet, rowNum) -> resultSet.getString("code")));
    }

    public boolean isProjectDenied(Long userId, Long projectId) {
        Integer count = jdbcTemplate.queryForObject("""
            SELECT COUNT(*)
            FROM core_user_project_denials
            WHERE user_id = :userId
              AND project_id = :projectId
              AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("userId", userId)
            .addValue("projectId", projectId), Integer.class);
        return count != null && count > 0;
    }

    public Set<Long> findDeniedProjectIds(
        Long userId,
        Collection<Long> projectIds,
        String permissionCode
    ) {
        if (projectIds == null || projectIds.isEmpty()) {
            return Set.of();
        }
        return Set.copyOf(jdbcTemplate.query("""
            SELECT denied.project_id
            FROM (
                SELECT project_denial.project_id
                FROM core_user_project_denials project_denial
                WHERE project_denial.user_id = :userId
                  AND project_denial.project_id IN (:projectIds)
                  AND project_denial.deleted = 0
                UNION
                SELECT project.id
                FROM core_projects project
                JOIN core_user_permission_denials permission_denial
                  ON permission_denial.user_id = :userId
                 AND permission_denial.deleted = 0
                 AND (
                     permission_denial.project_id IS NULL
                     OR permission_denial.project_id = project.id
                 )
                JOIN core_permissions permission
                  ON permission.id = permission_denial.permission_id
                 AND permission.deleted = 0
                 AND permission.code = :permissionCode
                WHERE project.id IN (:projectIds)
            ) denied
            ORDER BY denied.project_id
            """, new MapSqlParameterSource()
            .addValue("userId", userId)
            .addValue("projectIds", projectIds)
            .addValue("permissionCode", permissionCode),
            (resultSet, rowNum) -> resultSet.getLong("project_id")));
    }

    public boolean existsActivePermission(String permissionCode) {
        Integer count = jdbcTemplate.queryForObject("""
            SELECT COUNT(*)
            FROM core_permissions
            WHERE code = :permissionCode
              AND deleted = 0
            """, new MapSqlParameterSource("permissionCode", permissionCode), Integer.class);
        return count != null && count > 0;
    }

    public List<Long> findActiveProjectIds(Collection<Long> projectIds) {
        if (projectIds == null || projectIds.isEmpty()) {
            return List.of();
        }
        return jdbcTemplate.query("""
            SELECT id
            FROM core_projects
            WHERE id IN (:projectIds)
              AND deleted = 0
              AND status = 'ACTIVE'
              AND COALESCE(asset_status, 'ACTIVE') <> 'ARCHIVED'
            ORDER BY id
            """, new MapSqlParameterSource("projectIds", projectIds),
            (resultSet, rowNum) -> resultSet.getLong("id"));
    }

    public boolean isActiveProject(Long projectId) {
        Integer count = jdbcTemplate.queryForObject("""
            SELECT COUNT(*)
            FROM core_projects
            WHERE id = :projectId
              AND deleted = 0
              AND status = 'ACTIVE'
              AND COALESCE(asset_status, 'ACTIVE') <> 'ARCHIVED'
            """, new MapSqlParameterSource("projectId", projectId), Integer.class);
        return count != null && count > 0;
    }

    private static PermissionGrant mapPermission(ResultSet resultSet, int rowNum) throws SQLException {
        return new PermissionGrant(resultSet.getString("code"), resultSet.getString("name"));
    }

    private static ScopedPermissionGrant mapScopedPermission(ResultSet resultSet, int rowNum)
        throws SQLException {
        String dataScopes = resultSet.getString("data_scopes");
        return new ScopedPermissionGrant(
            resultSet.getString("code"),
            resultSet.getString("name"),
            dataScopes == null || dataScopes.isBlank() ? List.of() : List.of(dataScopes.split(","))
        );
    }

    private record ProjectPermissionScope(Long projectId, String dataScope) {
    }
}
