package com.zhuoyu.delivery.visualization.bimlw.port;

import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactDigestV3;
import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactPayloadSlot;
import com.zhuoyu.delivery.visualization.bimlw.artifact.VerifiedBimArtifactPackage;
import com.zhuoyu.delivery.visualization.bimlw.domain.BimOutputSlot;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

public interface ArtifactStorePort {

    String V2_CONTRACT_VERSION = "artifact-store-contract/2";
    String V2_ARTIFACT_BINDING =
        "authoritative-ledger/exact-object-version";
    String V2_BATCH_ATTEMPT_BINDING =
        "authoritative-ledger/immutable-one-to-one";

    static Set<BimOutputSlot> v2BusinessSlots() {
        return Set.of(
            BimOutputSlot.THUMBNAIL_IMAGE,
            BimOutputSlot.PREVIEW_IMAGE,
            BimOutputSlot.FRAGMENTS_MODEL,
            BimOutputSlot.PROPERTIES,
            BimOutputSlot.RELATIONS,
            BimOutputSlot.COMPONENT_INDEX,
            BimOutputSlot.MODEL_METADATA,
            BimOutputSlot.QUALITY_REPORT
        );
    }

    static List<BimOutputSlot> v2PublicationSlots() {
        return List.of(
            BimOutputSlot.FRAGMENTS_MODEL,
            BimOutputSlot.PROPERTIES,
            BimOutputSlot.RELATIONS,
            BimOutputSlot.COMPONENT_INDEX,
            BimOutputSlot.MODEL_METADATA,
            BimOutputSlot.QUALITY_REPORT,
            BimOutputSlot.THUMBNAIL_IMAGE,
            BimOutputSlot.PREVIEW_IMAGE,
            BimOutputSlot.MANIFEST
        );
    }

    /**
     * Stages one immutable 8+1 CONTRACT-V2 batch. Implementations must treat
     * the idempotency key as stable for the batch and attempt pair. Every
     * returned artifact handle is resolved internally through the
     * authoritative ledger to one exact object version; physical storage
     * coordinates must never cross this port.
     */
    default V2PayloadStageResult storeVerifiedBimViewV2(
        V2BatchHandle batchHandle,
        V2AttemptHandle attemptHandle,
        V2IdempotencyKey idempotencyKey,
        Path packageRoot,
        VerifiedBimArtifactPackage verifiedPackage
    ) {
        throw unsupportedV2();
    }

    /**
     * Seals the separately bound and semantically validated V2 manifest as
     * the ninth object. The command must refer to the exact eight payload
     * handles returned by the same batch, attempt and idempotency key.
     */
    default V2BatchResult sealVerifiedBimViewV2(
        V2ManifestSealCommand command
    ) {
        throw unsupportedV2();
    }

    /**
     * Opens one exact unpublished payload for semantic validation. The
     * implementation must resolve the opaque evidence through the
     * authoritative ledger and keep bucket, key, object version and database
     * identifiers behind this port.
     */
    default V2PayloadContent openStagedV2Payload(
        V2PayloadReadCommand command
    ) {
        throw unsupportedV2();
    }

    /**
     * Resolves the exact sealed 8+1 staged object set for publication while
     * keeping bucket, key and exact object version inside the storage layer.
     * Implementations must execute this operation in the caller's active
     * publication transaction and lock the authoritative ledger rows.
     */
    default List<V2ResolvedPublicationArtifact> resolveV2Publication(
        V2PublicationResolveCommand command
    ) {
        throw unsupportedV2();
    }

    /**
     * Atomically publishes the complete manifest plus all eight business
     * artifacts. No individual artifact may become visible independently.
     * Implementations must compare-and-set and deduplicate by the exact
     * operation, batch, attempt and idempotency-key tuple. Repeating that
     * tuple must return the recorded result without creating another
     * publication. A batch handle must never be rebound to another attempt.
     */
    default V2BatchResult publishV2(V2BatchCommand command) {
        throw unsupportedV2();
    }

