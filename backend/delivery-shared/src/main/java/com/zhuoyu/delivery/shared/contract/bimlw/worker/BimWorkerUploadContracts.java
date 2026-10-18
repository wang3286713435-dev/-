package com.zhuoyu.delivery.shared.contract.bimlw.worker;

import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/** Stateful multipart gateway contracts for one exact 8+1 candidate package. */
public final class BimWorkerUploadContracts {

    public static final int MAX_PART_BYTES = 64 * 1024 * 1024;
    private static final int MIN_RECOMMENDED_PART_BYTES = 5 * 1024 * 1024;
    private static final long MAX_SAFE_INTEGER = 9_007_199_254_740_991L;
    private static final Pattern SHA_256 = Pattern.compile("[0-9a-f]{64}");

    private BimWorkerUploadContracts() {
    }

    public enum UploadSlot {
        FRAGMENTS_MODEL("application/octet-stream"),
        PROPERTIES("application/json"),
        RELATIONS("application/json"),
        COMPONENT_INDEX("application/json"),
        MODEL_METADATA("application/json"),
        QUALITY_REPORT("application/json"),
        THUMBNAIL_IMAGE("image/png"),
        PREVIEW_IMAGE("image/png"),
        CANDIDATE_MANIFEST("application/json");

        private final String mimeType;

        UploadSlot(String mimeType) {
            this.mimeType = mimeType;
        }

        public String mimeType() {
            return mimeType;
        }
    }

    public enum FinalizeState {
        UPLOAD_COMPLETE,
        OUTCOME_UNKNOWN,
        REJECTED
    }

    public record UploadMember(
        UploadSlot slot,
        long sizeBytes,
        String contentSha256,
        String mimeType
    ) {
        public UploadMember {
            slot = Objects.requireNonNull(slot, "slot");
            if (sizeBytes < 1L || sizeBytes > MAX_SAFE_INTEGER) {
                throw new IllegalArgumentException(
                    "sizeBytes must be a positive cross-language safe integer"
                );
            }
            contentSha256 = requireDigest(
                contentSha256,
                "contentSha256"
            );
            if (!slot.mimeType().equals(mimeType)) {
                throw new IllegalArgumentException(
                    "mimeType must match the frozen upload slot"
                );
            }
        }
    }

    public record UploadObjectTarget(
        UploadSlot slot,
        String objectHandle
    ) {
        public UploadObjectTarget {
            slot = Objects.requireNonNull(slot, "slot");
            objectHandle = BimWorkerProtocolV1.requireHandle(
                objectHandle,
                "bimuploadobject_",
                "objectHandle"
            );
        }
    }

    public record MultipartCreateRequest(
        BimWorkerProtocolV1.Metadata metadata,
        BimWorkerProtocolV1.WorkerBinding binding,
        String attemptCredential,
        String commandHandle,
        String packageSchemaVersion,
        List<UploadMember> members,
        String inventoryDigest
    ) {
        public MultipartCreateRequest {
            metadata = Objects.requireNonNull(metadata, "metadata");
            binding = Objects.requireNonNull(binding, "binding");
            attemptCredential = BimWorkerProtocolV1.requireCredential(
                attemptCredential,
                "bimcred_",
                "attemptCredential"
            );
            commandHandle = BimWorkerProtocolV1.requireHandle(
                commandHandle,
                "bimcmd_",
                "commandHandle"
            );
            if (!BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION.equals(
                packageSchemaVersion
            )) {
                throw new IllegalArgumentException(
                    "packageSchemaVersion must be the exact-source schema"
                );
            }
            members = canonicalMembers(members);
            inventoryDigest = requireDigest(
                inventoryDigest,
                "inventoryDigest"
            );
        }

        @Override
        public String toString() {
            return "MultipartCreateRequest[metadata="
                + metadata
                + ", binding="
                + binding
                + ", attemptCredential=<redacted>, commandHandle="
                + commandHandle
                + ", packageSchemaVersion="
                + packageSchemaVersion
                + ", members="
                + members
                + ", inventoryDigest="
                + inventoryDigest
                + "]";
        }
    }

