package com.zhuoyu.delivery.datasteward.filedelivery;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

interface FileShareStore {

    ShareSnapshot replaceActive(CreateShareRecord record);

    ShareResolution resolveActive(CreateShareRecord record, Instant now);

    List<ShareSnapshot> list(long userId, long projectId, String opaqueFileId);

    Optional<ShareSnapshot> find(long projectId, UUID shareUuid);

    Optional<ShareSnapshot> findByPublicTokenDigest(String publicTokenDigest);

    ShareSnapshot renew(
        long projectId,
        UUID shareUuid,
        Instant now,
        int requestedExpiryDays,
        int maxDownloads
    );

    ShareSnapshot retryPreparation(
        long projectId,
        UUID shareUuid,
        long creatorId,
        Instant now
    );

    List<PreparationExpiry> failExpiredPreparations(Instant now, int limit);

    ShareSnapshot revoke(long projectId, UUID shareUuid);

    CodeRisk recordCodeFailure(long shareId, String fingerprintDigest, Instant blockedUntil);

    Optional<CodeRisk> codeRisk(long shareId, String fingerprintDigest);

    void clearCodeFailures(long shareId, String fingerprintDigest);

    AccessSession createAccessSession(
        long shareId,
        String sessionDigest,
        String fingerprintDigest,
        Instant expiresAt
    );

    Optional<AccessSession> findAccessSession(
        long shareId,
        String sessionDigest,
        String fingerprintDigest,
        Instant now
    );

    DownloadReservation issueDownload(
        long shareId,
        long accessSessionId,
        String downloadSessionDigest,
        String countKeyDigest,
        String signedUrlEnvelope,
        Instant expiresAt,
        Instant now
    );

    DownloadIssue recordSuccessfulDownload(
        String downloadSessionDigest,
        String recipientFingerprintDigest,
        long successfulBytes,
        Instant now
    );

    void activatePending(long cacheEntryId, Instant activatedAt);

    void failPending(long cacheEntryId, boolean sourceInvalid);

    record CreateShareRecord(
        UUID shareUuid,
        String publicTokenDigest,
        String extractCodeDigest,
        String extractCodeCiphertext,
        String extractCodeNonce,
        String extractCodeKeyVersion,
        long cacheEntryId,
        long projectId,
        long fileId,
        long revisionId,
        String checksum,
        String opaqueFileId,
        String opaqueRevisionId,
        long createdBy,
        String sourceClient,
        String fileName,
        long sizeBytes,
        String mimeType,
        Instant expiresAt,
        int maxDownloads,
        String state,
        int requestedExpiryDays,
        Instant preparationDeadlineAt,
        Instant activatedAt
    ) {
        CreateShareRecord(
            UUID shareUuid,
            String publicTokenDigest,
            String extractCodeDigest,
            String extractCodeCiphertext,
            String extractCodeNonce,
            String extractCodeKeyVersion,
            long cacheEntryId,
            long projectId,
            long fileId,
            long revisionId,
            String checksum,
            String opaqueFileId,
            String opaqueRevisionId,
            long createdBy,
            String sourceClient,
            String fileName,
            long sizeBytes,
            String mimeType,
            Instant expiresAt,
            int maxDownloads,
            String state
        ) {
            this(
                shareUuid, publicTokenDigest, extractCodeDigest, extractCodeCiphertext,
                extractCodeNonce, extractCodeKeyVersion, cacheEntryId, projectId, fileId,
                revisionId, checksum, opaqueFileId, opaqueRevisionId, createdBy, sourceClient,
                fileName, sizeBytes, mimeType, expiresAt, maxDownloads, state, 1, expiresAt,
                activatedAtForLegacyRecord(state, expiresAt)
            );
        }

        CreateShareRecord(
            UUID shareUuid,
            String publicTokenDigest,
            String extractCodeDigest,
            long cacheEntryId,
            long projectId,
            long fileId,
            long revisionId,
            String checksum,
            String opaqueFileId,
            String opaqueRevisionId,
            long createdBy,
            String sourceClient,
            String fileName,
            long sizeBytes,
            String mimeType,
            Instant expiresAt,
            int maxDownloads,
            String state
        ) {
            this(
                shareUuid, publicTokenDigest, extractCodeDigest, null, null, null,
                cacheEntryId, projectId, fileId, revisionId, checksum, opaqueFileId,
                opaqueRevisionId, createdBy, sourceClient, fileName, sizeBytes, mimeType,
                expiresAt, maxDownloads, state, 1, expiresAt,
                activatedAtForLegacyRecord(state, expiresAt)
            );
        }

        private static Instant activatedAtForLegacyRecord(String state, Instant expiresAt) {
            return ("ACTIVE".equals(state) || "EXHAUSTED".equals(state))
                && expiresAt != null
                ? expiresAt.minusSeconds(86400L)
                : null;
        }
    }