    /**
     * Cleans the complete unpublished batch. Implementations resolve exact
     * object versions internally from the batch handle. A completed batch
     * must never be cleaned; repeated cleanup for the exact operation, batch,
     * attempt and idempotency-key tuple is idempotent. A batch handle must
     * never be rebound to another attempt.
     */
    default V2BatchResult cleanupV2(V2BatchCommand command) {
        throw unsupportedV2();
    }

    /**
     * Reconciles authoritative ledger and exact object-version state. This is
     * the only operation allowed for OUTCOME_UNKNOWN. Reconciliation identity
     * is the exact operation, batch, attempt and idempotency-key tuple, and a
     * batch handle must never be rebound to another attempt.
     */
    default V2BatchResult reconcileV2(V2BatchCommand command) {
        throw unsupportedV2();
    }

    final class V2BatchHandle {

        private final String value;

        public V2BatchHandle(String value) {
            this.value = requireOpaqueHandle(value, "bimbatch_");
        }

        public String value() {
            return value;
        }

        @Override
        public String toString() {
            return "V2BatchHandle[value=" + value + "]";
        }

        @Override
        public boolean equals(Object candidate) {
            return candidate instanceof V2BatchHandle other
                && value.equals(other.value);
        }

        @Override
        public int hashCode() {
            return value.hashCode();
        }
    }

    final class V2ArtifactHandle {

        private final String value;

        public V2ArtifactHandle(String value) {
            this.value = requireOpaqueHandle(value, "bimart_");
        }

        public String value() {
            return value;
        }

        @Override
        public String toString() {
            return "V2ArtifactHandle[value=" + value + "]";
        }

        @Override
        public boolean equals(Object candidate) {
            return candidate instanceof V2ArtifactHandle other
                && value.equals(other.value);
        }

        @Override
        public int hashCode() {
            return value.hashCode();
        }
    }

    final class V2AttemptHandle {

        private final String value;

        public V2AttemptHandle(String value) {
            this.value = requireOpaqueHandle(value, "bimattempt_");
        }

        public String value() {
            return value;
        }

        @Override
        public String toString() {
            return "V2AttemptHandle[value=" + value + "]";
        }

        @Override
        public boolean equals(Object candidate) {
            return candidate instanceof V2AttemptHandle other
                && value.equals(other.value);
        }

        @Override
        public int hashCode() {
            return value.hashCode();
        }
    }

    final class V2ArtifactBatch {

        private final V2BatchHandle batchHandle;
        private final V2AttemptHandle attemptHandle;
        private final V2StagedArtifact manifestEvidence;
        private final Map<BimOutputSlot, V2StagedArtifact> businessArtifactEvidence;
        private final Map<BimOutputSlot, V2ArtifactHandle> businessArtifacts;

        public V2ArtifactBatch(
            V2BatchHandle batchHandle,
            V2AttemptHandle attemptHandle,
            V2StagedArtifact manifestEvidence,
            Map<BimOutputSlot, V2StagedArtifact> businessArtifactEvidence
        ) {
            this.batchHandle = Objects.requireNonNull(
                batchHandle,
                "batchHandle"
            );
            this.attemptHandle = Objects.requireNonNull(
                attemptHandle,
                "attemptHandle"
            );
            this.manifestEvidence = Objects.requireNonNull(
                manifestEvidence,
                "manifestEvidence"
            );
            if (!"application/json".equals(manifestEvidence.mimeType())) {
                throw new IllegalArgumentException(
                    "CONTRACT-V2 manifest must use application/json"
                );
            }
            Objects.requireNonNull(
                businessArtifactEvidence,
                "businessArtifactEvidence"
            );
            EnumMap<BimOutputSlot, V2StagedArtifact> safeEvidence =
                new EnumMap<>(BimOutputSlot.class);
            safeEvidence.putAll(businessArtifactEvidence);
            if (
                safeEvidence.size() != 8
                || !safeEvidence.keySet().equals(v2BusinessSlots())
                || safeEvidence.values().stream().anyMatch(Objects::isNull)
            ) {
                throw new IllegalArgumentException(
                    "CONTRACT-V2 batch must contain exactly eight business slots"
                );
            }
            safeEvidence.forEach((slot, artifact) ->
                requireV2PublicationMime(slot, artifact.mimeType())
            );
            EnumMap<BimOutputSlot, V2ArtifactHandle> safeArtifacts =
                new EnumMap<>(BimOutputSlot.class);
            safeEvidence.forEach((slot, artifact) ->
                safeArtifacts.put(slot, artifact.handle())
            );
            HashSet<V2ArtifactHandle> uniqueArtifacts = new HashSet<>(
                safeArtifacts.values()
            );
            if (
                uniqueArtifacts.size() != 8
                || uniqueArtifacts.contains(manifestEvidence.handle())
            ) {
                throw new IllegalArgumentException(
                    "CONTRACT-V2 batch artifacts must be distinct"
                );
            }
            this.businessArtifactEvidence = Collections.unmodifiableMap(
                safeEvidence
            );
            this.businessArtifacts = Collections.unmodifiableMap(
                safeArtifacts
            );
        }

