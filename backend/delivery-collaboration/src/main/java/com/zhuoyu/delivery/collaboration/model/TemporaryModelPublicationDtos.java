package com.zhuoyu.delivery.collaboration.model;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.util.List;

public final class TemporaryModelPublicationDtos {

    private TemporaryModelPublicationDtos() {
    }

    public record CreateTemporaryPublicationRequest(
        @NotBlank(message = "fileId 不能为空") String fileId,
        @NotBlank(message = "expectedSourceRevisionId 不能为空") String expectedSourceRevisionId,
        @Min(value = 1, message = "链接有效期至少 1 天")
        @Max(value = 30, message = "链接有效期最多 30 天")
        int expiryDays,
        boolean generateQr
    ) {
    }

    public record RenewTemporaryPublicationRequest(
        @Min(value = 1, message = "链接有效期至少 1 天")
        @Max(value = 30, message = "链接有效期最多 30 天")
        int expiryDays,
        Boolean generateQr
    ) {
    }

    public record TemporaryPublicationItem(
        String publicationId,
        String projectId,
        String fileId,
        String revisionId,
        String modelName,
        String versionLabel,
        String stage,
        String stageMessage,
        String failureCode,
        int expiryDays,
        boolean generateQr,
        boolean cosReady,
        boolean cosCleaned,
        String verifiedViewerBuildId,
        String viewerVerifiedAt,
        String viewerUrl,
        String expiresAt,
        String cosCleanupAfter,
        String createdAt,
        String updatedAt,
        boolean active,
        boolean expired,
        boolean canExtend,
        boolean canRepublish,
        Integer progressPercent,
        String progressDetail
    ) {
        public TemporaryPublicationItem(
            String publicationId,
            String projectId,
            String fileId,
            String revisionId,
            String modelName,
            String versionLabel,
            String stage,
            String stageMessage,
            String failureCode,
            int expiryDays,
            boolean generateQr,
            boolean cosReady,
            boolean cosCleaned,
            String verifiedViewerBuildId,
            String viewerVerifiedAt,
            String viewerUrl,
            String expiresAt,
            String cosCleanupAfter,
            String createdAt,
            String updatedAt,
            boolean active,
            boolean expired,
            boolean canExtend,
            boolean canRepublish
        ) {
            this(
                publicationId, projectId, fileId, revisionId, modelName, versionLabel,
                stage, stageMessage, failureCode, expiryDays, generateQr, cosReady, cosCleaned,
                verifiedViewerBuildId, viewerVerifiedAt, viewerUrl, expiresAt, cosCleanupAfter,
                createdAt, updatedAt, active, expired, canExtend, canRepublish, null, null
            );
        }
    }

    public record TemporaryPublicationListResponse(
        String projectId,
        String expectedViewerBuildId,
        List<TemporaryPublicationItem> activeItems,
        List<TemporaryPublicationItem> inProgressItems,
        List<TemporaryPublicationItem> expiredItems,
        boolean workerAvailable,
        String workerStatusMessage
    ) {
        public TemporaryPublicationListResponse(
            String projectId,
            String expectedViewerBuildId,
            List<TemporaryPublicationItem> activeItems,
            List<TemporaryPublicationItem> inProgressItems,
            List<TemporaryPublicationItem> expiredItems
        ) {
            this(projectId, expectedViewerBuildId, activeItems, inProgressItems, expiredItems, true, "");
        }
    }

    public record ReviewHandoffResponse(
        String handoffToken,
        long expiresInSeconds
    ) {
    }

    public record DeleteTemporaryPublicationResult(
        String publicationId,
        boolean shareRevoked,
        boolean cosCleaned,
        String message
    ) {
    }
}
