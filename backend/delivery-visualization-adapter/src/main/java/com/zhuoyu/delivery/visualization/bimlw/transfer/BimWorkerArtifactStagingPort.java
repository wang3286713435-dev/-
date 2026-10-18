package com.zhuoyu.delivery.visualization.bimlw.transfer;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerProtocolV1;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerUploadContracts;
import java.io.InputStream;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Stores an unpublished remote-worker package behind opaque handles.
 * Implementations keep bucket, object key and exact object version private.
 */
public interface BimWorkerArtifactStagingPort {

    void create(CreateBatch command);

    void append(WritePart command, InputStream content);

    void complete(CompleteObject command);

    VerifiedBatch verify(VerifyBatch command);

    /** Reopens one exact member only after the complete batch was verified. */
    VerifiedMemberContent openVerified(OpenVerifiedMember command);

    void abort(AbortBatch command);

    record StagingMember(
        BimWorkerUploadContracts.UploadMember member,
        String objectHandle
    ) {
        public StagingMember {
            member = Objects.requireNonNull(member, "member");
            objectHandle = requireHandle(objectHandle, "bimuploadobject_");
        }
    }

    record CreateBatch(
        long attemptId,
        long jobId,
        BimWorkerProtocolV1.WorkerBinding binding,
        String batchHandle,
        String commandHandle,
        String sourceBindingDigest,
        String packageSchemaVersion,
        String inventoryDigest,
        List<StagingMember> members,
        Instant createdAt,
        Instant expiresAt
    ) {
        public CreateBatch {
            requirePositive(attemptId, "attemptId");
            requirePositive(jobId, "jobId");
            binding = Objects.requireNonNull(binding, "binding");
            batchHandle = requireHandle(batchHandle, "bimbatch_");
            commandHandle = requireHandle(commandHandle, "bimcmd_");
            sourceBindingDigest = requireDigest(sourceBindingDigest);
            packageSchemaVersion = requireText(
                packageSchemaVersion,
                "packageSchemaVersion"
            );
            inventoryDigest = requireDigest(inventoryDigest);
            members = List.copyOf(Objects.requireNonNull(members, "members"));
            if (members.size()
                != BimWorkerUploadContracts.UploadSlot.values().length) {
                throw new IllegalArgumentException(
                    "members must contain exactly nine staging objects"
                );
            }
            createdAt = Objects.requireNonNull(createdAt, "createdAt");
            expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
            if (!expiresAt.isAfter(createdAt)) {
                throw new IllegalArgumentException(
                    "staging batch must expire after creation"
                );
            }
        }
    }

    record WritePart(
        long attemptId,
        String batchHandle,
        BimWorkerUploadContracts.UploadSlot slot,
        String objectHandle,
        int partNumber,
        long offset,
        int length,
        String contentSha256,
        boolean finalPart,
        String partReceiptHandle
    ) {
        public WritePart {
            requirePositive(attemptId, "attemptId");
            batchHandle = requireHandle(batchHandle, "bimbatch_");
            slot = Objects.requireNonNull(slot, "slot");
            objectHandle = requireHandle(objectHandle, "bimuploadobject_");
            if (partNumber < 1 || offset < 0L || length < 1) {
                throw new IllegalArgumentException(
                    "part number, offset and length are invalid"
                );
            }
            contentSha256 = requireDigest(contentSha256);
            partReceiptHandle = requireHandle(
                partReceiptHandle,
                "bimpart_"
            );
        }
    }

    record CompleteObject(
        long attemptId,
        String batchHandle,
        BimWorkerUploadContracts.UploadSlot slot,
        String objectHandle,
        long sizeBytes,
        String contentSha256,
        String mimeType
    ) {
        public CompleteObject {
            requirePositive(attemptId, "attemptId");
            batchHandle = requireHandle(batchHandle, "bimbatch_");
            slot = Objects.requireNonNull(slot, "slot");
            objectHandle = requireHandle(objectHandle, "bimuploadobject_");
            requirePositive(sizeBytes, "sizeBytes");
            contentSha256 = requireDigest(contentSha256);
            mimeType = requireText(mimeType, "mimeType");
        }
    }

