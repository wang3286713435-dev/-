package com.zhuoyu.delivery.integration.collaboration;

import com.zhuoyu.delivery.app.bimlw.TemporaryModelPublicationOrchestrator;
import com.zhuoyu.delivery.app.bimlw.TemporaryModelPublicationScheduler;
import com.zhuoyu.delivery.collaboration.model.CollaborationTemporaryPublicationGateway;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.CreateTemporaryPublicationRequest;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.DeleteTemporaryPublicationResult;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.RenewTemporaryPublicationRequest;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.ReviewHandoffResponse;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.TemporaryPublicationItem;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.TemporaryPublicationListResponse;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.visualization.bimlw.preview.PublicBimLwPreviewReviewService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class CollaborationTemporaryPublicationGatewayAdapter
    implements CollaborationTemporaryPublicationGateway {

    private final TemporaryModelPublicationOrchestrator orchestrator;
    private final ObjectProvider<TemporaryModelPublicationScheduler> schedulerProvider;
    private final ObjectProvider<PublicBimLwPreviewReviewService> reviewServiceProvider;

    public CollaborationTemporaryPublicationGatewayAdapter(
        TemporaryModelPublicationOrchestrator orchestrator,
        ObjectProvider<TemporaryModelPublicationScheduler> schedulerProvider,
        ObjectProvider<PublicBimLwPreviewReviewService> reviewServiceProvider
    ) {
        this.orchestrator = orchestrator;
        this.schedulerProvider = schedulerProvider;
        this.reviewServiceProvider = reviewServiceProvider;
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

    @Override
    public ReviewHandoffResponse issueReviewHandoff(long userId, long projectId) {
        PublicBimLwPreviewReviewService reviewService = reviewServiceProvider.getIfAvailable();
        if (reviewService == null) {
            throw new BusinessException(
                "BIM_LW_REVIEW_HANDOFF_UNAVAILABLE",
                "当前环境未开启公开预览账号桥接。",
                HttpStatus.SERVICE_UNAVAILABLE
            );
        }
        var issued = reviewService.issueCollabHandoff(userId, projectId);
        return new ReviewHandoffResponse(issued.handoffToken(), issued.expiresInSeconds());
    }

    @Override
    public DeleteTemporaryPublicationResult delete(
        long userId,
        long projectId,
        String publicationId
    ) {
        return orchestrator.delete(userId, projectId, publicationId);
    }
}
