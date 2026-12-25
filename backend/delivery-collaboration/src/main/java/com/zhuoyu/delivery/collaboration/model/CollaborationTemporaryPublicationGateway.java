package com.zhuoyu.delivery.collaboration.model;

import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.CreateTemporaryPublicationRequest;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.DeleteTemporaryPublicationResult;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.RenewTemporaryPublicationRequest;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.ReviewHandoffResponse;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.TemporaryPublicationItem;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.TemporaryPublicationListResponse;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.http.HttpStatus;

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

    default ReviewHandoffResponse issueReviewHandoff(long userId, long projectId) {
        throw new BusinessException(
            "BIM_LW_REVIEW_HANDOFF_UNAVAILABLE",
            "当前环境未开启协同自动登录桥接。",
            HttpStatus.SERVICE_UNAVAILABLE
        );
    }

    default DeleteTemporaryPublicationResult delete(long userId, long projectId, String publicationId) {
        throw new BusinessException(
            "TEMP_PUBLICATION_DELETE_UNAVAILABLE",
            "当前环境暂不支持删除临时轻量化链接。",
            HttpStatus.SERVICE_UNAVAILABLE
        );
    }
}
