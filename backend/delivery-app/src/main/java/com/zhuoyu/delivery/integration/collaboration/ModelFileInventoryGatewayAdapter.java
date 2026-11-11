package com.zhuoyu.delivery.integration.collaboration;

import com.zhuoyu.delivery.collaboration.file.ModelFileInventoryGateway;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ModelPreviewAction;
import com.zhuoyu.delivery.shared.contract.workspace.ModelFileInventoryDtos.ModelFileInventoryPage;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
public class ModelFileInventoryGatewayAdapter implements ModelFileInventoryGateway {
    private final DataHubBimLwV2ProjectDashboardReader reader;
    private final AuthorizationGateway authorization;

    public ModelFileInventoryGatewayAdapter(DataHubBimLwV2ProjectDashboardReader reader, AuthorizationGateway authorization) {
        this.reader = reader;
        this.authorization = authorization;
    }

    public ModelFileInventoryPage read(long userId, long projectId, String cursor, int limit, String query,
        String format, Set<ModelPreviewAction> actions) {
        authorization.requireAllowed(userId, projectId, "FILE:VIEW:PROJECT", "PROJECT");
        authorization.requireAllowed(userId, projectId, "BIM:VIEW_LIGHTWEIGHT:PROJECT", "PROJECT");
        return reader.readInventoryForActor(userId, projectId, cursor, limit, query, format, actions);
    }
}
