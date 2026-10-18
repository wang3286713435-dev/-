package com.zhuoyu.delivery.datasteward.filetask;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ZipTaskArtifactStore {

    void registerReadyArtifact(FileTaskStore.TaskLease lease, ArtifactInput artifact);

    Optional<DownloadGrant> findReadyArtifact(
        long projectId,
        UUID taskUuid,
        UUID artifactUuid,
        Instant now
    );

    Optional<DownloadGrant> findReadyArtifact(long projectId, UUID taskUuid, Instant now);

    void issueDownloadTicket(
        long projectId,
        UUID taskUuid,
        UUID artifactUuid,
        String ticketDigest,
        long issuedTo,
        Instant issuedAt,
        Instant expiresAt
    );

    Optional<DownloadGrant> consumeDownloadTicket(
        String ticketDigest,
        long issuedTo,
        Instant now
    );

    int revokeDownloadTickets(long projectId, UUID taskUuid, Instant now);

    int expireDownloadTickets(Instant now, int limit);

    List<CleanupCandidate> listExpiredCleanupCandidates(Instant now, int limit);

    void markCleanupPending(
        long projectId,
        UUID taskUuid,
        UUID artifactUuid,
        long expectedRowVersion,
        Instant now
    );

    void markCleaned(
        long projectId,
        UUID taskUuid,
        UUID artifactUuid,
        long expectedRowVersion,
        Instant now
    );

    record ArtifactInput(
        UUID artifactUuid,
        long storageObjectId,
        Long objectVersionId,
        String checksum,
        long sizeBytes,
        Instant createdAt,
        Instant expiresAt
    ) {

        public ArtifactInput {
            if (artifactUuid == null) {
                throw new NullPointerException("artifactUuid");
            }
            if (storageObjectId <= 0L || (objectVersionId != null && objectVersionId <= 0L)) {
                throw new IllegalArgumentException("artifact object ids must be positive");
            }
            if (checksum == null || !checksum.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("checksum must be a lowercase SHA-256 digest");
            }
            if (sizeBytes < 0L) {
                throw new IllegalArgumentException("sizeBytes must not be negative");
            }
            if (createdAt == null || expiresAt == null || !expiresAt.isAfter(createdAt)) {
                throw new IllegalArgumentException("ZIP artifact expiry must be after creation");
            }
        }
    }

    record CleanupCandidate(
        long projectId,
        UUID taskUuid,
        UUID artifactUuid,
        String state,
        long storageObjectId,
        Long objectVersionId,
        String checksum,
        long sizeBytes,
        long rowVersion,
        Instant expiresAt
    ) {

        public CleanupCandidate {
            if (!"READY".equals(state) && !"CLEANUP_PENDING".equals(state)) {
                throw new IllegalArgumentException("cleanup candidate state is invalid");
            }
        }
    }

    record DownloadGrant(
        long projectId,
        UUID taskUuid,
        UUID artifactUuid,
        long storageObjectId,
        Long objectVersionId,
        String checksum,
        long sizeBytes
    ) {
    }
}