        public V2BatchHandle batchHandle() {
            return batchHandle;
        }

        public V2AttemptHandle attemptHandle() {
            return attemptHandle;
        }

        public V2ArtifactHandle manifest() {
            return manifestEvidence.handle();
        }

        public V2StagedArtifact manifestEvidence() {
            return manifestEvidence;
        }

        public Map<BimOutputSlot, V2StagedArtifact> businessArtifactEvidence() {
            return businessArtifactEvidence;
        }

        public Map<BimOutputSlot, V2ArtifactHandle> businessArtifacts() {
            return businessArtifacts;
        }

        public V2PublicationResolveCommand publicationResolveCommand(
            V2IdempotencyKey idempotencyKey
        ) {
            Objects.requireNonNull(idempotencyKey, "idempotencyKey");
            List<V2PublicationArtifactEvidence> evidence =
                v2PublicationSlots().stream().map(slot -> {
                    V2StagedArtifact artifact = slot == BimOutputSlot.MANIFEST
                        ? manifestEvidence
                        : businessArtifactEvidence.get(slot);
                    return new V2PublicationArtifactEvidence(
                        slot,
                        artifact.handle(),
                        artifact.checksum(),
                        artifact.mimeType(),
                        artifact.sizeBytes()
                    );
                }).toList();
            return new V2PublicationResolveCommand(
                batchHandle,
                attemptHandle,
                idempotencyKey,
                evidence
            );
        }
    }

    record V2StagedArtifact(
        V2ArtifactHandle handle,
        String checksum,
        String mimeType,
        long sizeBytes
    ) {

        public V2StagedArtifact {
            handle = Objects.requireNonNull(handle, "handle");
            checksum = requireSha256(checksum, "checksum");
            mimeType = requireNonBlank(mimeType, "mimeType");
            if (sizeBytes < 1) {
                throw new IllegalArgumentException(
                    "sizeBytes must be positive"
                );
            }
        }
    }

    record V2PublicationArtifactEvidence(
        BimOutputSlot slot,
        V2ArtifactHandle artifactHandle,
        String checksum,
        String mimeType,
        long sizeBytes
    ) {

        public V2PublicationArtifactEvidence {
            slot = requireV2PublicationSlot(slot);
            artifactHandle = Objects.requireNonNull(
                artifactHandle,
                "artifactHandle"
            );
            checksum = requireSha256(checksum, "checksum");
            mimeType = requireV2PublicationMime(slot, mimeType);
            if (sizeBytes < 1) {
                throw new IllegalArgumentException(
                    "sizeBytes must be positive"
                );
            }
        }
    }

    final class V2PublicationResolveCommand {

        private final V2BatchHandle batchHandle;
        private final V2AttemptHandle attemptHandle;
        private final V2IdempotencyKey idempotencyKey;
        private final List<V2PublicationArtifactEvidence> artifacts;

