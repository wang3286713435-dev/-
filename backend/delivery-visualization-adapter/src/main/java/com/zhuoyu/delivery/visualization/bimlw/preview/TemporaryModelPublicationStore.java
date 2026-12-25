package com.zhuoyu.delivery.visualization.bimlw.preview;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface TemporaryModelPublicationStore {

    PublicationRecord insert(NewPublication publication);

    Optional<PublicationRecord> findByHandle(long projectId, String publicationHandle);

    Optional<PublicationRecord> findLatestForSource(long projectId, long fileId, long revisionId);

    List<PublicationRecord> listByProject(long projectId, int limit);

    List<PublicationRecord> listAdvanceable(int limit);

    List<PublicationRecord> listPublishedPastExpiry(Instant now, int limit);

    List<PublicationRecord> listExpiredReadyForCosCleanup(Instant now, int limit);

    boolean updateConversionStage(
        long id,
        long expectedRowVersion,
        PublicationStage stage,
        String stageMessage,
        Long modelId,
        Long bimLwJobId,
        Long artifactSetId,
        String artifactSetDigest
    );

    boolean markCosUploaded(
        long id,
        long expectedRowVersion,
        String cosObjectPrefix,
        String cosManifestJson,
        Instant cosUploadedAt,
        String stageMessage
    );

    boolean markPublished(
        long id,
        long expectedRowVersion,
        String shareHandle,
        String expectedViewerBuildId,
        String verifiedViewerBuildId,
        Instant viewerVerifiedAt,
        String viewerUrl,
        Instant expiresAt,
        Instant cosCleanupAfter,
        boolean generateQr,
        int expiryDays,
        String stageMessage
    );

    boolean markFailed(
        long id,
        long expectedRowVersion,
        String failureCode,
        String stageMessage
    );

    boolean markExpired(long id, long expectedRowVersion, String stageMessage);

    boolean markCosCleaned(long id, long expectedRowVersion, Instant cleanedAt);

    boolean restartForRenewOrRepublish(
        long id,
        long expectedRowVersion,
        PublicationStage nextStage,
        String stageMessage,
        int expiryDays,
        boolean generateQr,
        Long bimLwJobId,
        Long artifactSetId,
        String artifactSetDigest,
        boolean clearCosState
    );

    Optional<String> findActiveCosObjectRef(
        long projectId,
        String artifactSetDigest,
        String artifactCode
    );

    default boolean hasOtherActiveCosReference(
        long projectId,
        String artifactSetDigest,
        long excludePublicationId
    ) {
        return false;
    }

    default boolean deleteById(long id, long projectId, long expectedRowVersion) {
        return false;
    }

    enum PublicationStage {
        QUEUED,
        CONVERTING,
        UPLOADING_COS,
        VERIFYING_VIEWER,
        PUBLISHED,
        FAILED,
        EXPIRED;

        public boolean isInProgress() {
            return this == QUEUED || this == CONVERTING || this == UPLOADING_COS || this == VERIFYING_VIEWER;
        }
    }

    record NewPublication(
        String publicationHandle,
        long projectId,
        long fileId,
        long revisionId,
        long sourceObjectVersionId,
        Long modelId,
        String modelName,
        String versionLabel,
        Long bimLwJobId,
        Long artifactSetId,
        String artifactSetDigest,
        int expiryDays,
        boolean generateQr,
        PublicationStage stage,
        String stageMessage,
        String expectedViewerBuildId,
        long createdBy
    ) {
    }

    record PublicationRecord(
        long id,
        String publicationHandle,
        long projectId,
        long fileId,
        long revisionId,
        long sourceObjectVersionId,
        Long modelId,
        String modelName,
        String versionLabel,
        Long bimLwJobId,
        Long artifactSetId,
        String artifactSetDigest,
        String shareHandle,
        int expiryDays,
        boolean generateQr,
        PublicationStage stage,
        String stageMessage,
        String failureCode,
        String cosObjectPrefix,
        String cosManifestJson,
        Instant cosUploadedAt,
        Instant cosCleanupAfter,
        Instant cosCleanedAt,
        String expectedViewerBuildId,
        String verifiedViewerBuildId,
        Instant viewerVerifiedAt,
        String viewerUrl,
        Instant expiresAt,
        long createdBy,
        long rowVersion,
        Instant createdAt,
        Instant updatedAt
    ) {
        public boolean hasCosArtifacts() {
            return cosUploadedAt != null && cosCleanedAt == null
                && cosManifestJson != null && !cosManifestJson.isBlank();
        }
    }
}
