package com.zhuoyu.delivery.collaboration.modelupload.application;

public interface ModelUploadTargetGateway {

    void requireNewModelTarget(Long projectId, Long sectionNodeId);

    ExistingModelTarget requireVersionTarget(Long projectId, Long modelId);

    record ExistingModelTarget(
        Long resourceProjectId,
        Long modelId,
        Long fileId,
        String modelName,
        Long sectionNodeId
    ) {
    }
}
