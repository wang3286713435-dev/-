package com.zhuoyu.delivery.shared.contract.bimlw;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

public record BimArtifactManifestV2(
    String manifestSchemaVersion,
    Binding binding,
    Source source,
    Converter converter,
    String configHash,
    List<Payload> payloads,
    String payloadSetDigest,
    String bindingManifestDigest,
    String artifactSetDigest
) {

    public static final String SCHEMA_VERSION = "bim-lw-artifact-set/2";
    public static final String EXACT_SOURCE_SCHEMA_VERSION =
        "bim-lw-artifact-set/3";
    private static final Pattern OPAQUE_ARTIFACT_REF = Pattern.compile(
        "bimart_[0-9a-f]{64}"
    );
    private static final Pattern SHA_256 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern OPAQUE_ASCII_IDENTIFIER = Pattern.compile(
        "[A-Za-z0-9._:+@=\\-]{1,256}"
    );
    private static final long MAX_CROSS_LANGUAGE_SAFE_INTEGER =
        9_007_199_254_740_991L;

    public BimArtifactManifestV2 {
        if (!SCHEMA_VERSION.equals(manifestSchemaVersion)
            && !EXACT_SOURCE_SCHEMA_VERSION.equals(manifestSchemaVersion)) {
            throw new IllegalArgumentException(
                "manifestSchemaVersion must be " + SCHEMA_VERSION
                    + " or " + EXACT_SOURCE_SCHEMA_VERSION
            );
        }
        binding = Objects.requireNonNull(binding, "binding");
        source = Objects.requireNonNull(source, "source");
        if (SCHEMA_VERSION.equals(manifestSchemaVersion)
            && source.hasExactPhysicalBinding()) {
            throw new IllegalArgumentException(
                "V2 source must not contain V3 physical binding fields"
            );
        }
        if (EXACT_SOURCE_SCHEMA_VERSION.equals(manifestSchemaVersion)
            && !source.hasExactPhysicalBinding()) {
            throw new IllegalArgumentException(
                "V3 source requires storageObjectId and physicalObjectVersionId"
            );
        }
        requireSha256("source.checksum", source.checksum());
        if (
            source.sizeBytes() <= 0L
                || source.sizeBytes() > MAX_CROSS_LANGUAGE_SAFE_INTEGER
        ) {
            throw new IllegalArgumentException(
                "source.sizeBytes must be a positive safe integer"
            );
        }
        converter = Objects.requireNonNull(converter, "converter");
        configHash = requireSha256("configHash", configHash);
        payloads = List.copyOf(payloads);
        requireAllPayloadSlots(payloads);
        payloadSetDigest = requireSha256(
            "payloadSetDigest",
            payloadSetDigest
        );
        bindingManifestDigest = requireSha256(
            "bindingManifestDigest",
            bindingManifestDigest
        );
        artifactSetDigest = requireSha256(
            "artifactSetDigest",
            artifactSetDigest
        );
    }

    private static void requireAllPayloadSlots(List<Payload> payloads) {
        EnumSet<BimArtifactPayloadSlot> actual = EnumSet.noneOf(
            BimArtifactPayloadSlot.class
        );
        Set<String> artifactRefs = new HashSet<>();
        for (Payload payload : payloads) {
            BimArtifactPayloadSlot slot = Objects.requireNonNull(
                Objects.requireNonNull(payload, "payload").slot(),
                "payload.slot"
            );
            if (!actual.add(slot)) {
                throw new IllegalArgumentException(
                    "manifest payloads contain duplicate slot: " + slot
                );
            }
            if (!payload.bindingNeutral()) {
                throw new IllegalArgumentException(
                    "payload bindingNeutral must be true for slot: " + slot
                );
            }
            String artifactRef = Objects.requireNonNull(
                payload.artifactRef(),
                "payload.artifactRef"
            );
            if (!OPAQUE_ARTIFACT_REF.matcher(artifactRef).matches()) {
                throw new IllegalArgumentException(
                    "artifactRef must be an opaque BIM artifact reference"
                );
            }
            if (!artifactRefs.add(artifactRef)) {
                throw new IllegalArgumentException(
                    "manifest payloads contain duplicate artifactRef"
                );
            }
            requireSha256("payload checksum", payload.checksum(), slot);
            if (!slot.defaultMimeType().equals(payload.mimeType())) {
                throw new IllegalArgumentException(
                    "payload mimeType must match the frozen slot contract: "
                        + slot
                );
            }
            if (
                payload.sizeBytes() <= 0L
                    || payload.sizeBytes() > MAX_CROSS_LANGUAGE_SAFE_INTEGER
            ) {
                throw new IllegalArgumentException(
                    "payload sizeBytes must be a positive safe integer for slot: "
                        + slot
                );
            }
        }
        EnumSet<BimArtifactPayloadSlot> missing = EnumSet.allOf(
            BimArtifactPayloadSlot.class
        );
        missing.removeAll(actual);
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException(
                "manifest payloads are missing required slots: " + missing
            );
        }
        List<BimArtifactPayloadSlot> orderedSlots = payloads.stream()
            .map(Payload::slot)
            .toList();
        if (!orderedSlots.equals(BimArtifactPayloadSlot.requiredSlots())) {
            throw new IllegalArgumentException(
                "manifest payloads must use canonical slot order"
            );
        }
    }

    private static String requireSha256(String fieldName, String value) {
        return requireSha256(fieldName, value, null);
    }

    private static String requireSha256(
        String fieldName,
        String value,
        BimArtifactPayloadSlot slot
    ) {
        Objects.requireNonNull(value, fieldName);
        if (!SHA_256.matcher(value).matches()) {
            throw new IllegalArgumentException(
                fieldName
                    + " must be lowercase SHA-256"
                    + (slot == null ? "" : " for slot: " + slot)
            );
        }
        return value;
    }

    private static String requireText(String fieldName, String value) {
        if (
            value == null
                || !OPAQUE_ASCII_IDENTIFIER.matcher(value).matches()
        ) {
            throw new IllegalArgumentException(
                fieldName + " must be an opaque ASCII identifier"
            );
        }
        return value;
    }

    public record Binding(
        String projectId,
        String modelId,
        String canonicalAssetUuid,
        String fileId,
        String revisionId
    ) {
        public Binding {
            projectId = requireText("projectId", projectId);
            modelId = requireText("modelId", modelId);
            canonicalAssetUuid = requireText(
                "canonicalAssetUuid",
                canonicalAssetUuid
            );
            fileId = requireText("fileId", fileId);
            revisionId = requireText("revisionId", revisionId);
        }
    }

    public record Source(
        String sourceObjectVersionId,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        String storageObjectId,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        String physicalObjectVersionId,
        String checksum,
        long sizeBytes
    ) {
        public Source {
            sourceObjectVersionId = requireText(
                "sourceObjectVersionId",
                sourceObjectVersionId
            );
            if ((storageObjectId == null) != (physicalObjectVersionId == null)) {
                throw new IllegalArgumentException(
                    "storageObjectId and physicalObjectVersionId must both be present or absent"
                );
            }
            if (storageObjectId != null) {
                storageObjectId = requireText(
                    "storageObjectId",
                    storageObjectId
                );
                physicalObjectVersionId = requireText(
                    "physicalObjectVersionId",
                    physicalObjectVersionId
                );
            }
        }

        /** Frozen V2 constructor retained for historical JSON and callers. */
        public Source(
            String sourceObjectVersionId,
            String checksum,
            long sizeBytes
        ) {
            this(sourceObjectVersionId, null, null, checksum, sizeBytes);
        }

        public boolean hasExactPhysicalBinding() {
            return storageObjectId != null && physicalObjectVersionId != null;
        }
    }

    public record Converter(
        String name,
        String version,
        String workerBuildId
    ) {
        public Converter {
            name = requireText("converter.name", name);
            version = requireText("converter.version", version);
            workerBuildId = requireText(
                "converter.workerBuildId",
                workerBuildId
            );
        }
    }

    public record Payload(
        BimArtifactPayloadSlot slot,
        String artifactRef,
        String checksum,
        long sizeBytes,
        String mimeType,
        boolean bindingNeutral
    ) {
    }
}
