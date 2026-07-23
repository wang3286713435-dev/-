package com.zhuoyu.delivery.shared.contract.file;

import java.util.List;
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

    public record Breadcrumb(
        String directoryId,
        String name
    ) {
    }

    public record BrowserEntry(
        ResourceAccess access,
        String name,
        String extension,
        String mimeType,
        Long sizeBytes,
        Integer revisionNumber,
        String modifiedAt,
        boolean hasChildren,
        String locationLabel
    ) {
    }

    public record BrowserPage(
        String projectId,
        String directoryId,
        FileDirectoryIdentityMode identityMode,
        List<Breadcrumb> breadcrumbs,
        List<BrowserEntry> items,
        String nextCursor,
        boolean hasMore,
        long total
    ) {
    }

    public record FileDetail(
        ResourceAccess access,
        String name,
        String extension,
        String mimeType,
        String fileKind,
        Long sizeBytes,
        Integer revisionNumber,
        String versionLabel,
        String disciplineCode,
        String businessCategory,
        String createdAt,
        String modifiedAt,
        String createdByName,
        String modifiedByName,
        String locationLabel,
        String previewState,
        String modelState
    ) {
    }

    public record FileAccessTicket(
        String projectId,
        String fileId,
        String revisionId,
        FileAction action,
        String contentPath,
        String expiresAt,
        boolean rangeSupported
    ) {
    }
}