    public record MultipartCreateResponse(
        BimWorkerProtocolV1.Metadata metadata,
        BimWorkerProtocolV1.WorkerBinding binding,
        String batchHandle,
        String sessionHandle,
        String uploadCredential,
        int partSizeBytes,
        List<UploadObjectTarget> targets,
        boolean requiresUpload,
        Instant expiresAt
    ) {
        public MultipartCreateResponse(
            BimWorkerProtocolV1.Metadata metadata,
            BimWorkerProtocolV1.WorkerBinding binding,
            String batchHandle,
            String sessionHandle,
            String uploadCredential,
            int partSizeBytes,
            List<UploadObjectTarget> targets,
            Instant expiresAt
        ) {
            this(
                metadata,
                binding,
                batchHandle,
                sessionHandle,
                uploadCredential,
                partSizeBytes,
                targets,
                true,
                expiresAt
            );
        }

        public MultipartCreateResponse {
            metadata = Objects.requireNonNull(metadata, "metadata");
            binding = Objects.requireNonNull(binding, "binding");
            batchHandle = BimWorkerProtocolV1.requireHandle(
                batchHandle,
                "bimbatch_",
                "batchHandle"
            );
            sessionHandle = BimWorkerProtocolV1.requireHandle(
                sessionHandle,
                "bimupload_",
                "sessionHandle"
            );
            uploadCredential = BimWorkerProtocolV1.requireCredential(
                uploadCredential,
                "bimuploadcred_",
                "uploadCredential"
            );
            if (partSizeBytes < MIN_RECOMMENDED_PART_BYTES
                || partSizeBytes > MAX_PART_BYTES) {
                throw new IllegalArgumentException(
                    "partSizeBytes must be between 5 MiB and 64 MiB"
                );
            }
            targets = canonicalTargets(targets);
            expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
            if (requiresUpload && !expiresAt.isAfter(metadata.sentAt())) {
                throw new IllegalArgumentException(
                    "upload session must expire after issue"
                );
            }
        }

        @Override
        public String toString() {
            return "MultipartCreateResponse[metadata="
                + metadata
                + ", binding="
                + binding
                + ", batchHandle="
                + batchHandle
                + ", sessionHandle="
                + sessionHandle
                + ", uploadCredential=<redacted>, partSizeBytes="
                + partSizeBytes
                + ", targets="
                + targets
                + ", requiresUpload="
                + requiresUpload
                + ", expiresAt="
                + expiresAt
                + "]";
        }
    }

    public record PartUploadRequest(
        BimWorkerProtocolV1.Metadata metadata,
        BimWorkerProtocolV1.WorkerBinding binding,
        String sessionHandle,
        String uploadCredential,
        UploadSlot slot,
        String objectHandle,
        int partNumber,
        long offset,
        int length,
        String contentSha256,
        boolean finalPart
    ) {
        public PartUploadRequest {
            metadata = Objects.requireNonNull(metadata, "metadata");
            binding = Objects.requireNonNull(binding, "binding");
            sessionHandle = BimWorkerProtocolV1.requireHandle(
                sessionHandle,
                "bimupload_",
                "sessionHandle"
            );
            uploadCredential = BimWorkerProtocolV1.requireCredential(
                uploadCredential,
                "bimuploadcred_",
                "uploadCredential"
            );
            slot = Objects.requireNonNull(slot, "slot");
            objectHandle = BimWorkerProtocolV1.requireHandle(
                objectHandle,
                "bimuploadobject_",
                "objectHandle"
            );
            if (partNumber < 1) {
                throw new IllegalArgumentException(
                    "partNumber must be positive"
                );
            }
            if (offset < 0L) {
                throw new IllegalArgumentException(
                    "offset must be non-negative"
                );
            }
            if (length < 1 || length > MAX_PART_BYTES) {
                throw new IllegalArgumentException(
                    "length must be between one byte and 64 MiB"
                );
            }
            contentSha256 = requireDigest(
                contentSha256,
                "contentSha256"
            );
        }

        @Override
        public String toString() {
            return "PartUploadRequest[metadata="
                + metadata
                + ", binding="
                + binding
                + ", sessionHandle="
                + sessionHandle
                + ", uploadCredential=<redacted>, slot="
                + slot
                + ", objectHandle="
                + objectHandle
                + ", partNumber="
                + partNumber
                + ", offset="
                + offset
                + ", length="
                + length
                + ", contentSha256="
                + contentSha256
                + ", finalPart="
                + finalPart
                + "]";
        }
    }

    public record PartUploadResponse(
        BimWorkerProtocolV1.Metadata metadata,
        BimWorkerProtocolV1.WorkerBinding binding,
        String sessionHandle,
        UploadSlot slot,
        String objectHandle,
        int partNumber,
        String partReceiptHandle,
        long nextOffset,
        Instant serverTime
    ) {
        public PartUploadResponse {
            metadata = Objects.requireNonNull(metadata, "metadata");
            binding = Objects.requireNonNull(binding, "binding");
            sessionHandle = BimWorkerProtocolV1.requireHandle(
                sessionHandle,
                "bimupload_",
                "sessionHandle"
            );
            slot = Objects.requireNonNull(slot, "slot");
            objectHandle = BimWorkerProtocolV1.requireHandle(
                objectHandle,
                "bimuploadobject_",
                "objectHandle"
            );
            if (partNumber < 1) {
                throw new IllegalArgumentException(
                    "partNumber must be positive"
                );
            }
            partReceiptHandle = BimWorkerProtocolV1.requireHandle(
                partReceiptHandle,
                "bimpart_",
                "partReceiptHandle"
            );
            if (nextOffset < 1L) {
                throw new IllegalArgumentException(
                    "nextOffset must be positive"
                );
            }
            serverTime = Objects.requireNonNull(serverTime, "serverTime");
        }
    }

