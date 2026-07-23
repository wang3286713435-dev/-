package com.zhuoyu.delivery.collaboration.assetaccess.application;

import com.zhuoyu.delivery.collaboration.assetaccess.domain.AssetAccessSession;
import org.springframework.core.io.Resource;

public interface AssetContentGateway {

    AssetAccessSession.Target resolveCurrent(Long projectId, Long fileId);

    AssetAccessSession.Target resolveRevision(Long projectId, Long fileId, Long revisionId);

    OpenedContent open(AssetAccessSession.Target target);

    default boolean isModelAsset(AssetAccessSession.Target target) {
        return false;
    }

    record OpenedContent(
        Long resourceProjectId,
        Long fileId,
        String fileName,
        String contentType,
        Long contentLength,
        Resource resource
    ) {
    }
}
