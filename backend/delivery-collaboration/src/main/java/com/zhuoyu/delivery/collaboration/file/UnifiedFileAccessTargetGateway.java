package com.zhuoyu.delivery.collaboration.file;

public interface UnifiedFileAccessTargetGateway {

    ResolvedTarget resolveCurrent(Long projectId, String fileId);

    ResolvedTarget resolveRevision(Long projectId, String fileId, String revisionId);

    record ResolvedTarget(
        Long projectId,
        String fileId,
        String revisionId,
        Long internalFileId,
        Long internalRevisionId
    ) {
    }
}