    record VerifyBatch(
        long attemptId,
        long jobId,
        String batchHandle,
        String commandHandle,
        String inventoryDigest,
        List<StagingMember> expectedMembers
    ) {
        public VerifyBatch {
            requirePositive(attemptId, "attemptId");
            requirePositive(jobId, "jobId");
            batchHandle = requireHandle(batchHandle, "bimbatch_");
            commandHandle = requireHandle(commandHandle, "bimcmd_");
            inventoryDigest = requireDigest(inventoryDigest);
            expectedMembers = List.copyOf(Objects.requireNonNull(
                expectedMembers,
                "expectedMembers"
            ));
        }
    }

    record VerifiedMember(
        BimWorkerUploadContracts.UploadSlot slot,
        String objectHandle,
        long sizeBytes,
        String contentSha256,
        String mimeType
    ) {
        public VerifiedMember {
            slot = Objects.requireNonNull(slot, "slot");
            objectHandle = requireHandle(objectHandle, "bimuploadobject_");
            requirePositive(sizeBytes, "sizeBytes");
            contentSha256 = requireDigest(contentSha256);
            mimeType = requireText(mimeType, "mimeType");
        }
    }

    record VerifiedBatch(
        String batchHandle,
        List<VerifiedMember> members,
        Instant verifiedAt
    ) {
        public VerifiedBatch {
            batchHandle = requireHandle(batchHandle, "bimbatch_");
            members = List.copyOf(Objects.requireNonNull(members, "members"));
            verifiedAt = Objects.requireNonNull(verifiedAt, "verifiedAt");
        }
    }

    record OpenVerifiedMember(
        long attemptId,
        long jobId,
        String batchHandle,
        String commandHandle,
        String inventoryDigest,
        VerifiedMember member
    ) {
        public OpenVerifiedMember {
            requirePositive(attemptId, "attemptId");
            requirePositive(jobId, "jobId");
            batchHandle = requireHandle(batchHandle, "bimbatch_");
            commandHandle = requireHandle(commandHandle, "bimcmd_");
            inventoryDigest = requireDigest(inventoryDigest);
            member = Objects.requireNonNull(member, "member");
        }
    }

    record VerifiedMemberContent(
        String batchHandle,
        BimWorkerUploadContracts.UploadSlot slot,
        String objectHandle,
        long sizeBytes,
        String contentSha256,
        String mimeType,
        InputStream content
    ) implements AutoCloseable {
        public VerifiedMemberContent {
            batchHandle = requireHandle(batchHandle, "bimbatch_");
            slot = Objects.requireNonNull(slot, "slot");
            objectHandle = requireHandle(objectHandle, "bimuploadobject_");
            requirePositive(sizeBytes, "sizeBytes");
            contentSha256 = requireDigest(contentSha256);
            mimeType = requireText(mimeType, "mimeType");
            content = Objects.requireNonNull(content, "content");
        }

        @Override
        public void close() throws java.io.IOException {
            content.close();
        }
    }

    record AbortBatch(long attemptId, String batchHandle, String safeReason) {
        public AbortBatch {
            requirePositive(attemptId, "attemptId");
            batchHandle = requireHandle(batchHandle, "bimbatch_");
            safeReason = requireText(safeReason, "safeReason");
        }
    }

    private static long requirePositive(long value, String field) {
        if (value <= 0L) {
            throw new IllegalArgumentException(field + " must be positive");
        }
        return value;
    }

    private static String requireHandle(String value, String prefix) {
        if (value == null
            || !value.matches(java.util.regex.Pattern.quote(prefix)
                + "[0-9a-f]{64}")) {
            throw new IllegalArgumentException("opaque handle is invalid");
        }
        return value;
    }

    private static String requireDigest(String value) {
        if (value == null || !value.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("digest is invalid");
        }
        return value;
    }

    private static String requireText(String value, String field) {
        String safe = Objects.requireNonNull(value, field).trim();
        if (safe.isEmpty()
            || safe.length() > 512
            || safe.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return safe;
    }
}