        public V2PublicationResolveCommand(
            V2BatchHandle batchHandle,
            V2AttemptHandle attemptHandle,
            V2IdempotencyKey idempotencyKey,
            List<V2PublicationArtifactEvidence> artifacts
        ) {
            this.batchHandle = Objects.requireNonNull(
                batchHandle,
                "batchHandle"
            );
            this.attemptHandle = Objects.requireNonNull(
                attemptHandle,
                "attemptHandle"
            );
            this.idempotencyKey = Objects.requireNonNull(
                idempotencyKey,
                "idempotencyKey"
            );
            List<V2PublicationArtifactEvidence> safe = List.copyOf(
                Objects.requireNonNull(artifacts, "artifacts")
            );
            EnumMap<BimOutputSlot, V2PublicationArtifactEvidence> bySlot =
                new EnumMap<>(BimOutputSlot.class);
            for (V2PublicationArtifactEvidence artifact : safe) {
                if (artifact == null || bySlot.put(artifact.slot(), artifact) != null) {
                    throw invalidPublicationEvidence();
                }
            }
            if (
                safe.size() != v2PublicationSlots().size()
                || !bySlot.keySet().equals(Set.copyOf(v2PublicationSlots()))
                || new HashSet<>(safe.stream()
                    .map(V2PublicationArtifactEvidence::artifactHandle)
                    .toList()).size() != v2PublicationSlots().size()
            ) {
                throw invalidPublicationEvidence();
            }
            this.artifacts = v2PublicationSlots().stream()
                .map(bySlot::get)
                .toList();
        }

        public V2BatchHandle batchHandle() {
            return batchHandle;
        }

        public V2AttemptHandle attemptHandle() {
            return attemptHandle;
        }

        public V2IdempotencyKey idempotencyKey() {
            return idempotencyKey;
        }

        public List<V2PublicationArtifactEvidence> artifacts() {
            return artifacts;
        }
    }

    record V2ResolvedPublicationArtifact(
        BimOutputSlot slot,
        V2ArtifactHandle artifactHandle,
        long internalStorageObjectId,
        String checksum,
        String mimeType,
        long sizeBytes
    ) {

        public V2ResolvedPublicationArtifact {
            slot = requireV2PublicationSlot(slot);
            artifactHandle = Objects.requireNonNull(
                artifactHandle,
                "artifactHandle"
            );
            if (internalStorageObjectId < 1) {
                throw new IllegalArgumentException(
                    "internalStorageObjectId must be positive"
                );
            }
            checksum = requireSha256(checksum, "checksum");
            mimeType = requireV2PublicationMime(slot, mimeType);
            if (sizeBytes < 1) {
                throw new IllegalArgumentException(
                    "sizeBytes must be positive"
                );
            }
        }

        @Override
        public String toString() {
            return "V2ResolvedPublicationArtifact[slot="
                + slot
                + ", artifactHandle="
                + artifactHandle
                + ", checksum="
                + checksum
                + ", mimeType="
                + mimeType
                + ", sizeBytes="
                + sizeBytes
                + "]";
        }
    }

    final class V2PayloadReadCommand {

        private final V2BatchHandle batchHandle;
        private final V2AttemptHandle attemptHandle;
        private final V2IdempotencyKey idempotencyKey;
        private final BimOutputSlot slot;
        private final V2ArtifactHandle artifactHandle;
        private final String checksum;
        private final String mimeType;
        private final long sizeBytes;

        public V2PayloadReadCommand(
            V2BatchHandle batchHandle,
            V2AttemptHandle attemptHandle,
            V2IdempotencyKey idempotencyKey,
            BimOutputSlot slot,
            V2ArtifactHandle artifactHandle,
            String checksum,
            String mimeType,
            long sizeBytes
        ) {
            this.batchHandle = Objects.requireNonNull(
                batchHandle,
                "batchHandle"
            );
            this.attemptHandle = Objects.requireNonNull(
                attemptHandle,
                "attemptHandle"
            );
            this.idempotencyKey = Objects.requireNonNull(
                idempotencyKey,
                "idempotencyKey"
            );
            this.slot = Objects.requireNonNull(slot, "slot");
            if (!v2BusinessSlots().contains(slot)) {
                throw new IllegalArgumentException(
                    "only V2 business payloads may be read before publication"
                );
            }
            this.artifactHandle = Objects.requireNonNull(
                artifactHandle,
                "artifactHandle"
            );
            this.checksum = requireSha256(checksum, "checksum");
            this.mimeType = requireNonBlank(mimeType, "mimeType");
            BimArtifactPayloadSlot payloadSlot =
                BimArtifactPayloadSlot.valueOf(slot.name());
            if (!payloadSlot.defaultMimeType().equals(this.mimeType)) {
                throw new IllegalArgumentException(
                    "V2 payload mime type does not match frozen slot"
                );
            }
            if (sizeBytes < 1) {
                throw new IllegalArgumentException(
                    "sizeBytes must be positive"
                );
            }
            this.sizeBytes = sizeBytes;
        }

