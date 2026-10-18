package com.zhuoyu.delivery.shared.contract.filedelivery;

public final class FileDeliveryDtos {

    private FileDeliveryDtos() {
    }

    public record DeliveryPreparation(
        String preparationId,
        String projectId,
        String fileId,
        String revisionId,
        String checksum,
        FileDeliveryPreparationState state,
        boolean cacheHit,
        long uploadedBytes,
        long totalBytes,
        Integer progressPercent,
        FileDeliveryErrorCode errorCode,
        String createdAt,
        String updatedAt
    ) {
    }

    public record ShareCreateRequest(
        String revisionId,
        String checksum,
        int expiresInDays,
        int maxDownloads
    ) {
    }

    public record ShareRenewRequest(
        int expiresInDays,
        int maxDownloads
    ) {
    }

    public record ShareCreateResult(
        ShareGrant grant,
        String publicUrl,
        String extractCode
    ) {
    }

    public record ShareResolveResult(
        ShareGrant grant,
        String publicUrl,
        String extractCode,
        boolean reused
    ) {
    }

    public record ShareGrant(
        String shareId,
        String projectId,
        String fileId,
        String revisionId,
        String checksum,
        String fileName,
        long sizeBytes,
        String mimeType,
        String expiresAt,
        int maxDownloads,
        int usedDownloads,
        FileDeliveryShareState state,
        FileDeliveryCacheState cacheState,
        String createdAt
    ) {
    }

    public record ShareAccessSession(
        String accessSessionId,
        String shareId,
        String fileName,
        long sizeBytes,
        String mimeType,
        String expiresAt
    ) {
    }

    public record ShareAccessRequest(String extractCode) {
    }

    public record PublicShareSummary(
        String shareId,
        String fileName,
        long sizeBytes,
        String mimeType,
        String expiresAt,
        int remainingDownloads,
        FileDeliveryShareState state,
        boolean codeRequired,
        FileDeliveryCacheState cacheState,
        long uploadedBytes,
        long totalBytes,
        Integer progressPercent,
        String lastProgressAt,
        String activatedAt
    ) {
        public PublicShareSummary(
            String shareId,
            String fileName,
            long sizeBytes,
            String mimeType,
            String expiresAt,
            int remainingDownloads,
            FileDeliveryShareState state,
            boolean codeRequired
        ) {
            this(
                shareId, fileName, sizeBytes, mimeType, expiresAt, remainingDownloads,
                state, codeRequired,
                state == FileDeliveryShareState.PENDING_CACHE
                    ? FileDeliveryCacheState.QUEUED : FileDeliveryCacheState.READY,
                state == FileDeliveryShareState.PENDING_CACHE ? 0L : sizeBytes,
                sizeBytes,
                state == FileDeliveryShareState.PENDING_CACHE ? null : 100,
                null,
                state == FileDeliveryShareState.ACTIVE ? expiresAt : null
            );
        }
    }

    public record ShareDownloadSession(
        String downloadSessionId,
        String shareId,
        String downloadUrl,
        String expiresAt,
        boolean rangeSupported,
        boolean countedDownload,
        int remainingDownloads
    ) {
    }

    public record ShareDownloadReceiptRequest(long successfulBytes) {
    }

    public record ShareDownloadReceipt(
        boolean newlyCounted,
        int remainingDownloads
    ) {
    }

    public record AuthenticatedDownloadSession(
        String downloadSessionId,
        String projectId,
        String fileId,
        String revisionId,
        String checksum,
        String downloadUrl,
        String expiresAt,
        boolean rangeSupported,
        boolean cacheHit,
        String sourceClient,
        boolean newlyIssued
    ) {
    }

    public record UnifiedDownloadDecision(
        String projectId,
        String fileId,
        String revisionId,
        String checksum,
        FileDeliveryDownloadMode mode,
        String downloadUrl,
        String expiresAt,
        boolean rangeSupported,
        String cachePreparationId,
        FileDeliveryCacheState cacheState,
        String message
    ) {
        public UnifiedDownloadDecision {
            if (projectId == null || projectId.isBlank()
                || fileId == null || fileId.isBlank()
                || revisionId == null || revisionId.isBlank()) {
                throw new IllegalArgumentException("exact project, file and revision are required");
            }
            if (checksum == null || !checksum.matches("^[0-9a-f]{64}$")) {
                throw new IllegalArgumentException("checksum must be lowercase sha256");
            }
            if (mode == null) {
                throw new IllegalArgumentException("download mode is required");
            }
            if (downloadUrl == null || downloadUrl.isBlank()) {
                throw new IllegalArgumentException("downloadUrl is required");
            }
            if (!downloadUrl.startsWith("/api/")
                && !downloadUrl.startsWith("https://")) {
                throw new IllegalArgumentException("downloadUrl must be platform controlled");
            }
            try {
                java.time.Instant.parse(expiresAt);
            } catch (RuntimeException invalidExpiry) {
                throw new IllegalArgumentException("expiresAt must be an ISO instant");
            }
            if (!rangeSupported) {
                throw new IllegalArgumentException("range support is required");
            }
            if (mode == FileDeliveryDownloadMode.DIRECT
                && (cachePreparationId != null || cacheState != null)) {
                throw new IllegalArgumentException("direct mode cannot include cache metadata");
            }
            if (mode == FileDeliveryDownloadMode.CACHE_READY
                && (cachePreparationId == null || cachePreparationId.isBlank()
                    || cacheState != FileDeliveryCacheState.READY)) {
                throw new IllegalArgumentException("cache ready metadata is required");
            }
            if (mode == FileDeliveryDownloadMode.DIRECT_AND_WARMING
                && ((cachePreparationId == null) != (cacheState == null))) {
                throw new IllegalArgumentException("cache preparation metadata is incomplete");
            }
            if (message == null || message.isBlank()) {
                throw new IllegalArgumentException("download decision message is required");
            }
        }
    }

    public record CacheUsageSummary(
        long hardLimitBytes,
        long cleanupTriggerBytes,
        long cleanupTargetBytes,
        long usedBytes,
        long protectedBytes,
        long evictableBytes,
        long queuedBytes
    ) {
    }

    public record DeliveryNotification(
        String notificationId,
        String preparationId,
        String shareId,
        FileDeliveryPreparationState state,
        FileDeliveryErrorCode errorCode,
        boolean read,
        String createdAt
    ) {
    }
}