    record ShareSnapshot(
        long id,
        UUID shareUuid,
        long cacheEntryId,
        long projectId,
        long fileId,
        long revisionId,
        String checksum,
        String opaqueFileId,
        String opaqueRevisionId,
        long createdBy,
        String fileName,
        long sizeBytes,
        String mimeType,
        Instant expiresAt,
        int maxDownloads,
        int usedDownloads,
        String state,
        String cacheState,
        String providerObjectRef,
        String extractCodeDigest,
        String extractCodeCiphertext,
        String extractCodeNonce,
        String extractCodeKeyVersion,
        Instant createdAt,
        int requestedExpiryDays,
        Instant preparationDeadlineAt,
        Instant activatedAt,
        long cacheUploadedBytes,
        Instant cacheLastProgressAt
    ) {
        ShareSnapshot(
            long id,
            UUID shareUuid,
            long cacheEntryId,
            long projectId,
            long fileId,
            long revisionId,
            String checksum,
            String opaqueFileId,
            String opaqueRevisionId,
            long createdBy,
            String fileName,
            long sizeBytes,
            String mimeType,
            Instant expiresAt,
            int maxDownloads,
            int usedDownloads,
            String state,
            String cacheState,
            String providerObjectRef,
            String extractCodeDigest,
            String extractCodeCiphertext,
            String extractCodeNonce,
            String extractCodeKeyVersion,
            Instant createdAt
        ) {
            this(
                id, shareUuid, cacheEntryId, projectId, fileId, revisionId, checksum,
                opaqueFileId, opaqueRevisionId, createdBy, fileName, sizeBytes, mimeType,
                expiresAt, maxDownloads, usedDownloads, state, cacheState, providerObjectRef,
                extractCodeDigest, extractCodeCiphertext, extractCodeNonce,
                extractCodeKeyVersion, createdAt, 1, expiresAt,
                legacyActivatedAt(state, createdAt),
                "READY".equals(cacheState) ? sizeBytes : 0L, createdAt
            );
        }

        ShareSnapshot(
            long id,
            UUID shareUuid,
            long cacheEntryId,
            long projectId,
            long fileId,
            long revisionId,
            String checksum,
            String opaqueFileId,
            String opaqueRevisionId,
            long createdBy,
            String fileName,
            long sizeBytes,
            String mimeType,
            Instant expiresAt,
            int maxDownloads,
            int usedDownloads,
            String state,
            String cacheState,
            String providerObjectRef,
            String extractCodeDigest,
            Instant createdAt
        ) {
            this(
                id, shareUuid, cacheEntryId, projectId, fileId, revisionId, checksum,
                opaqueFileId, opaqueRevisionId, createdBy, fileName, sizeBytes, mimeType,
                expiresAt, maxDownloads, usedDownloads, state, cacheState, providerObjectRef,
                extractCodeDigest, null, null, null, createdAt, 1, expiresAt,
                legacyActivatedAt(state, createdAt),
                "READY".equals(cacheState) ? sizeBytes : 0L, createdAt
            );
        }

        private static Instant legacyActivatedAt(String state, Instant createdAt) {
            return "ACTIVE".equals(state) || "EXHAUSTED".equals(state) ? createdAt : null;
        }
    }

    record ShareResolution(ShareSnapshot share, boolean reused) {
    }

    record CodeRisk(int failedAttempts, Instant blockedUntil) {
    }

    record PreparationExpiry(long creatorId, UUID shareUuid, UUID cacheUuid) {
    }

    record AccessSession(long id, Instant expiresAt) {
    }

    record DownloadIssue(long cacheEntryId, boolean counted, int remainingDownloads) {
    }

    record DownloadReservation(
        long cacheEntryId,
        boolean newlyIssued,
        int remainingDownloads,
        String signedUrlEnvelope,
        Instant expiresAt
    ) {
    }
}