        public V2BatchHandle batchHandle() {
            return batchHandle;
        }

        public V2AttemptHandle attemptHandle() {
            return attemptHandle;
        }

        public V2IdempotencyKey idempotencyKey() {
            return idempotencyKey;
        }

        public BimOutputSlot slot() {
            return slot;
        }

        public V2ArtifactHandle artifactHandle() {
            return artifactHandle;
        }

        public String checksum() {
            return checksum;
        }

        public String mimeType() {
            return mimeType;
        }

        public long sizeBytes() {
            return sizeBytes;
        }

        @Override
        public String toString() {
            return "V2PayloadReadCommand[batchHandle="
                + batchHandle
                + ", attemptHandle="
                + attemptHandle
                + ", slot="
                + slot
                + ", artifactHandle="
                + artifactHandle
                + ", checksum="
                + checksum
                + ", mimeType="
                + mimeType
                + ", sizeBytes="
                + sizeBytes
                + "]";
        }
    }

    final class V2PayloadContent {

        private final InputStream inputStream;
        private final String checksum;
        private final String mimeType;
        private final long sizeBytes;

        public V2PayloadContent(
            InputStream inputStream,
            String checksum,
            String mimeType,
            long sizeBytes
        ) {
            this.inputStream = Objects.requireNonNull(
                inputStream,
                "inputStream"
            );
            this.checksum = requireSha256(checksum, "checksum");
            this.mimeType = requireNonBlank(mimeType, "mimeType");
            if (sizeBytes < 1) {
                throw new IllegalArgumentException(
                    "sizeBytes must be positive"
                );
            }
            this.sizeBytes = sizeBytes;
        }

        public InputStream inputStream() {
            return inputStream;
        }

        public String checksum() {
            return checksum;
        }

        public String mimeType() {
            return mimeType;
        }

        public long sizeBytes() {
            return sizeBytes;
        }

        @Override
        public String toString() {
            return "V2PayloadContent[checksum="
                + checksum
                + ", mimeType="
                + mimeType
                + ", sizeBytes="
                + sizeBytes
                + "]";
        }
    }

    final class V2PayloadStageResult {

        private final V2BatchHandle batchHandle;
        private final V2AttemptHandle attemptHandle;
        private final V2IdempotencyKey idempotencyKey;
        private final boolean changed;
        private final Map<BimOutputSlot, V2StagedArtifact> businessArtifacts;

        public V2PayloadStageResult(
            V2BatchHandle batchHandle,
            V2AttemptHandle attemptHandle,
            V2IdempotencyKey idempotencyKey,
            boolean changed,
            Map<BimOutputSlot, V2StagedArtifact> businessArtifacts
        ) {
            this.batchHandle = Objects.requireNonNull(
                batchHandle,
                "batchHandle"
            );
            this.attemptHandle = Objects.requireNonNull(
                attemptHandle,
                "attemptHandle"
            );
            this.idempotencyKey = Objects.requireNonNull(
                idempotencyKey,
                "idempotencyKey"
            );
            Objects.requireNonNull(businessArtifacts, "businessArtifacts");
            EnumMap<BimOutputSlot, V2StagedArtifact> safe =
                new EnumMap<>(BimOutputSlot.class);
            safe.putAll(businessArtifacts);
            if (
                safe.size() != 8
                || !safe.keySet().equals(v2BusinessSlots())
                || safe.values().stream().anyMatch(Objects::isNull)
                || new HashSet<>(safe.values().stream()
                    .map(V2StagedArtifact::handle)
                    .toList()).size() != 8
            ) {
                throw new IllegalArgumentException(
                    "V2 payload stage must contain exactly eight distinct slots"
                );
            }
            for (Map.Entry<BimOutputSlot, V2StagedArtifact> entry
                : safe.entrySet()) {
                BimArtifactPayloadSlot slot = BimArtifactPayloadSlot.valueOf(
                    entry.getKey().name()
                );
                if (!slot.defaultMimeType().equals(entry.getValue().mimeType())) {
                    throw new IllegalArgumentException(
                        "V2 payload mime type does not match frozen slot"
                    );
                }
            }
            this.changed = changed;
            this.businessArtifacts = Collections.unmodifiableMap(safe);
        }

