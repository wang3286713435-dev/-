package com.zhuoyu.delivery.shared.contract.filedelivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class FileDeliveryContractTest {

    @Test
    void freezes_fixed_revision_delivery_contract_without_storage_locations() {
        assertThat(FileDeliveryPreparationState.values()).containsExactly(
            FileDeliveryPreparationState.NOT_CACHED,
            FileDeliveryPreparationState.QUEUED,
            FileDeliveryPreparationState.UPLOADING,
            FileDeliveryPreparationState.VERIFYING,
            FileDeliveryPreparationState.READY,
            FileDeliveryPreparationState.QUOTA_WAITING,
            FileDeliveryPreparationState.FAILED,
            FileDeliveryPreparationState.CANCELLED
        );
        assertThat(FileDeliveryShareState.values()).containsExactly(
            FileDeliveryShareState.PENDING_CACHE,
            FileDeliveryShareState.PREPARATION_FAILED,
            FileDeliveryShareState.ACTIVE,
            FileDeliveryShareState.REVOKED,
            FileDeliveryShareState.EXPIRED,
            FileDeliveryShareState.EXHAUSTED,
            FileDeliveryShareState.SOURCE_INVALID
        );
        assertThat(FileDeliveryErrorCode.values()).containsExactly(
            FileDeliveryErrorCode.SOURCE_NOT_OBJECTIFIED,
            FileDeliveryErrorCode.SOURCE_VERSION_CHANGED,
            FileDeliveryErrorCode.PROJECT_ACCESS_REVOKED,
            FileDeliveryErrorCode.FILE_ACTION_FORBIDDEN,
            FileDeliveryErrorCode.SOURCE_RECYCLED,
            FileDeliveryErrorCode.CACHE_QUOTA_WAITING,
            FileDeliveryErrorCode.CACHE_UPLOAD_FAILED,
            FileDeliveryErrorCode.CACHE_CHECKSUM_MISMATCH,
            FileDeliveryErrorCode.SHARE_CODE_INVALID,
            FileDeliveryErrorCode.SHARE_RATE_LIMITED,
            FileDeliveryErrorCode.SHARE_EXPIRED,
            FileDeliveryErrorCode.SHARE_REVOKED,
            FileDeliveryErrorCode.SHARE_DOWNLOADS_EXHAUSTED,
            FileDeliveryErrorCode.SHARE_SOURCE_INVALID,
            FileDeliveryErrorCode.SHARE_ACCESS_SESSION_INVALID,
            FileDeliveryErrorCode.SHARE_DOWNLOAD_SESSION_INVALID,
            FileDeliveryErrorCode.FILE_DELIVERY_IDEMPOTENCY_KEY_INVALID,
            FileDeliveryErrorCode.FILE_DELIVERY_CACHE_NOT_READY,
            FileDeliveryErrorCode.FILE_DELIVERY_PREPARATION_RETRY_FORBIDDEN,
            FileDeliveryErrorCode.FILE_DELIVERY_DOWNLOAD_SESSION_INVALID,
            FileDeliveryErrorCode.FILE_SHARE_CONFIGURATION_ERROR,
            FileDeliveryErrorCode.COS_TEMPORARILY_UNAVAILABLE
        );

        Set<String> preparationFields = fields(
            FileDeliveryDtos.DeliveryPreparation.class
        );
        assertThat(preparationFields).containsExactlyInAnyOrder(
            "preparationId",
            "projectId",
            "fileId",
            "revisionId",
            "checksum",
            "state",
            "cacheHit",
            "uploadedBytes",
            "totalBytes",
            "progressPercent",
            "errorCode",
            "createdAt",
            "updatedAt"
        );
        assertThat(preparationFields).doesNotContain(
            "bucket",
            "objectKey",
            "storageUri",
            "nasPath",
            "signedUrl"
        );
    }

    @Test
    void freezes_share_sessions_usage_and_notification_contracts() {
        assertThat(FileDeliveryCacheState.values()).containsExactly(
            FileDeliveryCacheState.NOT_CACHED,
            FileDeliveryCacheState.QUEUED,
            FileDeliveryCacheState.UPLOADING,
            FileDeliveryCacheState.VERIFYING,
            FileDeliveryCacheState.READY,
            FileDeliveryCacheState.EVICTABLE,
            FileDeliveryCacheState.EVICTING,
            FileDeliveryCacheState.DELETED,
            FileDeliveryCacheState.FAILED
        );
        assertThat(fields(FileDeliveryDtos.ShareCreateRequest.class))
            .containsExactlyInAnyOrder(
                "revisionId",
                "checksum",
                "expiresInDays",
                "maxDownloads"
            );
        assertThat(fields(FileDeliveryDtos.ShareRenewRequest.class))
            .containsExactlyInAnyOrder("expiresInDays", "maxDownloads");
        assertThat(fields(FileDeliveryDtos.ShareCreateResult.class))
            .containsExactlyInAnyOrder("grant", "publicUrl", "extractCode");
        assertThat(fields(FileDeliveryDtos.ShareResolveResult.class))
            .containsExactlyInAnyOrder("grant", "publicUrl", "extractCode", "reused");
        assertThat(fields(FileDeliveryDtos.ShareAccessRequest.class))
            .containsExactly("extractCode");
        assertThat(fields(FileDeliveryDtos.PublicShareSummary.class))
            .containsExactlyInAnyOrder(
                "shareId", "fileName", "sizeBytes", "mimeType", "expiresAt",
                "remainingDownloads", "state", "codeRequired", "cacheState",
                "uploadedBytes", "totalBytes", "progressPercent", "lastProgressAt",
                "activatedAt"
            );
        assertThat(fields(FileDeliveryDtos.ShareGrant.class))
            .containsExactlyInAnyOrder(
                "shareId",
                "projectId",
                "fileId",
                "revisionId",
                "checksum",
                "fileName",
                "sizeBytes",
                "mimeType",
                "expiresAt",
                "maxDownloads",
                "usedDownloads",
                "state",
                "cacheState",
                "createdAt"
            );
        assertThat(fields(FileDeliveryDtos.ShareAccessSession.class))
            .containsExactlyInAnyOrder(
                "accessSessionId",
                "shareId",
                "fileName",
                "sizeBytes",
                "mimeType",
                "expiresAt"
            );
        assertThat(fields(FileDeliveryDtos.ShareDownloadSession.class))
            .containsExactlyInAnyOrder(
                "downloadSessionId",
                "shareId",
                "downloadUrl",
                "expiresAt",
                "rangeSupported",
                "countedDownload",
                "remainingDownloads"
            );
        assertThat(fields(FileDeliveryDtos.ShareDownloadReceiptRequest.class))
            .containsExactly("successfulBytes");
        assertThat(fields(FileDeliveryDtos.ShareDownloadReceipt.class))
            .containsExactlyInAnyOrder("newlyCounted", "remainingDownloads");
        assertThat(fields(FileDeliveryDtos.AuthenticatedDownloadSession.class))
            .containsExactlyInAnyOrder(
                "downloadSessionId", "projectId", "fileId", "revisionId", "checksum",
                "downloadUrl", "expiresAt", "rangeSupported", "cacheHit",
                "sourceClient", "newlyIssued"
            );
        assertThat(fields(FileDeliveryDtos.CacheUsageSummary.class))
            .containsExactlyInAnyOrder(
                "hardLimitBytes",
                "cleanupTriggerBytes",
                "cleanupTargetBytes",
                "usedBytes",
                "protectedBytes",
                "evictableBytes",
                "queuedBytes"
            );
        assertThat(fields(FileDeliveryDtos.DeliveryNotification.class))
            .containsExactlyInAnyOrder(
                "notificationId",
                "preparationId",
                "shareId",
                "state",
                "errorCode",
                "read",
                "createdAt"
            );

        Set<String> allFields = Set.of(
            FileDeliveryDtos.ShareGrant.class,
            FileDeliveryDtos.ShareResolveResult.class,
            FileDeliveryDtos.ShareAccessSession.class,
            FileDeliveryDtos.ShareDownloadSession.class,
            FileDeliveryDtos.ShareDownloadReceiptRequest.class,
            FileDeliveryDtos.ShareDownloadReceipt.class,
            FileDeliveryDtos.AuthenticatedDownloadSession.class,
            FileDeliveryDtos.DeliveryNotification.class
        ).stream().flatMap(type -> fields(type).stream()).collect(Collectors.toSet());
        assertThat(allFields).doesNotContain(
            "bucket",
            "objectKey",
            "storageUri",
            "nasPath",
            "secretId",
            "secretKey",
            "extractCodeCiphertext",
            "extractCodeNonce",
            "extractCodeKeyVersion"
        );
    }

    @Test
    void freezesTheUnifiedDownloadDecisionWithoutStorageLocations() {
        assertThat(FileDeliveryDownloadMode.values()).containsExactly(
            FileDeliveryDownloadMode.DIRECT,
            FileDeliveryDownloadMode.DIRECT_AND_WARMING,
            FileDeliveryDownloadMode.CACHE_READY
        );
        assertThat(fields(FileDeliveryDtos.UnifiedDownloadDecision.class))
            .containsExactlyInAnyOrder(
                "projectId",
                "fileId",
                "revisionId",
                "checksum",
                "mode",
                "downloadUrl",
                "expiresAt",
                "rangeSupported",
                "cachePreparationId",
                "cacheState",
                "message"
            )
            .doesNotContain("bucket", "objectKey", "storageUri", "nasPath");
    }

    @Test
    void rejectsAUnifiedDownloadDecisionWithoutAControlledUrl() {
        assertThatThrownBy(() -> new FileDeliveryDtos.UnifiedDownloadDecision(
            "503",
            "lfh_file",
            "lrh_revision",
            "a".repeat(64),
            FileDeliveryDownloadMode.DIRECT,
            "",
            "2026-08-22T01:00:00Z",
            true,
            null,
            null,
            "直接下载"
        )).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("downloadUrl");
    }

    @Test
    void rejectsAUnifiedDownloadDecisionWithoutAnExactRevisionChecksumOrRange() {
        assertThatThrownBy(() -> new FileDeliveryDtos.UnifiedDownloadDecision(
            "503", "lfh_file", "", "not-a-checksum",
            FileDeliveryDownloadMode.DIRECT, "/api/files/download",
            "not-an-instant", false, null, null, "直接下载"
        )).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsInconsistentCacheReadyMetadata() {
        assertThatThrownBy(() -> new FileDeliveryDtos.UnifiedDownloadDecision(
            "503", "lfh_file", "lrh_revision", "a".repeat(64),
            FileDeliveryDownloadMode.CACHE_READY, "/api/files/download",
            "2026-08-22T01:00:00Z", true, null, null, "高速缓存下载"
        )).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("cache");
    }

    private static Set<String> fields(Class<?> type) {
        return Arrays.stream(type.getRecordComponents())
            .map(RecordComponent::getName)
            .collect(Collectors.toSet());
    }
}
