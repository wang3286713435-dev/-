package com.zhuoyu.delivery.integration.collaboration;

import com.zhuoyu.delivery.app.bimlw.BimLwV2FilePreviewApplicationService;
import com.zhuoyu.delivery.app.bimlw.BimLwV2ProjectDashboardApplicationService;
import com.zhuoyu.delivery.collaboration.file.CollaborationFileModelPreviewGateway;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.FileModelPreviewResult;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ModelPreviewAction;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ProjectBimLwDashboard;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
public class CollaborationFileModelPreviewGatewayAdapter
    implements CollaborationFileModelPreviewGateway {

    private final BimLwV2FilePreviewApplicationService service;
    private final BimLwV2ProjectDashboardApplicationService dashboards;

    public CollaborationFileModelPreviewGatewayAdapter(
        BimLwV2FilePreviewApplicationService service,
        BimLwV2ProjectDashboardApplicationService dashboards
    ) {
        this.service = service;
        this.dashboards = dashboards;
    }

    @Override
    public FileModelPreviewResult open(
        long userId,
        long projectId,
        String fileId,
        Set<ModelPreviewAction> actions
    ) {
        return service.open(userId, projectId, fileId, actions);
    }

    @Override
    public FileModelPreviewResult status(
        long userId,
        long projectId,
        String fileId,
        Set<ModelPreviewAction> actions
    ) {
        return service.status(userId, projectId, fileId, actions);
    }

    @Override
    public FileModelPreviewResult retry(
        long userId,
        long projectId,
        String fileId,
        Set<ModelPreviewAction> actions
    ) {
        return service.retry(userId, projectId, fileId, actions);
    }

    @Override
    public ProjectBimLwDashboard dashboard(
        long userId,
        long projectId,
        String cursor,
        int pageSize,
        Set<ModelPreviewAction> actions
    ) {
        return dashboards.read(userId, projectId, cursor, pageSize, actions);
    }
}