        public V2BatchHandle batchHandle() {
            return batchHandle;
        }

        public V2AttemptHandle attemptHandle() {
            return attemptHandle;
        }

        public V2IdempotencyKey idempotencyKey() {
            return idempotencyKey;
        }

        public boolean changed() {
            return changed;
        }

        public boolean idempotentReplay() {
            return !changed;
        }

        public Map<BimOutputSlot, V2StagedArtifact> businessArtifacts() {
            return businessArtifacts;
        }
    }

    final class V2ManifestSealCommand {

        private final V2BatchHandle batchHandle;
        private final V2AttemptHandle attemptHandle;
        private final V2IdempotencyKey idempotencyKey;
        private final V2PayloadStageResult payloadStage;
        private final BimArtifactManifestV2 manifest;
        private final String semanticArtifactSetDigest;

        V2ManifestSealCommand(
            V2BatchHandle batchHandle,
            V2AttemptHandle attemptHandle,
            V2IdempotencyKey idempotencyKey,
            V2PayloadStageResult payloadStage,
            BimArtifactManifestV2 manifest,
            String semanticArtifactSetDigest
        ) {
            this.batchHandle = Objects.requireNonNull(
                batchHandle,
                "batchHandle"
            );
            this.attemptHandle = Objects.requireNonNull(
                attemptHandle,
                "attemptHandle"
            );
            this.idempotencyKey = Objects.requireNonNull(
                idempotencyKey,
                "idempotencyKey"
            );
            this.payloadStage = Objects.requireNonNull(
                payloadStage,
                "payloadStage"
            );
            if (
                !batchHandle.equals(payloadStage.batchHandle())
                || !attemptHandle.equals(payloadStage.attemptHandle())
                || !idempotencyKey.equals(payloadStage.idempotencyKey())
            ) {
                throw new IllegalArgumentException(
                    "manifest seal identity does not match payload stage"
                );
            }
            this.manifest = Objects.requireNonNull(manifest, "manifest");
            this.semanticArtifactSetDigest = requireSha256(
                semanticArtifactSetDigest,
                "semanticArtifactSetDigest"
            );
            BimArtifactDigestV3.Digests verified =
                BimArtifactDigestV3.verify(manifest);
            if (
                !manifest.artifactSetDigest().equals(
                    this.semanticArtifactSetDigest
                )
                || !verified.artifactSetDigest().equals(
                    this.semanticArtifactSetDigest
                )
            ) {
                throw new IllegalArgumentException(
                    "semantic validation evidence does not match manifest"
                );
            }
            for (BimArtifactManifestV2.Payload payload : manifest.payloads()) {
                V2StagedArtifact staged = payloadStage.businessArtifacts().get(
                    BimOutputSlot.valueOf(payload.slot().name())
                );
                if (
                    staged == null
                    || !staged.handle().value().equals(payload.artifactRef())
                    || !staged.checksum().equals(payload.checksum())
                    || staged.sizeBytes() != payload.sizeBytes()
                    || !staged.mimeType().equals(payload.mimeType())
                ) {
                    throw new IllegalArgumentException(
                        "V2 manifest does not bind the exact staged payloads"
                    );
                }
            }
        }

        public V2BatchHandle batchHandle() {
            return batchHandle;
        }

        public V2AttemptHandle attemptHandle() {
            return attemptHandle;
        }

        public V2IdempotencyKey idempotencyKey() {
            return idempotencyKey;
        }

        public V2PayloadStageResult payloadStage() {
            return payloadStage;
        }

