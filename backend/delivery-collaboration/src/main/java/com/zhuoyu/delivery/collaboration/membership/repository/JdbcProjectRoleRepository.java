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
import java.util.Optional;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class JdbcProjectRoleRepository implements ProjectRoleRepository {

    private static final RowMapper<ProjectRole> ROLE_ROW_MAPPER = JdbcProjectRoleRepository::mapRole;

    private final NamedParameterJdbcTemplate jdbcTemplate;
    private com.zhuoyu.delivery.collaboration.membership.application.SimpleProjectPermissions simplePermissions;

    @org.springframework.beans.factory.annotation.Autowired
    public void setSimplePermissions(com.zhuoyu.delivery.collaboration.membership.application.SimpleProjectPermissions permissions) {
        this.simplePermissions = permissions;
    }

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
    @Transactional
    public void ensureMissingDefaults(Long projectId, Long createdBy) {
        for (RoleTemplate template : DefaultProjectRoleCatalog.templates()) {
            int created = jdbcTemplate.update("""
                INSERT INTO collab_roles(project_id,code,name,description,role_type,status,created_by)
                SELECT :projectId,:code,:name,:description,'SYSTEM','ACTIVE',:createdBy
                WHERE NOT EXISTS(SELECT 1 FROM collab_roles WHERE project_id=:projectId AND code=:code)
                """, new MapSqlParameterSource("projectId", projectId).addValue("code", template.code().code())
                    .addValue("name", template.name()).addValue("description", template.description()).addValue("createdBy", createdBy));
            if (created == 1) {
                ProjectRole role = requireByCode(projectId, template.code().code());
                seedPermissions(projectId, role.id(), template.permissions(), createdBy);
            }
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
    @Transactional(propagation = Propagation.MANDATORY)
    public List<ProjectRole> findActiveForMemberForUpdate(Long projectId, Long memberId) {
        return jdbcTemplate.query("""
            SELECT r.id, r.project_id, r.code, r.name, r.description, r.role_type, r.status
            FROM collab_member_roles mr
            JOIN collab_roles r ON r.project_id = mr.project_id
                AND r.id = mr.role_id
                AND r.status = 'ACTIVE'
            WHERE mr.project_id = :projectId
              AND mr.member_id = :memberId
            ORDER BY r.id
            FOR UPDATE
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
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<ProjectRole> findByProjectAndIdForUpdate(Long projectId, Long roleId) {
        List<ProjectRole> rows = jdbcTemplate.query("""
            SELECT id, project_id, code, name, description, role_type, status
            FROM collab_roles
            WHERE project_id = :projectId
              AND id = :roleId
            FOR UPDATE
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("roleId", roleId), ROLE_ROW_MAPPER);
        return rows.stream().findFirst();
    }

    @Override
    public List<ProjectPermission> findEffectivePermissions(Long projectId, Long memberId) {
        if (simplePermissions != null && simplePermissions.enabled()) {
            List<Long> users = jdbcTemplate.queryForList("""
                SELECT user_id FROM collab_project_members
                WHERE project_id=:projectId AND id=:memberId AND status='ACTIVE' AND member_type='INTERNAL'
                """, new MapSqlParameterSource("projectId", projectId).addValue("memberId", memberId), Long.class);
            return users.size() == 1 ? simplePermissions.resolve(projectId, users.getFirst()) : List.of();
        }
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
    public boolean removeAssignment(Long projectId, Long memberId, Long roleId) {
        int deleted = jdbcTemplate.update("""
            DELETE FROM collab_member_roles
            WHERE project_id = :projectId
              AND member_id = :memberId
              AND role_id = :roleId
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("memberId", memberId)
            .addValue("roleId", roleId));
        return deleted == 1;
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
    @Transactional(propagation = Propagation.MANDATORY)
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

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean updateCustomRole(
        Long projectId,
        Long roleId,
        String name,
        String description,
        List<ProjectPermission> permissions,
        Long updatedBy
    ) {
        int updated = jdbcTemplate.update("""
            UPDATE collab_roles
            SET name = :name,
                description = :description
            WHERE project_id = :projectId
              AND id = :roleId
              AND role_type = 'CUSTOM'
              AND status = 'ACTIVE'
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("roleId", roleId)
            .addValue("name", name)
            .addValue("description", description));
        if (updated != 1) {
            return false;
        }
        jdbcTemplate.update("""
            DELETE FROM collab_role_permissions
            WHERE project_id = :projectId
              AND role_id = :roleId
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("roleId", roleId));
        seedPermissions(projectId, roleId, permissions, updatedBy);
        return true;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean disableCustomRole(Long projectId, Long roleId) {
        int updated = jdbcTemplate.update("""
            UPDATE collab_roles
            SET status = 'DISABLED'
            WHERE project_id = :projectId
              AND id = :roleId
              AND role_type = 'CUSTOM'
              AND status = 'ACTIVE'
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("roleId", roleId));
        return updated == 1;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public RoleUsage lockUsage(Long projectId, Long roleId) {
        List<MemberUsage> memberUsages = jdbcTemplate.query("""
            SELECT m.id, m.member_type
            FROM collab_member_roles mr
            JOIN collab_project_members m
              ON m.project_id = mr.project_id
             AND m.id = mr.member_id
            WHERE mr.project_id = :projectId
              AND mr.role_id = :roleId
              AND m.status = 'ACTIVE'
            ORDER BY m.id
            FOR UPDATE
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("roleId", roleId),
            (resultSet, rowNum) -> new MemberUsage(
                resultSet.getLong("id"),
                "EXTERNAL".equals(resultSet.getString("member_type"))
            ));
        List<Long> invitationIds = jdbcTemplate.query("""
            SELECT id
            FROM collab_web_invitations
            WHERE project_id = :projectId
              AND role_id = :roleId
              AND status = 'ISSUED'
              AND activated_at IS NULL
              AND revoked_at IS NULL
              AND expires_at > CURRENT_TIMESTAMP
            ORDER BY id
            FOR UPDATE
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("roleId", roleId),
            (resultSet, rowNum) -> resultSet.getLong("id"));
        boolean invitationPresent = !invitationIds.isEmpty();
        return new RoleUsage(
            memberUsages.stream().map(MemberUsage::memberId).toList(),
            invitationPresent || memberUsages.stream().anyMatch(MemberUsage::external),
            invitationPresent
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

    private record MemberUsage(Long memberId, boolean external) {
    }
}
