package com.zhuoyu.delivery.integration.collaboration;

import com.zhuoyu.delivery.app.bimlw.BimLwV2FilePreviewApplicationService;
import com.zhuoyu.delivery.app.bimlw.BimLwV2ProjectDashboardApplicationService;
import com.zhuoyu.delivery.collaboration.file.CollaborationFileModelPreviewGateway;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.FileModelPreviewResult;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ModelPreviewAction;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ProjectBimLwDashboard;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.AutomationPolicyUpdateRequest;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.AutomationPolicyView;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.PriorityUpdateResult;
import com.zhuoyu.delivery.app.bimlw.BimLwV2AutomationPolicyService;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
public class CollaborationFileModelPreviewGatewayAdapter
    implements CollaborationFileModelPreviewGateway {

    private final BimLwV2FilePreviewApplicationService service;
    private final BimLwV2ProjectDashboardApplicationService dashboards;
    private final BimLwV2AutomationPolicyService policies;
    private final AuthorizationGateway authorization;
    private com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy temporaryPreview;

    @org.springframework.beans.factory.annotation.Autowired
    public void setTemporaryPreview(
        com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy temporaryPreview
    ) { this.temporaryPreview = temporaryPreview; }

    public CollaborationFileModelPreviewGatewayAdapter(
        BimLwV2FilePreviewApplicationService service,
        BimLwV2ProjectDashboardApplicationService dashboards,
        BimLwV2AutomationPolicyService policies,
        AuthorizationGateway authorization
    ) {
        this.service = service;
        this.dashboards = dashboards;
        this.policies = policies;
        this.authorization = authorization;
    }

    @Override
    public FileModelPreviewResult open(
        long userId,
        long projectId,
        String fileId,
        Set<ModelPreviewAction> actions,
        String expectedSourceRevisionId
    ) {
        return service.open(userId, projectId, fileId, actions, expectedSourceRevisionId);
    }

    @Override
    public FileModelPreviewResult status(
        long userId,
        long projectId,
        String fileId,
        Set<ModelPreviewAction> actions,
        String expectedSourceRevisionId
    ) {
        return service.status(userId, projectId, fileId, actions, expectedSourceRevisionId);
    }

    @Override
    public FileModelPreviewResult retry(
        long userId,
        long projectId,
        String fileId,
        Set<ModelPreviewAction> actions,
        String expectedSourceRevisionId
    ) {
        return service.retry(userId, projectId, fileId, actions, expectedSourceRevisionId);
    }

    @Override
    public FileModelPreviewResult retry(long userId, long projectId, String fileId, Set<ModelPreviewAction> actions,
        String expectedSourceRevisionId, String expectedJobId) {
        return service.retry(userId, projectId, fileId, actions, expectedSourceRevisionId, expectedJobId);
    }

    @Override
    public ProjectBimLwDashboard dashboard(
        long userId,
        long projectId,
        String cursor,
        int pageSize,
        Set<ModelPreviewAction> actions,
        boolean canManageProjectPolicy
    ) {
        return dashboards.read(
            userId, projectId, cursor, pageSize, actions,
            canManageProjectPolicy
        );
    }

    @Override
    public PriorityUpdateResult prioritize(
        long userId,
        long projectId,
        String fileId,
        Set<ModelPreviewAction> actions,
        String idempotencyKey,
        String expectedSourceRevisionId
    ) {
        if (temporaryPreview == null || !temporaryPreview.isTemporaryProject(projectId)) {
            authorization.requireAllowed(
                userId, projectId, "VISUALIZATION_LIGHTWEIGHT_REQUEST", "PROJECT"
            );
        }
        return service.prioritize(
            userId, projectId, fileId, actions, idempotencyKey, expectedSourceRevisionId
        );
    }

    @Override
    public AutomationPolicyView updateProjectPolicy(
        long userId,
        long projectId,
        AutomationPolicyUpdateRequest request,
        String idempotencyKey
    ) {
        return policies.updateProject(
            userId, projectId, request, idempotencyKey
        );
    }
}
