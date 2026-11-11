package com.zhuoyu.delivery.integration.collaboration;

import com.zhuoyu.delivery.collaboration.project.application.ProjectSpaceInitializationService;
import com.zhuoyu.delivery.collaboration.workspace.TemporaryWorkspaceGateway;
import com.zhuoyu.delivery.core.auth.infrastructure.WebSessionSecrets;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.core.user.application.EmployeeManagementApplicationService;
import com.zhuoyu.delivery.datasteward.asset.application.AssetApplicationService;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.AssetProjectCreateRequest;
import com.zhuoyu.delivery.shared.contract.workspace.TemporaryWorkspaceDtos;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Component
public class TemporaryWorkspaceGatewayAdapter implements TemporaryWorkspaceGateway {
    private static final String WORKSPACE_SELECT = """
        SELECT p.id, p.name, p.asset_source,
            CASE WHEN p.deleted=0 AND p.status='ACTIVE' AND p.asset_status='ACTIVE'
                AND EXISTS (SELECT 1 FROM data_project_storage_workspaces w
                    JOIN data_nas_directory_records d ON d.id=w.root_directory_id AND d.project_id=w.project_id
                    WHERE w.project_id=p.id AND w.storage_mode='OBJECT_PRIMARY'
                        AND w.workspace_status='READY' AND w.deleted=0
                        AND d.deleted=0 AND d.directory_mode='LOGICAL_OBJECT')
                AND EXISTS (SELECT 1 FROM collab_project_spaces s WHERE s.project_id=p.id AND s.status='ACTIVE')
                THEN 'READY' ELSE 'UNAVAILABLE' END AS readiness
        FROM core_projects p
        """;
    private final NamedParameterJdbcTemplate jdbc;
    private final AssetApplicationService assets;
    private final ProjectSpaceInitializationService spaces;
    private final SystemRoleApplicationService roles;
    private final EmployeeManagementApplicationService employees;

    public TemporaryWorkspaceGatewayAdapter(NamedParameterJdbcTemplate jdbc, AssetApplicationService assets,
        ProjectSpaceInitializationService spaces, SystemRoleApplicationService roles,
        EmployeeManagementApplicationService employees) {
        this.jdbc = jdbc;
        this.assets = assets;
        this.spaces = spaces;
        this.roles = roles;
        this.employees = employees;
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TemporaryWorkspaceDtos.TemporaryWorkspaceCreateResult create(Long userId, String key, String name) {
        // Use the same lock order as ordinary project creation, including its global project mutex.
        roles.lockSuperAdminManagementWrite(userId, List.of());
        roles.lockSuperAdminProjectMutation();
        String code = "TMP-" + WebSessionSecrets.sha256Base64Url("temporary-workspace-v1|" + userId + "|" + key);
        List<TemporaryWorkspaceDtos.TemporaryWorkspace> existing = findByCode(code);
        if (!existing.isEmpty()) {
            TemporaryWorkspaceDtos.TemporaryWorkspace workspace = existing.getFirst();
            if (!name.equals(workspace.name()) || !"TEMPORARY".equals(workspace.projectType())) {
                throw new BusinessException("TEMP_WORKSPACE_IDEMPOTENCY_CONFLICT", "此请求标识已用于另一个名称", HttpStatus.CONFLICT);
            }
            requireReady(workspace);
            return new TemporaryWorkspaceDtos.TemporaryWorkspaceCreateResult(workspace, true);
        }
        var result = assets.createProjectLifecycle(userId, new AssetProjectCreateRequest(
            code, name, "OTHER", "UNKNOWN", null, null, "TEMPORARY"));
        spaces.initialize(result.projectId(), userId);
        TemporaryWorkspaceDtos.TemporaryWorkspace workspace = findByCode(code).stream().findFirst()
            .orElseThrow(TemporaryWorkspaceGatewayAdapter::notReady);
        requireReady(workspace);
        return new TemporaryWorkspaceDtos.TemporaryWorkspaceCreateResult(workspace, false);
    }

    private List<TemporaryWorkspaceDtos.TemporaryWorkspace> findByCode(String code) {
        return jdbc.query(WORKSPACE_SELECT + " WHERE p.code=:code",
            new MapSqlParameterSource("code", code), (rs, row) -> new TemporaryWorkspaceDtos.TemporaryWorkspace(
                rs.getLong("id"), rs.getString("asset_source"), rs.getString("name"), rs.getString("readiness")));
    }

    @Override
    public TemporaryWorkspaceDtos.TemporaryWorkspace read(Long projectId) {
        var workspace = jdbc.query(WORKSPACE_SELECT + " WHERE p.id=:projectId AND p.asset_source='TEMPORARY'",
            new MapSqlParameterSource("projectId", projectId), (rs, row) -> new TemporaryWorkspaceDtos.TemporaryWorkspace(
                rs.getLong("id"), rs.getString("asset_source"), rs.getString("name"), rs.getString("readiness")))
            .stream().findFirst().orElseThrow(TemporaryWorkspaceGatewayAdapter::notReady);
        requireReady(workspace);
        return workspace;
    }

    @Override
    public List<TemporaryWorkspaceDtos.TemporaryWorkspaceEmployee> members(Long projectId) {
        var result = jdbc.query("""
            SELECT DISTINCT u.id, u.display_name FROM core_user_project_roles m
            JOIN core_users u ON u.id=m.user_id AND u.account_type='COMPANY' AND u.status='ACTIVE' AND u.deleted=0
            JOIN core_roles r ON r.id=m.role_id AND r.deleted=0 AND r.template_status='ACTIVE'
            WHERE m.project_id=:projectId AND m.deleted=0 ORDER BY u.id LIMIT 501
            """, new MapSqlParameterSource("projectId", projectId), (rs, row) ->
                new TemporaryWorkspaceDtos.TemporaryWorkspaceEmployee(rs.getLong("id"), rs.getString("display_name")));
        if (result.size() > 500) {
            throw new BusinessException("TEMP_WORKSPACE_MEMBER_LIMIT", "成员数量超出当前工作区上限", HttpStatus.CONFLICT);
        }
        return result;
    }

    @Override
    public List<TemporaryWorkspaceDtos.TemporaryWorkspaceEmployee> candidates(String query, int limit) {
        return jdbc.query("""
            SELECT id, display_name FROM core_users
            WHERE account_type='COMPANY' AND status='ACTIVE' AND deleted=0
                AND (:query='' OR LOCATE(:query, display_name)>0 OR LOCATE(:query, username)>0)
            ORDER BY id LIMIT :limit
            """, new MapSqlParameterSource("query", query).addValue("limit", limit), (rs, row) ->
                new TemporaryWorkspaceDtos.TemporaryWorkspaceEmployee(rs.getLong("id"), rs.getString("display_name")));
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void setMember(Long actorId, Long projectId, Long userId, boolean assigned) {
        read(projectId);
        employees.setProjectMembership(actorId, userId, projectId, assigned);
        members(projectId);
    }

    private static void requireReady(TemporaryWorkspaceDtos.TemporaryWorkspace workspace) {
        if (!"READY".equals(workspace.readiness())) throw notReady();
    }

    private static BusinessException notReady() {
        return new BusinessException("TEMP_WORKSPACE_NOT_READY", "临时工作区尚未完整就绪", HttpStatus.CONFLICT);
    }
}
