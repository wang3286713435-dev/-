package com.zhuoyu.delivery.integration.collaboration;

import com.zhuoyu.delivery.app.bimlw.TemporaryModelPublicationOrchestrator;
import com.zhuoyu.delivery.app.bimlw.TemporaryModelPublicationScheduler;
import com.zhuoyu.delivery.collaboration.model.CollaborationTemporaryPublicationGateway;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.CreateTemporaryPublicationRequest;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.RenewTemporaryPublicationRequest;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.TemporaryPublicationItem;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.TemporaryPublicationListResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

@Component
public class CollaborationTemporaryPublicationGatewayAdapter
    implements CollaborationTemporaryPublicationGateway {

    private final TemporaryModelPublicationOrchestrator orchestrator;
    private final ObjectProvider<TemporaryModelPublicationScheduler> schedulerProvider;

    public CollaborationTemporaryPublicationGatewayAdapter(
        TemporaryModelPublicationOrchestrator orchestrator,
        ObjectProvider<TemporaryModelPublicationScheduler> schedulerProvider
    ) {
        this.orchestrator = orchestrator;
        this.schedulerProvider = schedulerProvider;
    }

    @Override
    public TemporaryPublicationListResponse list(long userId, long projectId) {
        return orchestrator.list(projectId);
    }

    @Override
    public TemporaryPublicationItem create(
        long userId,
        long projectId,
        CreateTemporaryPublicationRequest request
    ) {
        TemporaryPublicationItem item = orchestrator.submit(userId, projectId, request);
        schedulerProvider.ifAvailable(TemporaryModelPublicationScheduler::triggerNow);
        return item;
    }

    @Override
    public TemporaryPublicationItem extend(
        long userId,
        long projectId,
        String publicationId,
        RenewTemporaryPublicationRequest request
    ) {
        return orchestrator.extend(userId, projectId, publicationId, request);
    }

    @Override
    public TemporaryPublicationItem republish(
        long userId,
        long projectId,
        String publicationId,
        RenewTemporaryPublicationRequest request
    ) {
        TemporaryPublicationItem item = orchestrator.republish(userId, projectId, publicationId, request);
        schedulerProvider.ifAvailable(TemporaryModelPublicationScheduler::triggerNow);
        return item;
    }
}
