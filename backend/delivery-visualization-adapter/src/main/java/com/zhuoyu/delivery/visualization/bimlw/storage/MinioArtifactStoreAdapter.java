package com.zhuoyu.delivery.visualization.bimlw.storage;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.datasteward.storage.StorageService.ObjectWriteResult;
import com.zhuoyu.delivery.datasteward.storage.StorageService.VerifiedBimArtifactObject;
import com.zhuoyu.delivery.datasteward.storage.StorageService.VerifiedBimArtifactV2BatchResult;
import com.zhuoyu.delivery.datasteward.storage.StorageService.VerifiedBimArtifactV2Object;
import com.zhuoyu.delivery.datasteward.storage.StorageService.VerifiedBimArtifactV2PayloadContent;
import com.zhuoyu.delivery.shared.contract.bimlw.BimProfile;
import com.zhuoyu.delivery.visualization.bimlw.application.validation.BimArtifactSemanticValidator;
import com.zhuoyu.delivery.visualization.bimlw.artifact.BimArtifactExpectedSource;
import com.zhuoyu.delivery.visualization.bimlw.artifact.BimArtifactPackageReader;
import com.zhuoyu.delivery.visualization.bimlw.artifact.VerifiedBimArtifactPackage;
import com.zhuoyu.delivery.visualization.bimlw.domain.ArtifactSetPolicy;
import com.zhuoyu.delivery.visualization.bimlw.domain.BimOutputSlot;
import com.zhuoyu.delivery.visualization.bimlw.port.ArtifactStorePort;
import java.io.IOException;
import java.io.InputStream;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

@Component
public final class MinioArtifactStoreAdapter implements ArtifactStorePort {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String MANIFEST_PATH = "manifest.json";
    private static final String JSON_MIME = "application/json";
    private static final String FRAGMENTS_MIME =
        "application/vnd.zhuoyu.bim.fragments";
    private static final String PNG_MIME = "image/png";
    private static final byte[] PNG_SIGNATURE = new byte[] {
        (byte) 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a
    };
    private static final byte[] FRAGMENTS_ZLIB_HEADER = new byte[] {
        0x78, (byte) 0x9c
    };
    private static final long DEFAULT_MAX_JSON_TOKENS = 2_000_000L;
    private static final Pattern SHA_256 = Pattern.compile("[0-9a-f]{64}");
    private static final JsonFactory STRICT_JSON = JsonFactory.builder()
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .streamReadConstraints(StreamReadConstraints.builder()
            .maxNestingDepth(64)
            .maxStringLength(1024 * 1024)
            .maxNumberLength(128)
            .build())
        .build();
    private static final Set<OpenOption> READ_NOFOLLOW = Set.of(
        StandardOpenOption.READ,
        LinkOption.NOFOLLOW_LINKS
    );

    private final StorageService storageService;

    public MinioArtifactStoreAdapter(StorageService storageService) {
        this.storageService = Objects.requireNonNull(
            storageService,
            "storageService"
        );
    }

    @Override
    public StagedArtifactSet storeVerifiedBimView(
        Path packageRoot,
        VerifiedBimArtifactPackage verifiedPackage
    ) {
        Objects.requireNonNull(packageRoot, "packageRoot");
        Objects.requireNonNull(verifiedPackage, "verifiedPackage");
        VerifiedBimArtifactPackage packageSnapshot = reverify(
            packageRoot,
            verifiedPackage
        );
        Path root = realRoot(packageRoot);
        EnumMap<BimOutputSlot, LocalArtifact> localArtifacts =
            localArtifacts(root, packageSnapshot);
        LocalArtifact manifest = localArtifact(
            root,
            MANIFEST_PATH,
            JSON_MIME,
            packageSnapshot.manifest().checksum(),
            packageSnapshot.manifest().sizeBytes(),
            true,
            BimOutputSlot.MANIFEST
        );

        List<VerifiedBimArtifactObject> attemptObjects = new ArrayList<>();
        EnumMap<BimOutputSlot, ArtifactRef> refs =
            new EnumMap<>(BimOutputSlot.class);
        try {
            for (Map.Entry<BimOutputSlot, LocalArtifact> entry
                : localArtifacts.entrySet()) {
                VerifiedBimArtifactObject stored = write(entry.getValue());
                attemptObjects.add(stored);
                requireStoredResult(stored, entry.getValue());
                requireUnchanged(entry.getValue());
                refs.put(entry.getKey(), opaqueRef(stored));
            }
            VerifiedBimArtifactObject storedManifest = write(manifest);
            attemptObjects.add(storedManifest);
            requireStoredResult(storedManifest, manifest);
            requireUnchanged(manifest);
            return new StagedArtifactSetHandle(
                opaqueRef(storedManifest),
                refs,
                attemptObjects
            );
        } catch (RuntimeException failure) {
            compensate(attemptObjects, failure);
            throw failure;
        }
    }

