package com.zhuoyu.delivery.collaboration.membership.repository;

import com.zhuoyu.delivery.collaboration.membership.domain.DefaultProjectRoleCatalog;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectRole;
import com.zhuoyu.delivery.collaboration.membership.domain.RoleTemplate;
import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class JdbcProjectRoleRepository implements ProjectRoleRepository {

    private static final RowMapper<ProjectRole> ROLE_ROW_MAPPER = JdbcProjectRoleRepository::mapRole;

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public JdbcProjectRoleRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    @Transactional
    public void seedDefaults(Long projectId, Long createdBy) {
        for (RoleTemplate template : DefaultProjectRoleCatalog.templates()) {
            jdbcTemplate.update("""
                INSERT IGNORE INTO collab_roles (
                    project_id, code, name, description, role_type, status, created_by
                ) VALUES (
                    :projectId, :code, :name, :description, 'SYSTEM', 'ACTIVE', :createdBy
                )
                """, new MapSqlParameterSource()
                .addValue("projectId", projectId)
                .addValue("code", template.code().code())
                .addValue("name", template.name())
                .addValue("description", template.description())
                .addValue("createdBy", createdBy));
            ProjectRole role = requireByCode(projectId, template.code().code());
            seedPermissions(projectId, role.id(), template.permissions(), createdBy);
        }
    }

    @Override
    public ProjectRole requireByCode(Long projectId, String roleCode) {
        List<ProjectRole> rows = jdbcTemplate.query("""
            SELECT id, project_id, code, name, description, role_type, status
            FROM collab_roles
            WHERE project_id = :projectId
              AND code = :roleCode
              AND status = 'ACTIVE'
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("roleCode", roleCode), ROLE_ROW_MAPPER);
        return rows.stream().findFirst()
            .orElseThrow(() -> new IllegalStateException("当前项目缺少角色: " + roleCode));
    }

    @Override
    public boolean memberHasRole(Long projectId, Long memberId, String roleCode) {
        Long count = jdbcTemplate.queryForObject("""
            SELECT COUNT(*)
            FROM collab_member_roles mr
            JOIN collab_roles r ON r.project_id = mr.project_id
                AND r.id = mr.role_id
                AND r.status = 'ACTIVE'
            WHERE mr.project_id = :projectId
              AND mr.member_id = :memberId
              AND r.code = :roleCode
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("memberId", memberId)
            .addValue("roleCode", roleCode), Long.class);
        return count != null && count > 0;
    }

    @Override
    public List<ProjectRole> findActiveForMember(Long projectId, Long memberId) {
        return jdbcTemplate.query("""
            SELECT r.id, r.project_id, r.code, r.name, r.description, r.role_type, r.status
            FROM collab_member_roles mr
            JOIN collab_roles r ON r.project_id = mr.project_id
                AND r.id = mr.role_id
                AND r.status = 'ACTIVE'
            WHERE mr.project_id = :projectId
              AND mr.member_id = :memberId
            ORDER BY CASE WHEN r.code = 'PROJECT_OWNER' THEN 0 ELSE 1 END, r.id
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("memberId", memberId), ROLE_ROW_MAPPER);
    }

    @Override
    public List<ProjectRole> findActiveByIds(Long projectId, List<Long> roleIds) {
        if (roleIds.isEmpty()) {
            return List.of();
        }
        return jdbcTemplate.query("""
            SELECT id, project_id, code, name, description, role_type, status
            FROM collab_roles
            WHERE project_id = :projectId
              AND id IN (:roleIds)
              AND status = 'ACTIVE'
            ORDER BY id
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("roleIds", roleIds), ROLE_ROW_MAPPER);
    }

    @Override
    public List<ProjectPermission> findEffectivePermissions(Long projectId, Long memberId) {
        return jdbcTemplate.query("""
            SELECT DISTINCT rp.module_code, rp.action_code, rp.data_scope
            FROM collab_member_roles mr
            JOIN collab_roles r ON r.project_id = mr.project_id
                AND r.id = mr.role_id
                AND r.status = 'ACTIVE'
            JOIN collab_role_permissions rp ON rp.project_id = mr.project_id
                AND rp.role_id = mr.role_id
            WHERE mr.project_id = :projectId
              AND mr.member_id = :memberId
            ORDER BY rp.module_code, rp.action_code, rp.data_scope
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("memberId", memberId), JdbcProjectRoleRepository::mapPermission);
    }

    @Override
    public List<ProjectPermission> findPermissionsForRoles(Long projectId, List<Long> roleIds) {
        if (roleIds.isEmpty()) {
            return List.of();
        }
        return jdbcTemplate.query("""
            SELECT DISTINCT rp.module_code, rp.action_code, rp.data_scope
            FROM collab_role_permissions rp
            JOIN collab_roles r ON r.project_id = rp.project_id
                AND r.id = rp.role_id
                AND r.status = 'ACTIVE'
            WHERE rp.project_id = :projectId
              AND rp.role_id IN (:roleIds)
            ORDER BY rp.module_code, rp.action_code, rp.data_scope
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("roleIds", roleIds), JdbcProjectRoleRepository::mapPermission);
    }

    @Override
    public void assignIfAbsent(Long projectId, Long memberId, Long roleId, Long assignedBy) {
        jdbcTemplate.update("""
            INSERT IGNORE INTO collab_member_roles (
                project_id, member_id, role_id, assigned_by
            ) VALUES (
                :projectId, :memberId, :roleId, :assignedBy
            )
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("memberId", memberId)
            .addValue("roleId", roleId)
            .addValue("assignedBy", assignedBy));
    }

    @Override
    @Transactional
    public void replaceAssignments(Long projectId, Long memberId, List<Long> roleIds, Long assignedBy) {
        jdbcTemplate.update("""
            DELETE FROM collab_member_roles
            WHERE project_id = :projectId
              AND member_id = :memberId
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("memberId", memberId));
        for (Long roleId : roleIds) {
            assignIfAbsent(projectId, memberId, roleId, assignedBy);
        }
    }

    @Override
    @Transactional
    public ProjectRole createCustomRole(
        Long projectId,
        String code,
        String name,
        String description,
        List<ProjectPermission> permissions,
        Long createdBy
    ) {
        var keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO collab_roles (
                project_id, code, name, description, role_type, status, created_by
            ) VALUES (
                :projectId, :code, :name, :description, 'CUSTOM', 'ACTIVE', :createdBy
            )
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("code", code)
            .addValue("name", name)
            .addValue("description", description)
            .addValue("createdBy", createdBy), keyHolder, new String[] {"id"});
        Long roleId = Objects.requireNonNull(keyHolder.getKey(), "custom role id").longValue();
        seedPermissions(projectId, roleId, permissions, createdBy);
        return new ProjectRole(
            roleId,
            projectId,
            code,
            name,
            description,
            ProjectRole.Type.CUSTOM,
            ProjectRole.Status.ACTIVE
        );
    }

    private void seedPermissions(
        Long projectId,
        Long roleId,
        List<ProjectPermission> permissions,
        Long createdBy
    ) {
        for (ProjectPermission permission : permissions) {
            jdbcTemplate.update("""
                INSERT IGNORE INTO collab_role_permissions (
                    project_id, role_id, module_code, action_code, data_scope, created_by
                ) VALUES (
                    :projectId, :roleId, :moduleCode, :actionCode, :dataScope, :createdBy
                )
                """, new MapSqlParameterSource()
                .addValue("projectId", projectId)
                .addValue("roleId", roleId)
                .addValue("moduleCode", permission.moduleCode())
                .addValue("actionCode", permission.actionCode())
                .addValue("dataScope", permission.dataScope().name())
                .addValue("createdBy", createdBy));
        }
    }

    private static ProjectRole mapRole(ResultSet resultSet, int rowNum) throws SQLException {
        return new ProjectRole(
            resultSet.getLong("id"),
            resultSet.getLong("project_id"),
            resultSet.getString("code"),
            resultSet.getString("name"),
            resultSet.getString("description"),
            ProjectRole.Type.valueOf(resultSet.getString("role_type")),
            ProjectRole.Status.valueOf(resultSet.getString("status"))
        );
    }

    private static ProjectPermission mapPermission(ResultSet resultSet, int rowNum) throws SQLException {
        return new ProjectPermission(
            resultSet.getString("module_code"),
            resultSet.getString("action_code"),
            DataScope.valueOf(resultSet.getString("data_scope"))
        );
    }
}