    public record MultipartFinalizeRequest(
        BimWorkerProtocolV1.Metadata metadata,
        BimWorkerProtocolV1.WorkerBinding binding,
        String attemptCredential,
        String sessionHandle,
        String uploadCredential,
        String batchHandle,
        String commandHandle,
        String inventoryDigest
    ) {
        public MultipartFinalizeRequest {
            metadata = Objects.requireNonNull(metadata, "metadata");
            binding = Objects.requireNonNull(binding, "binding");
            attemptCredential = BimWorkerProtocolV1.requireCredential(
                attemptCredential,
                "bimcred_",
                "attemptCredential"
            );
            sessionHandle = BimWorkerProtocolV1.requireHandle(
                sessionHandle,
                "bimupload_",
                "sessionHandle"
            );
            uploadCredential = BimWorkerProtocolV1.requireCredential(
                uploadCredential,
                "bimuploadcred_",
                "uploadCredential"
            );
            batchHandle = BimWorkerProtocolV1.requireHandle(
                batchHandle,
                "bimbatch_",
                "batchHandle"
            );
            commandHandle = BimWorkerProtocolV1.requireHandle(
                commandHandle,
                "bimcmd_",
                "commandHandle"
            );
            inventoryDigest = requireDigest(
                inventoryDigest,
                "inventoryDigest"
            );
        }

        @Override
        public String toString() {
            return "MultipartFinalizeRequest[metadata="
                + metadata
                + ", binding="
                + binding
                + ", attemptCredential=<redacted>, sessionHandle="
                + sessionHandle
                + ", uploadCredential=<redacted>, batchHandle="
                + batchHandle
                + ", commandHandle="
                + commandHandle
                + ", inventoryDigest="
                + inventoryDigest
                + "]";
        }
    }

    public record MultipartFinalizeResponse(
        BimWorkerProtocolV1.Metadata metadata,
        BimWorkerProtocolV1.WorkerBinding binding,
        String batchHandle,
        String commandHandle,
        FinalizeState state,
        String inventoryDigest,
        boolean idempotentReplay,
        Instant serverTime
    ) {
        public MultipartFinalizeResponse {
            metadata = Objects.requireNonNull(metadata, "metadata");
            binding = Objects.requireNonNull(binding, "binding");
            batchHandle = BimWorkerProtocolV1.requireHandle(
                batchHandle,
                "bimbatch_",
                "batchHandle"
            );
            commandHandle = BimWorkerProtocolV1.requireHandle(
                commandHandle,
                "bimcmd_",
                "commandHandle"
            );
            state = Objects.requireNonNull(state, "state");
            inventoryDigest = requireDigest(
                inventoryDigest,
                "inventoryDigest"
            );
            serverTime = Objects.requireNonNull(serverTime, "serverTime");
        }
    }

    private static List<UploadMember> canonicalMembers(
        List<UploadMember> members
    ) {
        List<UploadMember> safe = List.copyOf(Objects.requireNonNull(
            members,
            "members"
        ));
        List<UploadSlot> expected = Arrays.asList(UploadSlot.values());
        if (!safe.stream().map(UploadMember::slot).toList().equals(expected)) {
            throw new IllegalArgumentException(
                "members must contain the canonical eight payloads plus candidate manifest"
            );
        }
        return safe;
    }

    private static List<UploadObjectTarget> canonicalTargets(
        List<UploadObjectTarget> targets
    ) {
        List<UploadObjectTarget> safe = List.copyOf(Objects.requireNonNull(
            targets,
            "targets"
        ));
        List<UploadSlot> expected = Arrays.asList(UploadSlot.values());
        if (!safe.stream().map(UploadObjectTarget::slot).toList()
            .equals(expected)
            || new HashSet<>(safe.stream()
                .map(UploadObjectTarget::objectHandle)
                .toList()).size() != expected.size()) {
            throw new IllegalArgumentException(
                "targets must contain nine canonical distinct upload objects"
            );
        }
        return safe;
    }

    private static String requireDigest(String value, String field) {
        if (value == null || !SHA_256.matcher(value).matches()) {
            throw new IllegalArgumentException(
                field + " must be a lowercase SHA-256 digest"
            );
        }
        return value;
    }
}
