package com.zhuoyu.delivery.collaboration.file;

public interface UnifiedFileAccessTargetGateway {

    ResolvedTarget resolveCurrent(Long projectId, String fileId);

    ResolvedTarget resolveCurrentInternal(Long projectId, Long internalFileId);

    ResolvedTarget resolveRevision(Long projectId, String fileId, String revisionId);

    ResolvedTarget resolveInternal(Long projectId, Long internalFileId, Long internalRevisionId);

    record ResolvedTarget(
        Long projectId,
        String fileId,
        String revisionId,
        Long internalFileId,
        Long internalRevisionId
    ) {
    }
}
