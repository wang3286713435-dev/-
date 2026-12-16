package com.zhuoyu.delivery.collaboration.model;

import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.CreateTemporaryPublicationRequest;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.RenewTemporaryPublicationRequest;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.TemporaryPublicationItem;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.TemporaryPublicationListResponse;

public interface CollaborationTemporaryPublicationGateway {

    TemporaryPublicationListResponse list(long userId, long projectId);

    TemporaryPublicationItem create(long userId, long projectId, CreateTemporaryPublicationRequest request);

    TemporaryPublicationItem extend(
        long userId,
        long projectId,
        String publicationId,
        RenewTemporaryPublicationRequest request
    );

    TemporaryPublicationItem republish(
        long userId,
        long projectId,
        String publicationId,
        RenewTemporaryPublicationRequest request
    );
}
