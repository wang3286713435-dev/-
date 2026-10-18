package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.integration.collaboration.DataHubBimLwV2ProjectDashboardReader;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ModelPreviewAction;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ProjectBimLwDashboard;
import java.util.Set;
import org.springframework.stereotype.Service;

@Service
public class BimLwV2ProjectDashboardApplicationService {

    private final DataHubBimLwV2ProjectDashboardReader reader;

    public BimLwV2ProjectDashboardApplicationService(
        DataHubBimLwV2ProjectDashboardReader reader
    ) {
        this.reader = reader;
    }

    public ProjectBimLwDashboard read(
        long userId,
        long projectId,
        String cursor,
        int pageSize,
        Set<ModelPreviewAction> actions
    ) {
        return reader.read(projectId, cursor, pageSize, actions);
    }
}
