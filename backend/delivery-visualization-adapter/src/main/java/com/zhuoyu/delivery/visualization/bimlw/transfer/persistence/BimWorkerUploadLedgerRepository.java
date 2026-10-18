package com.zhuoyu.delivery.visualization.bimlw.transfer.persistence;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/** Restart-safe upload state used by the future remote-worker HTTP facade. */
public interface BimWorkerUploadLedgerRepository {

    Set<String> REQUIRED_SLOTS = Set.of(
        "FRAGMENTS_MODEL",
        "PROPERTIES",
        "RELATIONS",
        "COMPONENT_INDEX",
        "MODEL_METADATA",
        "QUALITY_REPORT",
        "THUMBNAIL_IMAGE",
        "PREVIEW_IMAGE",
        "CANDIDATE_MANIFEST"
    );

    UploadSnapshot createOrLoad(CreateUpload command);

    Optional<UploadSnapshot> findByCommand(String commandHandle);

    Optional<UploadSnapshot> findBySession(String sessionHandle);

    long countActive(Instant now);

    PartSnapshot reservePart(ReservePart command);

    PartSnapshot commitPart(CommitPart command);

    UploadSnapshot markBatchVerified(
        String commandHandle,
        long expectedRowVersion
    );

    PublicationSnapshot preparePublication(PreparePublication command);

    PublicationSnapshot decidePublication(DecidePublication command);

    Optional<PublicationSnapshot> findPublication(String commandHandle);

    enum UploadState {
        UPLOADING,
        VERIFYING,
        PUBLISHING,
        OUTCOME_UNKNOWN,
        ACCEPTED,
        REJECTED,
        ABORTED,
        EXPIRED
    }

    enum MemberState {
        PENDING,
        UPLOADING,
        COMPLETE,
        VERIFIED,
        REJECTED
    }

    enum PartState {
        RESERVED,
        COMMITTED,
        REJECTED
    }

    enum PublicationState {
        PENDING,
        ACCEPTED,
        REJECTED,
        OUTCOME_UNKNOWN
    }

    record MemberDeclaration(
        String slotCode,
        String objectHandle,
        long sizeBytes,
        String contentSha256,
        String mimeType
    ) {
        public MemberDeclaration {
            slotCode = requireSlot(slotCode);
            objectHandle = requireHandle(objectHandle, "bimuploadobject_");
            if (sizeBytes < 1L) {
                throw new IllegalArgumentException("sizeBytes must be positive");
            }
            contentSha256 = requireDigest(contentSha256, "contentSha256");
            mimeType = requireText(mimeType, "mimeType", 128);
        }
    }

    record CreateUpload(
        long jobId,
        long attemptId,
        long projectId,
        String nodeHandle,
        String attemptHandle,
        long leaseEpoch,
        String fencingTokenDigest,
        String sessionHandle,
        String credentialHash,
        String batchHandle,
        String commandHandle,
        String inventoryDigest,
        Instant expiresAt,
        List<MemberDeclaration> members
    ) {
        public CreateUpload {
            requirePositive(jobId, "jobId");
            requirePositive(attemptId, "attemptId");
            requirePositive(projectId, "projectId");
            nodeHandle = requireHandle(nodeHandle, "bimnode_");
            attemptHandle = requireHandle(attemptHandle, "bimattempt_");
            requirePositive(leaseEpoch, "leaseEpoch");
            fencingTokenDigest = requireDigest(
                fencingTokenDigest,
                "fencingTokenDigest"
            );
            sessionHandle = requireHandle(sessionHandle, "bimupload_");
            credentialHash = requireDigest(credentialHash, "credentialHash");
            batchHandle = requireHandle(batchHandle, "bimbatch_");
            commandHandle = requireHandle(commandHandle, "bimcmd_");
            inventoryDigest = requireDigest(
                inventoryDigest,
                "inventoryDigest"
            );
            expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
            members = List.copyOf(Objects.requireNonNull(members, "members"));
            if (members.size() != REQUIRED_SLOTS.size()
                || !members.stream().map(MemberDeclaration::slotCode)
                    .collect(java.util.stream.Collectors.toSet())
                    .equals(REQUIRED_SLOTS)
                || members.stream().map(MemberDeclaration::objectHandle)
                    .distinct().count() != REQUIRED_SLOTS.size()) {
                throw new IllegalArgumentException(
                    "members must contain the exact unique 8+1 inventory"
                );
            }
        }
    }

    record MemberSnapshot(
        String slotCode,
        String objectHandle,
        long declaredSizeBytes,
        String declaredSha256,
        String declaredMimeType,
        long nextPartNumber,
        long nextOffset,
        MemberState state,
        long rowVersion
    ) { }

    record UploadSnapshot(
        long sessionId,
        long jobId,
        long attemptId,
        long projectId,
        String nodeHandle,
        String attemptHandle,
        long leaseEpoch,
        String fencingTokenDigest,
        String sessionHandle,
        String credentialHash,
        String batchHandle,
        String commandHandle,
        String inventoryDigest,
        UploadState state,
        long rowVersion,
        Instant expiresAt,
        List<MemberSnapshot> members
    ) {
        public UploadSnapshot {
            members = List.copyOf(members);
        }
    }

