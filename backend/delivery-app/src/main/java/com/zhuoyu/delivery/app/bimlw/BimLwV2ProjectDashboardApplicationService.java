package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.integration.collaboration.DataHubBimLwV2ProjectDashboardReader;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ModelPreviewAction;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ProjectBimLwDashboard;
import java.util.Set;
import com.zhuoyu.delivery.visualization.bimlw.automation.BimLwV2AutomationDashboardRepository;
import org.springframework.stereotype.Service;

@Service
public class BimLwV2ProjectDashboardApplicationService {

    private final DataHubBimLwV2ProjectDashboardReader reader;
    private final BimLwV2AutomationPolicyService policies;
    private final BimLwV2AutomationDashboardRepository automation;

    public BimLwV2ProjectDashboardApplicationService(
        DataHubBimLwV2ProjectDashboardReader reader,
        BimLwV2AutomationPolicyService policies,
        BimLwV2AutomationDashboardRepository automation
    ) {
        this.reader = reader;
        this.policies = policies;
        this.automation = automation;
    }

    public ProjectBimLwDashboard read(
        long userId,
        long projectId,
        String cursor,
        int pageSize,
        Set<ModelPreviewAction> actions,
        boolean canManageProjectPolicy
    ) {
        ProjectBimLwDashboard base = reader.readForActor(
            userId, projectId, cursor, pageSize, actions
        );
        return new ProjectBimLwDashboard(
            base.projectId(), base.summary(), base.items(), base.nextCursor(),
            base.hasMore(), policies.read(projectId, canManageProjectPolicy),
            automation.workers(), automation.queue(projectId)
        );
    }
}
