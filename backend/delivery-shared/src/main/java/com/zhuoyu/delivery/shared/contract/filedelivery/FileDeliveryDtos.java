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