        public BimArtifactManifestV2 manifest() {
            return manifest;
        }

        public String semanticArtifactSetDigest() {
            return semanticArtifactSetDigest;
        }
    }

    final class V2IdempotencyKey {

        private final String value;

        public V2IdempotencyKey(String value) {
            this.value = requireOpaqueHandle(value, "bimcmd_");
        }

        public String value() {
            return value;
        }

        @Override
        public String toString() {
            return "V2IdempotencyKey[value=" + value + "]";
        }

        @Override
        public boolean equals(Object candidate) {
            return candidate instanceof V2IdempotencyKey other
                && value.equals(other.value);
        }

        @Override
        public int hashCode() {
            return value.hashCode();
        }
    }

    final class V2BatchCommand {

        private final V2BatchHandle batchHandle;
        private final V2AttemptHandle attemptHandle;
        private final V2IdempotencyKey idempotencyKey;

        public V2BatchCommand(
            V2BatchHandle batchHandle,
            V2AttemptHandle attemptHandle,
            V2IdempotencyKey idempotencyKey
        ) {
            this.batchHandle = Objects.requireNonNull(
                batchHandle,
                "batchHandle"
            );
            this.attemptHandle = Objects.requireNonNull(
                attemptHandle,
                "attemptHandle"
            );
            this.idempotencyKey = Objects.requireNonNull(
                idempotencyKey,
                "idempotencyKey"
            );
        }

        public V2BatchHandle batchHandle() {
            return batchHandle;
        }

        public V2AttemptHandle attemptHandle() {
            return attemptHandle;
        }

        public V2IdempotencyKey idempotencyKey() {
            return idempotencyKey;
        }
    }

    final class V2BatchResult {

        private final V2BatchHandle batchHandle;
        private final V2AttemptHandle attemptHandle;
        private final V2BatchState state;
        private final boolean changed;
        private final V2ArtifactBatch artifactBatch;

        public V2BatchResult(
            V2BatchHandle batchHandle,
            V2AttemptHandle attemptHandle,
            V2BatchState state,
            boolean changed,
            V2ArtifactBatch artifactBatch
        ) {
            this.batchHandle = Objects.requireNonNull(
                batchHandle,
                "batchHandle"
            );
            this.attemptHandle = Objects.requireNonNull(
                attemptHandle,
                "attemptHandle"
            );
            this.state = Objects.requireNonNull(state, "state");
            if (artifactBatch != null) {
                if (
                    !batchHandle.equals(artifactBatch.batchHandle())
                    || !attemptHandle.equals(artifactBatch.attemptHandle())
                ) {
                    throw new IllegalArgumentException(
                        "artifact batch identity does not match result"
                    );
                }
            }
            if (
                (state == V2BatchState.STAGED
                    || state == V2BatchState.COMPLETED)
                && artifactBatch == null
            ) {
                throw new IllegalArgumentException(
                    "staged or completed result requires the exact 8+1 batch"
                );
            }
            if (state == V2BatchState.CLEANED && artifactBatch != null) {
                throw new IllegalArgumentException(
                    "cleaned result must not expose artifact handles"
                );
            }
            this.changed = changed;
            this.artifactBatch = artifactBatch;
        }

        public V2BatchHandle batchHandle() {
            return batchHandle;
        }

        public V2AttemptHandle attemptHandle() {
            return attemptHandle;
        }

        public V2BatchState state() {
            return state;
        }

        public boolean changed() {
            return changed;
        }

        public boolean idempotentReplay() {
            return !changed;
        }

        public V2ArtifactBatch artifactBatch() {
            return artifactBatch;
        }
    }

    enum V2BatchOperation {
        PUBLISH,
        CLEANUP,
        RECONCILE
    }

    enum V2BatchState {
        WRITE_INTENT,
        STAGED,
        COMPLETED,
        CLEANUP_PENDING,
        CLEANED,
        OUTCOME_UNKNOWN;

