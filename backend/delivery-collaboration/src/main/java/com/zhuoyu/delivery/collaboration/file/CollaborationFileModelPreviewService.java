package com.zhuoyu.delivery.collaboration.file;

import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.FileModelPreviewResult;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ModelPreviewAction;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ProjectBimLwDashboard;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.AutomationPolicyUpdateRequest;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.AutomationPolicyView;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.PriorityUpdateResult;
import com.zhuoyu.delivery.collaboration.membership.application.ProjectOwnerActionGuard;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;

@Service
public class CollaborationFileModelPreviewService {

    private static final ProjectPermission BIM_VIEW =
        new ProjectPermission("BIM", "VIEW", DataScope.PROJECT);
    private static final Set<ModelPreviewAction> V1_ACTIONS = Set.of(
        ModelPreviewAction.VIEW_MODEL,
        ModelPreviewAction.SUBMIT_LIGHTWEIGHT,
        ModelPreviewAction.RETRY_LIGHTWEIGHT
    );

    private final WorkspaceAccessService workspaces;
    private final CollaborationFileModelPreviewGateway gateway;
    private final ProjectOwnerActionGuard ownerGuard;

    public CollaborationFileModelPreviewService(
        WorkspaceAccessService workspaces,
        CollaborationFileModelPreviewGateway gateway,
        ProjectOwnerActionGuard ownerGuard
    ) {
        this.workspaces = workspaces;
        this.gateway = gateway;
        this.ownerGuard = ownerGuard;
    }

    public FileModelPreviewResult open(
        Long projectId,
        String fileId,
        String workspaceToken,
        String expectedSourceRevisionId
    ) {
        WorkspaceAccessContext actor = actor(projectId, workspaceToken);
        return gateway.open(actor.userId(), projectId, fileId, V1_ACTIONS, expectedSourceRevisionId);
    }

    public FileModelPreviewResult status(
        Long projectId,
        String fileId,
        String workspaceToken,
        String expectedSourceRevisionId
    ) {
        WorkspaceAccessContext actor = actor(projectId, workspaceToken);
        return gateway.status(actor.userId(), projectId, fileId, V1_ACTIONS, expectedSourceRevisionId);
    }

    public FileModelPreviewResult retry(
        Long projectId,
        String fileId,
        String workspaceToken,
        String expectedSourceRevisionId
    ) {
        WorkspaceAccessContext actor = actor(projectId, workspaceToken);
        return gateway.retry(actor.userId(), projectId, fileId, V1_ACTIONS, expectedSourceRevisionId);
    }

    public FileModelPreviewResult retry(Long projectId, String fileId, String workspaceToken,
            String expectedSourceRevisionId, String expectedJobId) {
        WorkspaceAccessContext actor = actor(projectId, workspaceToken);
        return gateway.retry(actor.userId(), projectId, fileId, V1_ACTIONS, expectedSourceRevisionId, expectedJobId);
    }

    public ProjectBimLwDashboard dashboard(
        Long projectId,
        String cursor,
        int pageSize,
        String workspaceToken
    ) {
        if (pageSize < 1 || pageSize > 100) {
            throw new BusinessException(
                "BIM_LW_DASHBOARD_PAGE_SIZE_INVALID",
                "每页数量必须在 1 到 100 之间",
                HttpStatus.BAD_REQUEST
            );
        }
        WorkspaceAccessContext actor = actor(projectId, workspaceToken);
        return gateway.dashboard(
            actor.userId(), projectId, cursor, pageSize, V1_ACTIONS,
            isOwner(actor)
        );
    }

    public PriorityUpdateResult prioritize(
        Long projectId,
        String fileId,
        String idempotencyKey,
        String workspaceToken,
        String expectedSourceRevisionId
    ) {
        WorkspaceAccessContext actor = actor(projectId, workspaceToken);
        return gateway.prioritize(
            actor.userId(), projectId, fileId, V1_ACTIONS, idempotencyKey, expectedSourceRevisionId
        );
    }

    public AutomationPolicyView updateProjectPolicy(
        Long projectId,
        AutomationPolicyUpdateRequest request,
        String idempotencyKey,
        String workspaceToken
    ) {
        WorkspaceAccessContext actor = ownerGuard.requireOwner(
            actor(projectId, workspaceToken)
        );
        return gateway.updateProjectPolicy(
            actor.userId(), projectId, request, idempotencyKey
        );
    }

    private boolean isOwner(WorkspaceAccessContext actor) {
        try {
            ownerGuard.requireOwner(actor);
            return true;
        } catch (BusinessException notOwner) {
            return false;
        }
    }

    private WorkspaceAccessContext actor(Long projectId, String workspaceToken) {
        return workspaces.requireAccess(projectId, workspaceToken, BIM_VIEW);
    }
}
