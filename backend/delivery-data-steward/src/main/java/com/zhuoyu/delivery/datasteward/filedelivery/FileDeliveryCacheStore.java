package com.zhuoyu.delivery.datasteward.filedelivery;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

interface FileDeliveryCacheStore {

    SourceIdentity resolveCurrentSource(long projectId, String assetUuid);

    SourceIdentity resolveCurrentSource(long projectId, long fileId, long revisionId);

    SourceIdentity resolveRevisionSource(long projectId, long fileId, long revisionId);

    CacheSnapshot reserve(
        SourceIdentity source,
        long requestedBy,
        UUID proposedCacheUuid,
        String proposedProviderObjectRef,
        FileDeliveryQuotaPolicy quotaPolicy
    );

    Optional<CacheSnapshot> find(long projectId, UUID cacheUuid);

    Optional<CacheSnapshot> findReady(SourceIdentity source);

    Optional<AttemptClaim> claimNext(
        String leaseOwner,
        Instant now,
        Instant leaseUntil,
        String fencingToken
    );

    AttemptClaim saveProviderUploadId(AttemptClaim claim, String providerUploadId);

    void renewLease(AttemptClaim claim, Instant leaseUntil);

    List<PartSnapshot> parts(long attemptId);

    void savePart(AttemptClaim claim, CloudCacheGateway.UploadedPart part, long sourceOffset);

    void markVerifying(AttemptClaim claim);

    void markReady(AttemptClaim claim);

    void retry(AttemptClaim claim, String errorCode, Instant retryAt);

    void fail(AttemptClaim claim, String errorCode);

    record SourceIdentity(
        long projectId,
        long fileId,
        String assetUuid,
        long revisionId,
        long revisionObjectId,
        long objectVersionId,
        String checksum,
        long sizeBytes,
        String mimeType,
        String fileName
    ) {
    }

    record CacheSnapshot(
        long cacheEntryId,
        UUID cacheUuid,
        SourceIdentity source,
        String providerObjectRef,
        String state,
        long uploadedBytes,
        String failureCode,
        boolean cacheHit,
        Instant createdAt,
        Instant updatedAt
    ) {
    }

    record AttemptClaim(
        long attemptId,
        long cacheEntryId,
        int attemptNo,
        long leaseEpoch,
        String fencingToken,
        String leaseOwner,
        String providerUploadId,
        int retryCount,
        CacheSnapshot cache
    ) {
    }

    record PartSnapshot(
        int partNumber,
        long sourceOffset,
        long sizeBytes,
        String providerEtag
    ) {
    }
}