    @Override
    public V2PayloadStageResult storeVerifiedBimViewV2(
        V2BatchHandle batchHandle,
        V2AttemptHandle attemptHandle,
        V2IdempotencyKey idempotencyKey,
        Path packageRoot,
        VerifiedBimArtifactPackage verifiedPackage
    ) {
        Objects.requireNonNull(batchHandle, "batchHandle");
        Objects.requireNonNull(attemptHandle, "attemptHandle");
        Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        Objects.requireNonNull(packageRoot, "packageRoot");
        Objects.requireNonNull(verifiedPackage, "verifiedPackage");
        VerifiedBimArtifactPackage packageSnapshot = reverify(
            packageRoot,
            verifiedPackage
        );
        Path root = realRoot(packageRoot);
        EnumMap<BimOutputSlot, LocalArtifact> localArtifacts =
            localArtifacts(root, packageSnapshot);
        EnumMap<BimOutputSlot, V2StagedArtifact> artifacts =
            new EnumMap<>(BimOutputSlot.class);
        boolean changed = false;
        try {
            for (Map.Entry<BimOutputSlot, LocalArtifact> entry
                : localArtifacts.entrySet()) {
                V2StoredArtifact stored = writeV2(
                    batchHandle,
                    attemptHandle,
                    idempotencyKey,
                    entry.getKey().name(),
                    entry.getValue()
                );
                artifacts.put(entry.getKey(), stored.artifact());
                changed |= stored.changed();
            }
        } catch (RuntimeException failure) {
            try {
                storageService.cleanupVerifiedBimArtifactBatchV2(
                    batchHandle.value(),
                    attemptHandle.value(),
                    idempotencyKey.value()
                );
            } catch (RuntimeException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
        return new V2PayloadStageResult(
            batchHandle,
            attemptHandle,
            idempotencyKey,
            changed,
            artifacts
        );
    }

    private V2StoredArtifact writeV2(
        V2BatchHandle batchHandle,
        V2AttemptHandle attemptHandle,
        V2IdempotencyKey idempotencyKey,
        String slotCode,
        LocalArtifact artifact
    ) {
        try (
            InputStream input = Files.newInputStream(
                artifact.file(),
                READ_NOFOLLOW.toArray(OpenOption[]::new)
            )
        ) {
            VerifiedBimArtifactV2Object stored =
                storageService.stageVerifiedBimArtifactV2(
                    batchHandle.value(),
                    attemptHandle.value(),
                    idempotencyKey.value(),
                    slotCode,
                    artifact.checksum(),
                    artifact.mimeType(),
                    artifact.sizeBytes(),
                    input
            );
            requireUnchanged(artifact);
            return new V2StoredArtifact(
                new V2StagedArtifact(
                    new V2ArtifactHandle(stored.artifactHandle()),
                    stored.checksum(),
                    stored.contentType(),
                    stored.sizeBytes()
                ),
                stored.changed()
            );
        } catch (IOException error) {
            throw new IllegalArgumentException(
                "verified BIM artifact cannot be opened safely",
                error
            );
        }
    }

    private record V2StoredArtifact(
        V2StagedArtifact artifact,
        boolean changed
    ) {
    }

    @Override
    public V2PayloadContent openStagedV2Payload(
        V2PayloadReadCommand command
    ) {
        V2PayloadReadCommand safe = Objects.requireNonNull(
            command,
            "command"
        );
        VerifiedBimArtifactV2PayloadContent stored =
            storageService.openStagedVerifiedBimArtifactV2Payload(
                safe.batchHandle().value(),
                safe.attemptHandle().value(),
                safe.idempotencyKey().value(),
                safe.slot().name(),
                safe.artifactHandle().value(),
                safe.checksum(),
                safe.mimeType(),
                safe.sizeBytes()
            );
        if (
            !safe.checksum().equals(stored.checksum())
                || !safe.mimeType().equals(stored.contentType())
                || safe.sizeBytes() != stored.sizeBytes()
        ) {
            try {
                stored.inputStream().close();
            } catch (IOException ignored) {
                // The authoritative ledger mismatch remains the primary error.
            }
            throw new IllegalArgumentException(
                "BIM-LW V2 staged payload evidence mismatch"
            );
        }
        return new V2PayloadContent(
            stored.inputStream(),
            stored.checksum(),
            stored.contentType(),
            stored.sizeBytes()
        );
    }

    @Override
    public List<V2ResolvedPublicationArtifact> resolveV2Publication(
        V2PublicationResolveCommand command
    ) {
        V2PublicationResolveCommand safe = Objects.requireNonNull(
            command,
            "command"
        );
        List<StorageService.VerifiedBimArtifactV2PublicationEvidence>
            expected = safe.artifacts().stream()
                .map(artifact ->
                    new StorageService
                        .VerifiedBimArtifactV2PublicationEvidence(
                            artifact.slot().name(),
                            artifact.artifactHandle().value(),
                            artifact.checksum(),
                            artifact.mimeType(),
                            artifact.sizeBytes()
                        )
                )
                .toList();
        List<StorageService.ResolvedVerifiedBimArtifactV2PublicationObject>
            stored = List.copyOf(
                storageService.resolveVerifiedBimArtifactPublicationV2(
                    safe.batchHandle().value(),
                    safe.attemptHandle().value(),
                    safe.idempotencyKey().value(),
                    expected
                )
            );
        if (stored.size() != ArtifactStorePort.v2PublicationSlots().size()) {
            throw invalidPublicationResolution();
        }
        HashSet<Long> ids = new HashSet<>();
        HashSet<String> handles = new HashSet<>();
        ArrayList<V2ResolvedPublicationArtifact> resolved =
            new ArrayList<>(ArtifactStorePort.v2PublicationSlots().size());
        for (V2PublicationArtifactEvidence artifact : safe.artifacts()) {
            List<
                StorageService.ResolvedVerifiedBimArtifactV2PublicationObject
            > matches = stored.stream()
                .filter(candidate ->
                    artifact.slot().name().equals(candidate.slotCode())
                )
                .toList();
            if (matches.size() != 1) {
                throw invalidPublicationResolution();
            }
            StorageService.ResolvedVerifiedBimArtifactV2PublicationObject row =
                matches.getFirst();
            if (
                !ids.add(row.storageObjectId())
                || !handles.add(row.artifactHandle())
                || !artifact.artifactHandle().value().equals(
                    row.artifactHandle()
                )
                || !artifact.checksum().equals(row.checksum())
                || !artifact.mimeType().equals(row.contentType())
                || artifact.sizeBytes() != row.sizeBytes()
            ) {
                throw invalidPublicationResolution();
            }
            resolved.add(new V2ResolvedPublicationArtifact(
                artifact.slot(),
                artifact.artifactHandle(),
                row.storageObjectId(),
                row.checksum(),
                row.contentType(),
                row.sizeBytes()
            ));
        }
        return List.copyOf(resolved);
    }

    private static IllegalArgumentException invalidPublicationResolution() {
        return new IllegalArgumentException(
            "BIM-LW V2 publication resolution is invalid"
        );
    }

    @Override
    public V2BatchResult sealVerifiedBimViewV2(
        V2ManifestSealCommand command
    ) {
        V2ManifestSealCommand safe = Objects.requireNonNull(
            command,
            "command"
        );
        byte[] manifestBytes;
        try {
            manifestBytes = JSON.writeValueAsBytes(safe.manifest());
        } catch (IOException failure) {
            throw new IllegalArgumentException(
                "verified V2 manifest cannot be serialized safely"
            );
        }
        String checksum;
        try {
            checksum = sha256(new ByteArrayInputStream(manifestBytes));
        } catch (IOException impossible) {
            throw new IllegalStateException(
                "verified V2 manifest digest cannot be calculated"
            );
        }
        List<String> payloadHandles = safe.manifest().payloads().stream()
            .map(payload -> payload.artifactRef())
            .toList();
        VerifiedBimArtifactV2BatchResult stored =
            storageService.sealVerifiedBimArtifactBatchV2(
                safe.batchHandle().value(),
                safe.attemptHandle().value(),
                safe.idempotencyKey().value(),
                safe.manifest().manifestSchemaVersion(),
                payloadHandles,
                checksum,
                manifestBytes.length,
                new ByteArrayInputStream(manifestBytes)
            );
        return toPortResult(
            new V2BatchCommand(
                safe.batchHandle(),
                safe.attemptHandle(),
                safe.idempotencyKey()
            ),
            stored
        );
    }

    @Override
    public V2BatchResult publishV2(V2BatchCommand command) {
        V2BatchCommand safe = Objects.requireNonNull(command, "command");
        return toPortResult(
            safe,
            storageService.publishVerifiedBimArtifactBatchV2(
                safe.batchHandle().value(),
                safe.attemptHandle().value(),
                safe.idempotencyKey().value()
            )
        );
    }

    @Override
    public V2BatchResult cleanupV2(V2BatchCommand command) {
        V2BatchCommand safe = Objects.requireNonNull(command, "command");
        return toPortResult(
            safe,
            storageService.cleanupVerifiedBimArtifactBatchV2(
                safe.batchHandle().value(),
                safe.attemptHandle().value(),
                safe.idempotencyKey().value()
            )
        );
    }

    @Override
    public V2BatchResult reconcileV2(V2BatchCommand command) {
        V2BatchCommand safe = Objects.requireNonNull(command, "command");
        return toPortResult(
            safe,
            storageService.reconcileVerifiedBimArtifactBatchV2(
                safe.batchHandle().value(),
                safe.attemptHandle().value(),
                safe.idempotencyKey().value()
            )
        );
    }

    private V2BatchResult toPortResult(
        V2BatchCommand command,
        VerifiedBimArtifactV2BatchResult stored
    ) {
        Objects.requireNonNull(stored, "stored");
        V2BatchState state = V2BatchState.valueOf(stored.state().name());
        V2ArtifactBatch artifactBatch = null;
        if (state == V2BatchState.STAGED || state == V2BatchState.COMPLETED) {
            EnumMap<BimOutputSlot, V2StagedArtifact> business =
                new EnumMap<>(BimOutputSlot.class);
            V2StagedArtifact manifest = null;
            for (VerifiedBimArtifactV2Object artifact : stored.artifacts()) {
                V2StagedArtifact evidence = new V2StagedArtifact(
                    new V2ArtifactHandle(artifact.artifactHandle()),
                    artifact.checksum(),
                    artifact.contentType(),
                    artifact.sizeBytes()
                );
                if ("MANIFEST".equals(artifact.slotCode())) {
                    manifest = evidence;
                } else {
                    business.put(
                        BimOutputSlot.valueOf(artifact.slotCode()),
                        evidence
                    );
                }
            }
            artifactBatch = new V2ArtifactBatch(
                command.batchHandle(),
                command.attemptHandle(),
                Objects.requireNonNull(manifest, "manifest"),
                business
            );
        }
        return new V2BatchResult(
            command.batchHandle(),
            command.attemptHandle(),
            state,
            stored.changed(),
            artifactBatch
        );
    }

    private VerifiedBimArtifactPackage reverify(
        Path packageRoot,
        VerifiedBimArtifactPackage claimed
    ) {
        if (
            claimed.profile() != BimProfile.BIM_VIEW
            || !"bim-lw-artifact-set/1".equals(claimed.manifestSchemaVersion())
            || !"CANDIDATE_UNBOUND".equals(claimed.publicationState())
        ) {
            throw new IllegalArgumentException(
                "only a verified BIM_VIEW candidate package can be stored"
            );
        }
        try {
            VerifiedBimArtifactPackage current = new BimArtifactPackageReader()
                .readAndVerify(
                    packageRoot,
                    new BimArtifactExpectedSource(
                        claimed.source().checksum(),
                        claimed.source().sizeBytes()
                    )
                );
            if (!claimed.equals(current)) {
                throw new IllegalArgumentException(
                    "verified BIM artifact package no longer matches its manifest"
                );
            }
            return current;
        } catch (IllegalArgumentException error) {
            throw error;
        } catch (RuntimeException error) {
            throw new IllegalArgumentException(
                "verified BIM artifact package is no longer safe to store",
                error
            );
        }
    }

    private EnumMap<BimOutputSlot, LocalArtifact> localArtifacts(
        Path root,
        VerifiedBimArtifactPackage verifiedPackage
    ) {
        ArtifactSetPolicy.requireReady(
            BimProfile.BIM_VIEW,
            verifiedPackage.artifacts().stream()
                .map(VerifiedBimArtifactPackage.VerifiedArtifact::slot)
                .toList()
        );
        EnumMap<BimOutputSlot, LocalArtifact> result =
            new EnumMap<>(BimOutputSlot.class);
        for (VerifiedBimArtifactPackage.VerifiedArtifact artifact
            : verifiedPackage.artifacts()) {
            if (
                artifact.slot() == BimOutputSlot.MANIFEST
                || result.containsKey(artifact.slot())
            ) {
                throw new IllegalArgumentException(
                    "BIM_VIEW must contain exactly eight business artifacts"
                );
            }
            result.put(
                artifact.slot(),
                localArtifact(
                    root,
                    artifact.relativePath(),
                    artifact.mimeType(),
                    artifact.checksum(),
                    artifact.sizeBytes(),
                    false,
                    artifact.slot()
                )
            );
        }
        return result;
    }

    private LocalArtifact localArtifact(
        Path root,
        String relativePath,
        String mimeType,
        String expectedChecksum,
        Long expectedSize,
        boolean manifest,
        BimOutputSlot slot
    ) {
        Path relative = safeRelativePath(relativePath, manifest);
        Path file = root.resolve(relative);
        FileSnapshot snapshot = snapshot(file);
        requireContentSignature(file, mimeType, jsonTokenLimit(slot));
        if (!snapshot.equals(snapshot(file))) {
            throw new IllegalArgumentException(
                "verified BIM artifact changed during signature validation"
            );
        }
        if (
            expectedSize != null
            && (
                snapshot.sizeBytes() != expectedSize
                || !snapshot.checksum().equals(expectedChecksum)
            )
        ) {
            throw new IllegalArgumentException(
                "verified BIM artifact content changed before storage"
            );
        }
        return new LocalArtifact(
            file,
            mimeType,
            snapshot.checksum(),
            snapshot.sizeBytes(),
            snapshot
        );
    }

    static long jsonTokenLimit(BimOutputSlot slot) {
        return slot == BimOutputSlot.PROPERTIES
            ? BimArtifactSemanticValidator.MAX_PROPERTIES_JSON_TOKENS
            : DEFAULT_MAX_JSON_TOKENS;
    }

    private static void requireContentSignature(
        Path file,
        String mimeType,
        long jsonTokenLimit
    ) {
        try (
            InputStream input = Files.newInputStream(
                file,
                READ_NOFOLLOW.toArray(OpenOption[]::new)
            )
        ) {
            switch (mimeType) {
                case FRAGMENTS_MIME -> requireHeader(
                    input,
                    FRAGMENTS_ZLIB_HEADER
                );
                case PNG_MIME -> requireHeader(input, PNG_SIGNATURE);
                case JSON_MIME -> requireBoundedJson(input, jsonTokenLimit);
                default -> throw new IllegalArgumentException(
                    "verified BIM artifact MIME has no content signature"
                );
            }
        } catch (IllegalArgumentException error) {
            throw error;
        } catch (IOException error) {
            throw new IllegalArgumentException(
                "verified BIM artifact content signature cannot be read",
                error
            );
        }
    }

    private static void requireHeader(InputStream input, byte[] expected)
        throws IOException {
        byte[] actual = input.readNBytes(expected.length);
        if (!java.util.Arrays.equals(expected, actual)) {
            throw new IllegalArgumentException(
                "verified BIM artifact content signature is invalid"
            );
        }
    }

    private static void requireBoundedJson(
        InputStream input,
        long jsonTokenLimit
    )
        throws IOException {
        try (JsonParser parser = STRICT_JSON.createParser(input)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                throw new IllegalArgumentException(
                    "verified BIM artifact content signature is invalid"
                );
            }
            long tokens = 1;
            int depth = 1;
            while (depth > 0) {
                JsonToken token = parser.nextToken();
                if (token == null) {
                    throw new IllegalArgumentException(
                        "verified BIM artifact content signature is invalid"
                    );
                }
                tokens++;
                if (tokens > jsonTokenLimit) {
                    throw new IllegalArgumentException(
                        "verified BIM artifact JSON token limit exceeded"
                    );
                }
                if (
                    token == JsonToken.START_OBJECT
                    || token == JsonToken.START_ARRAY
                ) {
                    depth++;
                } else if (
                    token == JsonToken.END_OBJECT
                    || token == JsonToken.END_ARRAY
                ) {
                    depth--;
                }
            }
            if (parser.nextToken() != null) {
                throw new IllegalArgumentException(
                    "verified BIM artifact content signature is invalid"
                );
            }
        } catch (IllegalArgumentException error) {
            throw error;
        } catch (IOException error) {
            throw new IllegalArgumentException(
                "verified BIM artifact content signature is invalid",
                error
            );
        }
    }

    private VerifiedBimArtifactObject write(LocalArtifact artifact) {
        try (
            InputStream input = Files.newInputStream(
                artifact.file(),
                READ_NOFOLLOW.toArray(OpenOption[]::new)
            )
        ) {
            return storageService.writeVerifiedBimArtifact(
                artifact.checksum(),
                artifact.mimeType(),
                artifact.sizeBytes(),
                input
            );
        } catch (IOException error) {
            throw new IllegalArgumentException(
                "verified BIM artifact cannot be opened safely",
                error
            );
        }
    }

    private void requireStoredResult(
        VerifiedBimArtifactObject staged,
        LocalArtifact expected
    ) {
        ObjectWriteResult stored = staged == null ? null : staged.object();
        if (
            stored == null
            || staged.storageObjectId() < 1
            || !"MINIO".equals(stored.provider())
            || !expected.checksum().equals(stored.checksum())
            || !expected.mimeType().equals(stored.contentType())
            || !Long.valueOf(expected.sizeBytes()).equals(stored.sizeBytes())
            || stored.sourceUriDigest() == null
            || !SHA_256.matcher(stored.sourceUriDigest()).matches()
        ) {
            throw new IllegalStateException(
                "verified BIM artifact storage returned inconsistent evidence"
            );
        }
    }

    private void requireUnchanged(LocalArtifact artifact) {
        FileSnapshot after = snapshot(artifact.file());
        if (!artifact.before().equals(after)) {
            throw new IllegalArgumentException(
                "verified BIM artifact changed while it was being stored"
            );
        }
    }

    private ArtifactRef opaqueRef(VerifiedBimArtifactObject staged) {
        return new ArtifactRef(
            staged.storageObjectId(),
            "bimart_" + staged.object().sourceUriDigest()
        );
    }

    private void compensate(
        List<VerifiedBimArtifactObject> attemptObjects,
        RuntimeException failure
    ) {
        for (int index = attemptObjects.size() - 1; index >= 0; index--) {
            try {
                storageService.removeStagedVerifiedBimArtifactObject(
                    attemptObjects.get(index)
                );
            } catch (RuntimeException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
        }
    }

    private final class StagedArtifactSetHandle
        implements StagedArtifactSet {

        private final ArtifactRef manifestRef;
        private final Map<BimOutputSlot, ArtifactRef> businessArtifacts;
        private final List<VerifiedBimArtifactObject> remaining;
        private boolean cleanupStarted;
        private boolean published;
        private boolean closed;

        private StagedArtifactSetHandle(
            ArtifactRef manifestRef,
            Map<BimOutputSlot, ArtifactRef> businessArtifacts,
            List<VerifiedBimArtifactObject> stagedObjects
        ) {
            this.manifestRef = Objects.requireNonNull(
                manifestRef,
                "manifestRef"
            );
            EnumMap<BimOutputSlot, ArtifactRef> copied =
                new EnumMap<>(BimOutputSlot.class);
            copied.putAll(businessArtifacts);
            if (
                copied.containsKey(BimOutputSlot.MANIFEST)
                || copied.values().stream().anyMatch(Objects::isNull)
            ) {
                throw new IllegalArgumentException(
                    "manifest is out-of-band and artifact refs must be present"
                );
            }
            ArtifactSetPolicy.requireReady(
                BimProfile.BIM_VIEW,
                List.copyOf(copied.keySet())
            );
            this.businessArtifacts = Collections.unmodifiableMap(copied);
            this.remaining = new ArrayList<>(stagedObjects);
            if (this.remaining.size() != 9) {
                throw new IllegalArgumentException(
                    "BIM_VIEW staged handle must own exactly nine objects"
                );
            }
        }

        @Override
        public ArtifactRef manifestRef() {
            return manifestRef;
        }

        @Override
        public Map<BimOutputSlot, ArtifactRef> businessArtifacts() {
            return businessArtifacts;
        }

        @Override
        public synchronized void markPublished() {
            if (closed) {
                throw new IllegalStateException(
                    "staged BIM artifact handle is already closed"
                );
            }
            if (published) {
                return;
            }
            if (cleanupStarted) {
                throw new IllegalStateException(
                    "staged BIM artifact cleanup has already started"
                );
            }
            storageService.markVerifiedBimArtifactsPublished(
                List.copyOf(remaining)
            );
            published = true;
        }

        @Override
        public synchronized boolean published() {
            return published;
        }

        @Override
        public synchronized void close() {
            if (closed || published) {
                return;
            }
            cleanupStarted = true;
            IllegalStateException failure = null;
            for (int index = remaining.size() - 1; index >= 0; index--) {
                VerifiedBimArtifactObject staged = remaining.get(index);
                try {
                    storageService.removeStagedVerifiedBimArtifactObject(
                        staged
                    );
                    remaining.remove(index);
                } catch (RuntimeException cleanupFailure) {
                    if (failure == null) {
                        failure = new IllegalStateException(
                            "staged BIM artifact batch cleanup failed"
                        );
                    }
                    failure.addSuppressed(cleanupFailure);
                }
            }
            if (failure != null) {
                throw failure;
            }
            closed = true;
        }
    }

    private static Path realRoot(Path packageRoot) {
        try {
            BasicFileAttributes attributes = Files.readAttributes(
                packageRoot,
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            if (!attributes.isDirectory() || attributes.isSymbolicLink()) {
                throw new IllegalArgumentException(
                    "verified BIM package root must be a real directory"
                );
            }
            return packageRoot.toRealPath();
        } catch (IOException error) {
            throw new IllegalArgumentException(
                "verified BIM package root cannot be read",
                error
            );
        }
    }

    private static Path safeRelativePath(String value, boolean manifest) {
        if (
            value == null
            || value.isBlank()
            || value.contains("\\")
            || value.contains(":")
        ) {
            throw new IllegalArgumentException(
                "verified BIM artifact path must be a fixed relative path"
            );
        }
        Path relative = Path.of(value);
        if (
            relative.isAbsolute()
            || relative.getNameCount() != 1
            || !relative.normalize().equals(relative)
            || (manifest != MANIFEST_PATH.equals(value))
        ) {
            throw new IllegalArgumentException(
                "verified BIM artifact path must be a safe business artifact"
            );
        }
        return relative;
    }

    private static FileSnapshot snapshot(Path file) {
        StableIdentity before = attributes(file);
        String checksum;
        try (
            InputStream input = Files.newInputStream(
                file,
                READ_NOFOLLOW.toArray(OpenOption[]::new)
            )
        ) {
            checksum = sha256(input);
        } catch (IOException error) {
            throw new IllegalArgumentException(
                "verified BIM artifact cannot be read safely",
                error
            );
        }
        StableIdentity after = attributes(file);
        if (!before.equals(after)) {
            throw new IllegalArgumentException(
                "verified BIM artifact changed during local verification"
            );
        }
        return new FileSnapshot(
            before.fileKey(),
            before.sizeBytes(),
            before.lastModified(),
            checksum
        );
    }

    private static StableIdentity attributes(Path file) {
        try {
            BasicFileAttributes attributes = Files.readAttributes(
                file,
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            if (
                !attributes.isRegularFile()
                || attributes.isSymbolicLink()
                || attributes.fileKey() == null
            ) {
                throw new IllegalArgumentException(
                    "verified BIM artifact must be a stable regular file"
                );
            }
            return new StableIdentity(
                attributes.fileKey(),
                attributes.size(),
                attributes.lastModifiedTime()
            );
        } catch (IOException error) {
            throw new IllegalArgumentException(
                "verified BIM artifact file is unavailable",
                error
            );
        }
    }

    private static String sha256(InputStream input) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
        byte[] buffer = new byte[64 * 1024];
        int read;
        while ((read = input.read(buffer)) != -1) {
            if (read > 0) {
                digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private record LocalArtifact(
        Path file,
        String mimeType,
        String checksum,
        long sizeBytes,
        FileSnapshot before
    ) {
    }

    private record FileSnapshot(
        Object fileKey,
        long sizeBytes,
        FileTime lastModified,
        String checksum
    ) {
    }

    private record StableIdentity(
        Object fileKey,
        long sizeBytes,
        FileTime lastModified
    ) {
    }
}