    record ReservePart(
        String commandHandle,
        String slotCode,
        long expectedSessionVersion,
        long expectedMemberVersion,
        int partNumber,
        long offset,
        int length,
        String contentSha256,
        boolean finalPart,
        String receiptHandle
    ) {
        public ReservePart {
            commandHandle = requireHandle(commandHandle, "bimcmd_");
            slotCode = requireSlot(slotCode);
            requireNonNegative(expectedSessionVersion, "expectedSessionVersion");
            requireNonNegative(expectedMemberVersion, "expectedMemberVersion");
            if (partNumber < 1 || offset < 0L
                || length < 1 || length > 67_108_864) {
                throw new IllegalArgumentException("part bounds are invalid");
            }
            contentSha256 = requireDigest(contentSha256, "contentSha256");
            receiptHandle = requireHandle(receiptHandle, "bimpart_");
        }
    }

    record CommitPart(
        String commandHandle,
        String slotCode,
        int partNumber,
        String receiptHandle,
        long expectedPartVersion,
        long expectedMemberVersion
    ) {
        public CommitPart {
            commandHandle = requireHandle(commandHandle, "bimcmd_");
            slotCode = requireSlot(slotCode);
            if (partNumber < 1) {
                throw new IllegalArgumentException("partNumber must be positive");
            }
            receiptHandle = requireHandle(receiptHandle, "bimpart_");
            requireNonNegative(expectedPartVersion, "expectedPartVersion");
            requireNonNegative(expectedMemberVersion, "expectedMemberVersion");
        }
    }

    record PartSnapshot(
        long partId,
        long sessionId,
        String slotCode,
        int partNumber,
        long offset,
        int length,
        String contentSha256,
        String receiptHandle,
        boolean finalPart,
        PartState state,
        long rowVersion
    ) { }

    record PreparePublication(
        String commandHandle,
        String batchHandle,
        String semanticCandidateDigest,
        long expectedSessionVersion
    ) {
        public PreparePublication {
            commandHandle = requireHandle(commandHandle, "bimcmd_");
            batchHandle = requireHandle(batchHandle, "bimbatch_");
            semanticCandidateDigest = requireDigest(
                semanticCandidateDigest,
                "semanticCandidateDigest"
            );
            requireNonNegative(expectedSessionVersion, "expectedSessionVersion");
        }
    }

    record DecidePublication(
        String commandHandle,
        String batchHandle,
        String semanticCandidateDigest,
        long expectedPublicationVersion,
        PublicationState state,
        String publicationHandle,
        Long artifactSetId,
        String errorCode
    ) {
        public DecidePublication {
            commandHandle = requireHandle(commandHandle, "bimcmd_");
            batchHandle = requireHandle(batchHandle, "bimbatch_");
            semanticCandidateDigest = requireDigest(
                semanticCandidateDigest,
                "semanticCandidateDigest"
            );
            requireNonNegative(
                expectedPublicationVersion,
                "expectedPublicationVersion"
            );
            state = Objects.requireNonNull(state, "state");
            if (state == PublicationState.PENDING) {
                throw new IllegalArgumentException(
                    "publication cannot be decided back to PENDING"
                );
            }
            publicationHandle = publicationHandle == null
                ? null
                : requireHandle(publicationHandle, "bimpublication_");
            if (artifactSetId != null) requirePositive(artifactSetId, "artifactSetId");
            errorCode = errorCode == null ? null : requireError(errorCode);
            if (state == PublicationState.ACCEPTED
                && (publicationHandle == null || artifactSetId == null
                    || errorCode != null)) {
                throw new IllegalArgumentException(
                    "accepted publication requires handle and artifactSetId"
                );
            }
            if (state == PublicationState.REJECTED && errorCode == null) {
                throw new IllegalArgumentException(
                    "rejected publication requires errorCode"
                );
            }
        }
    }

    record PublicationSnapshot(
        long sessionId,
        String commandHandle,
        String batchHandle,
        String semanticCandidateDigest,
        PublicationState state,
        String publicationHandle,
        Long artifactSetId,
        int reconcileCount,
        String lastErrorCode,
        long rowVersion
    ) { }

    final class LedgerConflictException extends IllegalStateException {
        public LedgerConflictException(String message) {
            super(message);
        }
    }

    private static long requirePositive(long value, String field) {
        if (value <= 0L) throw new IllegalArgumentException(field + " must be positive");
        return value;
    }

    private static long requireNonNegative(long value, String field) {
        if (value < 0L) throw new IllegalArgumentException(field + " cannot be negative");
        return value;
    }

    private static String requireSlot(String value) {
        String safe = Objects.requireNonNull(value, "slotCode");
        if (!REQUIRED_SLOTS.contains(safe)) {
            throw new IllegalArgumentException("slotCode is invalid");
        }
        return safe;
    }

    private static String requireDigest(String value, String field) {
        if (value == null || !value.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return value;
    }

    private static String requireHandle(String value, String prefix) {
        if (value == null || !Pattern.matches(
            Pattern.quote(prefix) + "[0-9a-f]{64}",
            value
        )) {
            throw new IllegalArgumentException("opaque handle is invalid");
        }
        return value;
    }

    private static String requireText(String value, String field, int max) {
        String safe = Objects.requireNonNull(value, field).trim();
        if (safe.isEmpty() || safe.length() > max
            || safe.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return safe;
    }

    private static String requireError(String value) {
        if (!value.matches("[A-Z0-9_]{1,96}")) {
            throw new IllegalArgumentException("errorCode is invalid");
        }
        return value;
    }
}
