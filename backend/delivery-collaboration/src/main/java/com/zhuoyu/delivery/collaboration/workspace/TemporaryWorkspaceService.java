package com.zhuoyu.delivery.collaboration.workspace;

import com.zhuoyu.delivery.collaboration.webauth.CollaborationWebAuthService;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.shared.contract.workspace.TemporaryWorkspaceDtos;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import java.util.List;

@Service
public class TemporaryWorkspaceService {
    private final CollaborationWebAuthService auth;
    private final SystemRoleApplicationService roles;
    private final AuthorizationGateway authorization;
    private final TemporaryWorkspaceGateway gateway;

    public TemporaryWorkspaceService(CollaborationWebAuthService auth, SystemRoleApplicationService roles,
        AuthorizationGateway authorization, TemporaryWorkspaceGateway gateway) {
        this.auth = auth;
        this.roles = roles;
        this.authorization = authorization;
        this.gateway = gateway;
    }

    public TemporaryWorkspaceDtos.TemporaryWorkspaceCreateResult create(String cookie, String csrf, String key,
        TemporaryWorkspaceDtos.TemporaryWorkspaceCreateRequest request) {
        Long userId = auth.requireLobbyUserAndCsrf(cookie, csrf).userId();
        roles.requireSuperAdmin(userId);
        requireSimpleMode();
        String name = request == null || request.name() == null ? "" : request.name().strip();
        if (name.isEmpty() || name.length() > 255 || name.codePoints().anyMatch(Character::isISOControl)) {
            throw new BusinessException("TEMP_WORKSPACE_NAME_INVALID", "请输入不超过255字的工作区名称", HttpStatus.BAD_REQUEST);
        }
        if (key == null || !key.matches("[A-Za-z0-9._:-]{8,128}")) {
            throw new BusinessException("TEMP_WORKSPACE_IDEMPOTENCY_REQUIRED", "缺少有效的幂等请求标识", HttpStatus.BAD_REQUEST);
        }
        return gateway.create(userId, key, name);
    }

    public TemporaryWorkspaceDtos.TemporaryWorkspaceCapabilities capabilities(String cookie) {
        Long userId = auth.requireLobbyUser(cookie).userId();
        boolean administrator = roles.isSuperAdmin(userId);
        return new TemporaryWorkspaceDtos.TemporaryWorkspaceCapabilities(administrator ? "SUPER_ADMIN" : "EMPLOYEE",
            administrator && authorization.usesSimpleProjectMembership(), TemporaryWorkspaceDtos.MODEL_UPLOAD_FORMATS);
    }

    public TemporaryWorkspaceDtos.TemporaryWorkspace read(String cookie, Long projectId) {
        Long actorId = auth.requireLobbyUser(cookie).userId();
        authorization.requireAllowed(actorId, projectId, "CORE_PROJECT_SWITCH", "PROJECT");
        requireSimpleMode();
        return gateway.read(projectId);
    }

    public List<TemporaryWorkspaceDtos.TemporaryWorkspaceEmployee> members(String cookie, Long projectId) {
        read(cookie, projectId);
        return gateway.members(projectId);
    }

    public List<TemporaryWorkspaceDtos.TemporaryWorkspaceEmployee> candidates(String cookie, String query, int limit) {
        Long actorId = auth.requireLobbyUser(cookie).userId();
        roles.requireSuperAdmin(actorId);
        requireSimpleMode();
        if (limit < 1 || limit > 50 || (query != null && query.length() > 100)) {
            throw new BusinessException("TEMP_WORKSPACE_QUERY_INVALID", "查询范围无效", HttpStatus.BAD_REQUEST);
        }
        return gateway.candidates(query == null ? "" : query.strip(), limit);
    }

    public List<TemporaryWorkspaceDtos.TemporaryWorkspaceEmployee> setMember(String cookie, String csrf, Long projectId,
        Long userId, boolean assigned) {
        Long actorId = auth.requireLobbyUserAndCsrf(cookie, csrf).userId();
        roles.requireSuperAdmin(actorId);
        requireSimpleMode();
        gateway.read(projectId);
        gateway.setMember(actorId, projectId, userId, assigned);
        return gateway.members(projectId);
    }

    private void requireSimpleMode() {
        if (!authorization.usesSimpleProjectMembership()) {
            throw new BusinessException("TEMP_WORKSPACE_NOT_CONFIGURED", "临时工作区尚未配置，请联系管理员", HttpStatus.SERVICE_UNAVAILABLE);
        }
    }
}
