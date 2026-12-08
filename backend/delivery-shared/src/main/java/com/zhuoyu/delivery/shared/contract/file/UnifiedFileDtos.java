package com.zhuoyu.delivery.shared.contract.file;

import java.util.List;
import java.util.Objects;
import java.util.Set;

public final class UnifiedFileDtos {

    private UnifiedFileDtos() {
    }

    public enum IntegrityState { VERIFIED, UNKNOWN }
    public enum ScanState { SAFE, NOT_SCANNED, REJECTED, UNKNOWN }

    public record ContentSafety(IntegrityState integrityState, ScanState scanState, String scannedAt) {
        public ContentSafety {
            Objects.requireNonNull(integrityState, "integrityState");
            Objects.requireNonNull(scanState, "scanState");
        }
        public static ContentSafety unknown() { return new ContentSafety(IntegrityState.UNKNOWN, ScanState.UNKNOWN, null); }
        public boolean blocksSharing() { return scanState == ScanState.NOT_SCANNED || scanState == ScanState.REJECTED; }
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
        FileAvailabilityReason availabilityReason,
        Set<FileAction> allowedActions,
        Long rowVersion,
        ContentSafety contentSafety
    ) {
        public ResourceAccess {
            contentSafety = "DIRECTORY".equalsIgnoreCase(resourceType) ? null
                : contentSafety == null ? ContentSafety.unknown() : contentSafety;
            if(contentSafety!=null && contentSafety.scanState()==ScanState.REJECTED && allowedActions!=null)
                allowedActions=allowedActions.stream().filter(action->action==FileAction.VIEW)
                    .collect(java.util.stream.Collectors.toUnmodifiableSet());
            else if (contentSafety != null && contentSafety.blocksSharing() && allowedActions != null)
                allowedActions = allowedActions.stream().filter(action -> action != FileAction.SHARE)
                    .collect(java.util.stream.Collectors.toUnmodifiableSet());
        }

        public ResourceAccess(String projectId, ResourceIdentity identity, String resourceType,
            String lifecycleState, String storageState, FileAvailabilityReason availabilityReason,
            Set<FileAction> allowedActions, Long rowVersion) {
            this(projectId, identity, resourceType, lifecycleState, storageState, availabilityReason, allowedActions, rowVersion, null);
        }
        public ResourceAccess(
            String projectId,
            ResourceIdentity identity,
            String resourceType,
            String lifecycleState,
            String storageState,
            FileAvailabilityReason availabilityReason,
            Set<FileAction> allowedActions
        ) {
            this(
                projectId,
                identity,
                resourceType,
                lifecycleState,
                storageState,
                availabilityReason,
                allowedActions,
                null
            );
        }

        public ResourceAccess(
            String projectId,
            ResourceIdentity identity,
            String resourceType,
            String lifecycleState,
            String storageState,
            Set<FileAction> allowedActions
        ) {
            this(
                projectId,
                identity,
                resourceType,
                lifecycleState,
                storageState,
                defaultAvailabilityReason(resourceType, storageState),
                allowedActions,
                null
            );
        }

        public ResourceAccess(
            String projectId,
            ResourceIdentity identity,
            String resourceType,
            String lifecycleState,
            String storageState,
            Set<FileAction> allowedActions,
            Long rowVersion
        ) {
            this(
                projectId,
                identity,
                resourceType,
                lifecycleState,
                storageState,
                defaultAvailabilityReason(resourceType, storageState),
                allowedActions,
                rowVersion
            );
        }

        private static FileAvailabilityReason defaultAvailabilityReason(
            String resourceType,
            String storageState
        ) {
            if ("DIRECTORY".equalsIgnoreCase(resourceType)
                || "OBJECT_STORED".equalsIgnoreCase(storageState)) {
                return FileAvailabilityReason.AVAILABLE;
            }
            return FileAvailabilityReason.NOT_OBJECTIFIED;
        }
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
        String locationLabel,
        String platformAssetCode,
        FileSearchMatchType matchType,
        String matchedValue,
        List<Breadcrumb> breadcrumbs,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        Boolean bimPreviewReady
    ) {
        public BrowserEntry(ResourceAccess access, String name, String extension, String mimeType,
                            Long sizeBytes, Integer revisionNumber, String modifiedAt, boolean hasChildren,
                            String locationLabel, String platformAssetCode, FileSearchMatchType matchType,
                            String matchedValue, List<Breadcrumb> breadcrumbs) {
            this(access, name, extension, mimeType, sizeBytes, revisionNumber, modifiedAt, hasChildren,
                locationLabel, platformAssetCode, matchType, matchedValue, breadcrumbs, null);
        }

        public BrowserEntry(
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
            this(
                access,
                name,
                extension,
                mimeType,
                sizeBytes,
                revisionNumber,
                modifiedAt,
                hasChildren,
                locationLabel,
                null,
                null,
                null,
                null
            );
        }

        public BrowserEntry {
            breadcrumbs = breadcrumbs == null ? null : List.copyOf(breadcrumbs);
        }
    }

    public record BrowserPage(
        String projectId,
        String directoryId,
        ResourceAccess currentDirectoryAccess,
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
        String modelState,
        ThumbnailSummary thumbnail
    ) {
        public FileDetail(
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
            this(
                access, name, extension, mimeType, fileKind, sizeBytes, revisionNumber,
                versionLabel, disciplineCode, businessCategory, createdAt, modifiedAt,
                createdByName, modifiedByName, locationLabel, previewState, modelState, null
            );
        }
    }

    public record ThumbnailSummary(
        FileThumbnailSource source,
        String revisionId,
        String contentType,
        Integer width,
        Integer height,
        String updatedAt
    ) {
        public ThumbnailSummary {
            Objects.requireNonNull(source, "source");
            if (revisionId == null || revisionId.isBlank()) {
                throw new IllegalArgumentException("revisionId must not be blank");
            }
            if (contentType == null || !contentType.startsWith("image/")) {
                throw new IllegalArgumentException("contentType must be an image type");
            }
            if ((width != null && width <= 0) || (height != null && height <= 0)) {
                throw new IllegalArgumentException("thumbnail dimensions must be positive");
            }
        }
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

    public record ThumbnailAccessTicket(
        String projectId,
        String fileId,
        String revisionId,
        String contentType,
        String contentPath,
        String expiresAt
    ) {
    }
}