        public boolean allows(V2BatchOperation operation) {
            Objects.requireNonNull(operation, "operation");
            return switch (this) {
                case WRITE_INTENT ->
                    operation == V2BatchOperation.CLEANUP
                        || operation == V2BatchOperation.RECONCILE;
                case STAGED -> true;
                case COMPLETED ->
                    operation == V2BatchOperation.PUBLISH
                        || operation == V2BatchOperation.RECONCILE;
                case CLEANUP_PENDING, CLEANED ->
                    operation == V2BatchOperation.CLEANUP
                        || operation == V2BatchOperation.RECONCILE;
                case OUTCOME_UNKNOWN ->
                    operation == V2BatchOperation.RECONCILE;
            };
        }

        public void requireAllowed(V2BatchOperation operation) {
            if (!allows(operation)) {
                throw new IllegalStateException(
                    operation + " is forbidden while batch is " + this
                );
            }
        }
    }

    private static String requireOpaqueHandle(String value, String prefix) {
        String safeValue = Objects.requireNonNull(value, "value").trim();
        if (!safeValue.matches(Pattern.quote(prefix) + "[0-9a-f]{64}")) {
            throw new IllegalArgumentException(
                "handle must be an opaque CONTRACT-V2 token"
            );
        }
        return safeValue;
    }

    private static BimOutputSlot requireV2PublicationSlot(BimOutputSlot slot) {
        BimOutputSlot safe = Objects.requireNonNull(slot, "slot");
        if (!v2PublicationSlots().contains(safe)) {
            throw invalidPublicationEvidence();
        }
        return safe;
    }

    private static String requireV2PublicationMime(
        BimOutputSlot slot,
        String mimeType
    ) {
        String safe = requireNonBlank(mimeType, "mimeType");
        String expected = slot == BimOutputSlot.MANIFEST
            ? "application/json"
            : BimArtifactPayloadSlot.valueOf(slot.name()).defaultMimeType();
        if (!expected.equals(safe)) {
            throw invalidPublicationEvidence();
        }
        return safe;
    }

    private static IllegalArgumentException invalidPublicationEvidence() {
        return new IllegalArgumentException(
            "V2 publication evidence must contain the exact 8+1 slot set"
        );
    }

    private static String requireSha256(String value, String name) {
        String safe = requireNonBlank(value, name);
        if (!safe.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException(
                name + " must be lowercase SHA-256"
            );
        }
        return safe;
    }

    private static String requireNonBlank(String value, String name) {
        String safe = Objects.requireNonNull(value, name).trim();
        if (safe.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return safe;
    }

    private static UnsupportedOperationException unsupportedV2() {
        return new UnsupportedOperationException(
            "ArtifactStorePort CONTRACT-V2 is not implemented by this adapter"
        );
    }

    StagedArtifactSet storeVerifiedBimView(
        Path packageRoot,
        VerifiedBimArtifactPackage verifiedPackage
    );

    final class ArtifactRef {

        private static final Pattern OPAQUE_REF =
            Pattern.compile("bimart_[0-9a-f]{64}");

        private final long storageObjectId;
        private final String value;

        public ArtifactRef(long storageObjectId, String value) {
            if (storageObjectId < 1) {
                throw new IllegalArgumentException(
                    "storageObjectId must be positive"
                );
            }
            String safeValue = Objects.requireNonNull(value, "value").trim();
            if (!OPAQUE_REF.matcher(safeValue).matches()) {
                throw new IllegalArgumentException(
                    "artifactRef must be an opaque BIM artifact reference"
                );
            }
            this.storageObjectId = storageObjectId;
            this.value = safeValue;
        }

        public String value() {
            return value;
        }

        public long internalStorageObjectId() {
            return storageObjectId;
        }

        @Override
        public String toString() {
            return "ArtifactRef[value=" + value + "]";
        }

        @Override
        public boolean equals(Object candidate) {
            return candidate instanceof ArtifactRef other
                && storageObjectId == other.storageObjectId
                && value.equals(other.value);
        }

        @Override
        public int hashCode() {
            return Objects.hash(storageObjectId, value);
        }
    }

    interface StagedArtifactSet extends AutoCloseable {

        ArtifactRef manifestRef();

        Map<BimOutputSlot, ArtifactRef> businessArtifacts();

        void markPublished();

        boolean published();

        @Override
        void close();
    }
}
