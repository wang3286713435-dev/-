package com.zhuoyu.delivery.collaboration.assetaccess.application;

import com.zhuoyu.delivery.collaboration.assetaccess.domain.AssetAccessSession;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.IOException;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;

public interface AssetContentGateway {

    AssetAccessSession.Target resolveCurrent(Long projectId, Long fileId);

    AssetAccessSession.Target resolveRevision(Long projectId, Long fileId, Long revisionId);

    OpenedContent open(AssetAccessSession.Target target);

    /** Null means the original is directly previewable; non-null freezes a verified derived PDF. */
    default java.util.Optional<Long> prepareOfficePreview(AssetAccessSession.Target target, long userId) { return java.util.Optional.empty(); }

    default void retryOfficePreview(AssetAccessSession.Target target, long userId) { throw resourceNotFound(); }

    default OpenedContent openPreview(AssetAccessSession.Target target, Long officeArtifactId) {
        if (officeArtifactId != null) throw resourceNotFound();
        return open(target);
    }

    default void verifyReadable(AssetAccessSession.Target target) {
        OpenedContent opened = open(target);
        if (opened == null || opened.resource() == null) {
            throw resourceNotFound();
        }
        try {
            opened.resource().getInputStream().close();
        } catch (IOException exception) {
            throw resourceNotFound();
        }
    }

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

    private static BusinessException resourceNotFound() {
        return new BusinessException(
            "COLLAB_RESOURCE_NOT_FOUND",
            "目标资源不存在或已无权访问",
            HttpStatus.NOT_FOUND
        );
    }
}
