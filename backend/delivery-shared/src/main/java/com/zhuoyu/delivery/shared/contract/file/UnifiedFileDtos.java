package com.zhuoyu.delivery.shared.contract.file;

import java.util.Set;

public final class UnifiedFileDtos {

    private UnifiedFileDtos() {
    }

    public record ResourceIdentity(
        String directoryId,
        String parentId,
        String fileId,
        String revisionId,
        String trashEntryId,
        String copyTaskId,
        String zipTaskId,
        String uploadSessionId
    ) {
    }

    public record ResourceAccess(
        String projectId,
        ResourceIdentity identity,
        String resourceType,
        String lifecycleState,
        String storageState,
        Set<FileAction> allowedActions
    ) {
    }
}
