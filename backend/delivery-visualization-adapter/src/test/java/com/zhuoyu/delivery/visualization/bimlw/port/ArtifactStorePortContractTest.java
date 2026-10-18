package com.zhuoyu.delivery.visualization.bimlw.port;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.visualization.bimlw.artifact.VerifiedBimArtifactPackage;
import com.zhuoyu.delivery.visualization.bimlw.domain.BimOutputSlot;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ArtifactStorePortContractTest {

    @Test
    void v2FreezesTheExactEightBusinessSlots() {
        assertThat(ArtifactStorePort.V2_CONTRACT_VERSION)
            .isEqualTo("artifact-store-contract/2");
        assertThat(ArtifactStorePort.v2BusinessSlots())
            .containsExactlyInAnyOrderElementsOf(Set.of(
                BimOutputSlot.THUMBNAIL_IMAGE,
                BimOutputSlot.PREVIEW_IMAGE,
                BimOutputSlot.FRAGMENTS_MODEL,
                BimOutputSlot.PROPERTIES,
                BimOutputSlot.RELATIONS,
                BimOutputSlot.COMPONENT_INDEX,
                BimOutputSlot.MODEL_METADATA,
                BimOutputSlot.QUALITY_REPORT
            ));
        assertThat(ArtifactStorePort.v2BusinessSlots()).hasSize(8);
    }

    @Test
    void v2HandlesAreOpaqueAndExposeNoPhysicalCoordinates() {
        ArtifactStorePort.V2BatchHandle batch =
            new ArtifactStorePort.V2BatchHandle(
                "bimbatch_" + "a".repeat(64)
            );
        ArtifactStorePort.V2ArtifactHandle artifact =
            new ArtifactStorePort.V2ArtifactHandle(
                "bimart_" + "b".repeat(64)
            );

        assertThat(batch.value()).startsWith("bimbatch_");
        assertThat(artifact.value()).matches("bimart_[0-9a-f]{64}");
        assertThat(Arrays.stream(batch.getClass().getDeclaredFields())
            .map(Field::getName))
            .containsExactly("value");
        assertThat(Arrays.stream(artifact.getClass().getDeclaredFields())
            .map(Field::getName))
            .containsExactly("value");
        assertThat(Arrays.stream(batch.getClass().getMethods())
            .map(Method::getName))
            .doesNotContain(
                "bucket",
                "objectKey",
                "versionId",
                "internalStorageObjectId"
            );
        assertThatThrownBy(() -> new ArtifactStorePort.V2BatchHandle(
            "bucket/model/version"
        )).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ArtifactStorePort.V2ArtifactHandle(
            "minio://bucket/key"
        )).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void v2BatchContainsEightDistinctBusinessArtifactsAndOneManifest() {
        EnumMap<BimOutputSlot, ArtifactStorePort.V2StagedArtifact> artifacts =
            new EnumMap<>(BimOutputSlot.class);
        int ordinal = 1;
        for (BimOutputSlot slot : ArtifactStorePort.v2BusinessSlots()) {
            artifacts.put(slot, stagedArtifact(slot, ordinal++));
        }
        ArtifactStorePort.V2StagedArtifact manifest = stagedArtifact(
            BimOutputSlot.MANIFEST,
            99
        );
        ArtifactStorePort.V2ArtifactBatch batch =
            new ArtifactStorePort.V2ArtifactBatch(
                batchHandle(1),
                attemptHandle(1),
                manifest,
                artifacts
            );

        assertThat(batch.businessArtifacts()).hasSize(8);
        assertThat(batch.businessArtifacts().keySet())
            .containsExactlyInAnyOrderElementsOf(
                ArtifactStorePort.v2BusinessSlots()
            );
        assertThat(batch.businessArtifacts().values())
            .doesNotContain(manifest.handle())
            .doesNotHaveDuplicates();
        assertThat(batch.manifestEvidence()).isEqualTo(manifest);
        assertThat(batch.businessArtifactEvidence()).hasSize(8);
        assertThat(batch.publicationResolveCommand(idempotencyKey(1)).artifacts())
            .hasSize(9)
            .extracting(
                ArtifactStorePort.V2PublicationArtifactEvidence::artifactHandle
            )
            .containsExactlyInAnyOrderElementsOf(java.util.stream.Stream.concat(
                batch.businessArtifacts().values().stream(),
                java.util.stream.Stream.of(batch.manifest())
            ).toList());
        assertThatThrownBy(() -> batch.businessArtifacts().clear())
            .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> batch.businessArtifactEvidence().clear())
            .isInstanceOf(UnsupportedOperationException.class);

        Map<BimOutputSlot, ArtifactStorePort.V2StagedArtifact> missing =
            new EnumMap<>(artifacts);
        missing.remove(BimOutputSlot.QUALITY_REPORT);
        assertThatThrownBy(() -> new ArtifactStorePort.V2ArtifactBatch(
            batchHandle(2),
            attemptHandle(2),
            manifest,
            missing
        )).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("exactly eight");
    }

    @Test
    void v2BatchIsTraceableByOpaqueBatchAndAttemptHandles() {
        EnumMap<BimOutputSlot, ArtifactStorePort.V2StagedArtifact> artifacts =
            new EnumMap<>(BimOutputSlot.class);
        int ordinal = 1;
        for (BimOutputSlot slot : ArtifactStorePort.v2BusinessSlots()) {
            artifacts.put(slot, stagedArtifact(slot, ordinal++));
        }
        ArtifactStorePort.V2ArtifactBatch batch =
            new ArtifactStorePort.V2ArtifactBatch(
                batchHandle(4),
                attemptHandle(7),
                stagedArtifact(BimOutputSlot.MANIFEST, 99),
                artifacts
            );

        assertThat(batch.batchHandle()).isEqualTo(batchHandle(4));
        assertThat(batch.attemptHandle()).isEqualTo(attemptHandle(7));
        assertThat(batch.attemptHandle().value())
            .matches("bimattempt_[0-9a-f]{64}");
        assertThat(Arrays.stream(
            batch.attemptHandle().getClass().getDeclaredFields()
        ).map(Field::getName)).containsExactly("value");
        assertThatThrownBy(() -> new ArtifactStorePort.V2AttemptHandle(
            "attempt/minio/version"
        )).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void v2LifecycleForbidsPublishAfterCleanupAndCleanupAfterPublish() {
        assertThat(ArtifactStorePort.V2BatchState.values())
            .containsExactly(
                ArtifactStorePort.V2BatchState.WRITE_INTENT,
                ArtifactStorePort.V2BatchState.STAGED,
                ArtifactStorePort.V2BatchState.COMPLETED,
                ArtifactStorePort.V2BatchState.CLEANUP_PENDING,
                ArtifactStorePort.V2BatchState.CLEANED,
                ArtifactStorePort.V2BatchState.OUTCOME_UNKNOWN
            );

        assertThat(allowedOperations(
            ArtifactStorePort.V2BatchState.WRITE_INTENT
        )).containsExactly(
            ArtifactStorePort.V2BatchOperation.CLEANUP,
            ArtifactStorePort.V2BatchOperation.RECONCILE
        );
        assertThat(allowedOperations(ArtifactStorePort.V2BatchState.STAGED))
            .containsExactly(
                ArtifactStorePort.V2BatchOperation.PUBLISH,
                ArtifactStorePort.V2BatchOperation.CLEANUP,
                ArtifactStorePort.V2BatchOperation.RECONCILE
            );
        assertThat(allowedOperations(ArtifactStorePort.V2BatchState.COMPLETED))
            .containsExactly(
                ArtifactStorePort.V2BatchOperation.PUBLISH,
                ArtifactStorePort.V2BatchOperation.RECONCILE
            );
        assertThat(allowedOperations(
            ArtifactStorePort.V2BatchState.CLEANUP_PENDING
        )).containsExactly(
            ArtifactStorePort.V2BatchOperation.CLEANUP,
            ArtifactStorePort.V2BatchOperation.RECONCILE
        );
        assertThat(allowedOperations(ArtifactStorePort.V2BatchState.CLEANED))
            .containsExactly(
                ArtifactStorePort.V2BatchOperation.CLEANUP,
                ArtifactStorePort.V2BatchOperation.RECONCILE
            );
        assertThat(allowedOperations(
            ArtifactStorePort.V2BatchState.OUTCOME_UNKNOWN
        ))
            .containsExactly(ArtifactStorePort.V2BatchOperation.RECONCILE);
    }

    @Test
    void v2MutationsRequireAnOpaqueIdempotencyKeyBoundToOneBatch() {
        ArtifactStorePort.V2IdempotencyKey key =
            new ArtifactStorePort.V2IdempotencyKey(
                "bimcmd_" + "c".repeat(64)
            );
        ArtifactStorePort.V2BatchCommand command =
            new ArtifactStorePort.V2BatchCommand(
                batchHandle(3),
                attemptHandle(3),
                key
            );

        assertThat(command.batchHandle()).isEqualTo(batchHandle(3));
        assertThat(command.attemptHandle()).isEqualTo(attemptHandle(3));
        assertThat(command.idempotencyKey()).isEqualTo(key);
        assertThat(Arrays.stream(key.getClass().getDeclaredFields())
            .map(Field::getName))
            .containsExactly("value");
        assertThatThrownBy(() -> new ArtifactStorePort.V2IdempotencyKey(
            "retry-without-stable-token"
        )).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ArtifactStorePort.V2BatchCommand(
            null,
            attemptHandle(3),
            key
        )).isInstanceOf(NullPointerException.class);
    }

    @Test
    void v2AddsBatchAtomicOperationsWithoutBreakingLegacyImplementations()
        throws Exception {
        Method legacyStore = ArtifactStorePort.class.getMethod(
            "storeVerifiedBimView",
            Path.class,
            VerifiedBimArtifactPackage.class
        );
        Method v2Store = ArtifactStorePort.class.getMethod(
            "storeVerifiedBimViewV2",
            ArtifactStorePort.V2BatchHandle.class,
            ArtifactStorePort.V2AttemptHandle.class,
            ArtifactStorePort.V2IdempotencyKey.class,
            Path.class,
            VerifiedBimArtifactPackage.class
        );

        assertThat(legacyStore.isDefault()).isFalse();
        assertThat(v2Store.isDefault()).isTrue();
        assertThat(v2Store.getReturnType())
            .isEqualTo(ArtifactStorePort.V2PayloadStageResult.class);
        Method v2Seal = ArtifactStorePort.class.getMethod(
            "sealVerifiedBimViewV2",
            ArtifactStorePort.V2ManifestSealCommand.class
        );
        assertThat(v2Seal.isDefault()).isTrue();
        assertThat(v2Seal.getReturnType())
            .isEqualTo(ArtifactStorePort.V2BatchResult.class);
        for (String operation : Set.of(
            "publishV2",
            "cleanupV2",
            "reconcileV2"
        )) {
            Method method = ArtifactStorePort.class.getMethod(
                operation,
                ArtifactStorePort.V2BatchCommand.class
            );
            assertThat(method.isDefault()).isTrue();
            assertThat(method.getReturnType())
                .isEqualTo(ArtifactStorePort.V2BatchResult.class);
            assertThat(method.getParameterTypes())
                .containsExactly(ArtifactStorePort.V2BatchCommand.class);
        }

        ArtifactStorePort legacyImplementation = (root, verified) -> null;
        assertThatThrownBy(() -> legacyImplementation.publishV2(
            new ArtifactStorePort.V2BatchCommand(
                batchHandle(8),
                attemptHandle(8),
                new ArtifactStorePort.V2IdempotencyKey(
                    "bimcmd_" + "d".repeat(64)
                )
            )
        )).isInstanceOf(UnsupportedOperationException.class)
            .hasMessageContaining("CONTRACT-V2");
    }

    @Test
    void v2StagedPayloadReadContractCarriesOnlyExactOpaqueEvidence()
        throws Exception {
        Method read = ArtifactStorePort.class.getMethod(
            "openStagedV2Payload",
            ArtifactStorePort.V2PayloadReadCommand.class
        );

        assertThat(read.isDefault()).isTrue();
        assertThat(read.getReturnType())
            .isEqualTo(ArtifactStorePort.V2PayloadContent.class);
        assertThat(Arrays.stream(
            ArtifactStorePort.V2PayloadReadCommand.class.getDeclaredFields()
        ).map(Field::getName))
            .containsExactly(
                "batchHandle",
                "attemptHandle",
                "idempotencyKey",
                "slot",
                "artifactHandle",
                "checksum",
                "mimeType",
                "sizeBytes"
            )
            .doesNotContain(
                "bucket",
                "objectKey",
                "versionId",
                "storageObjectId"
            );
        assertThat(Arrays.stream(
            ArtifactStorePort.V2PayloadContent.class.getDeclaredFields()
        ).map(Field::getName))
            .containsExactly(
                "inputStream",
                "checksum",
                "mimeType",
                "sizeBytes"
            )
            .doesNotContain(
                "bucket",
                "objectKey",
                "versionId",
                "storageObjectId"
            );
        ArtifactStorePort.V2PayloadContent content =
            new ArtifactStorePort.V2PayloadContent(
                new java.io.ByteArrayInputStream(new byte[] { 1 }),
                "a".repeat(64),
                "application/json",
                1
            );
        assertThat(content.toString())
            .doesNotContain(
                "bucket",
                "objectKey",
                "versionId",
                "storageObjectId",
                "InputStream"
            );
    }

    @Test
    void v2SealRejectsPayloadStageFromAnotherBatchOrAttempt() {
        ArtifactStorePort.V2PayloadStageResult staged = payloadStage(21);

        assertThatThrownBy(() ->
            new ArtifactStorePort.V2ManifestSealCommand(
                batchHandle(22),
                staged.attemptHandle(),
                staged.idempotencyKey(),
                staged,
                null,
                null
            )
        ).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("identity");
        assertThatThrownBy(() ->
            new ArtifactStorePort.V2ManifestSealCommand(
                staged.batchHandle(),
                attemptHandle(22),
                staged.idempotencyKey(),
                staged,
                null,
                null
            )
        ).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("identity");
    }

    @Test
    void v2ResolvesExactObjectVersionsOnlyInsideTheAdapter() {
        assertThat(ArtifactStorePort.V2_ARTIFACT_BINDING)
            .isEqualTo("authoritative-ledger/exact-object-version");
        assertThat(ArtifactStorePort.V2_BATCH_ATTEMPT_BINDING)
            .isEqualTo("authoritative-ledger/immutable-one-to-one");
        assertThat(Arrays.stream(
            ArtifactStorePort.V2BatchCommand.class.getDeclaredFields()
        ).map(Field::getName))
            .containsExactly(
                "batchHandle",
                "attemptHandle",
                "idempotencyKey"
            )
            .doesNotContain(
                "artifactHandle",
                "bucket",
                "objectKey",
                "versionId",
                "storageObjectId"
            );
        for (String operation : Set.of(
            "publishV2",
            "cleanupV2",
            "reconcileV2"
        )) {
            Method method = Arrays.stream(ArtifactStorePort.class.getMethods())
                .filter(candidate -> candidate.getName().equals(operation))
                .findFirst()
                .orElseThrow();
            assertThat(method.getParameterTypes())
                .containsExactly(ArtifactStorePort.V2BatchCommand.class)
                .doesNotContain(
                    ArtifactStorePort.V2ArtifactHandle.class,
                    ArtifactStorePort.ArtifactRef.class,
                    String.class,
                    long.class,
                    Long.class
                );
        }
    }

    @Test
    void v2ResultDistinguishesMutationFromIdempotentReplay() {
        ArtifactStorePort.V2BatchResult firstCleanup =
            new ArtifactStorePort.V2BatchResult(
                batchHandle(10),
                attemptHandle(10),
                ArtifactStorePort.V2BatchState.CLEANUP_PENDING,
                true,
                null
            );
        ArtifactStorePort.V2BatchResult repeatedCleanup =
            new ArtifactStorePort.V2BatchResult(
                batchHandle(10),
                attemptHandle(10),
                ArtifactStorePort.V2BatchState.CLEANED,
                false,
                null
            );

        assertThat(firstCleanup.changed()).isTrue();
        assertThat(firstCleanup.idempotentReplay()).isFalse();
        assertThat(repeatedCleanup.changed()).isFalse();
        assertThat(repeatedCleanup.idempotentReplay()).isTrue();
    }

    @Test
    void v2PublicationResolverBindsExactNineObjectEvidenceWithoutCoordinates()
        throws Exception {
        Method resolver = ArtifactStorePort.class.getMethod(
            "resolveV2Publication",
            ArtifactStorePort.V2PublicationResolveCommand.class
        );
        ArtifactStorePort.V2PublicationResolveCommand command =
            publicationResolveCommand(61);

        assertThat(resolver.isDefault()).isTrue();
        assertThat(resolver.getReturnType()).isEqualTo(List.class);
        assertThat(command.artifacts())
            .hasSize(9)
            .extracting(ArtifactStorePort.V2PublicationArtifactEvidence::slot)
            .containsExactlyInAnyOrderElementsOf(publicationSlots());
        assertThat(command.artifacts())
            .extracting(
                ArtifactStorePort.V2PublicationArtifactEvidence::artifactHandle
            )
            .doesNotHaveDuplicates();
        assertThat(Arrays.stream(
            ArtifactStorePort.V2PublicationResolveCommand.class
                .getDeclaredFields()
        ).map(Field::getName)).containsExactly(
            "batchHandle",
            "attemptHandle",
            "idempotencyKey",
            "artifacts"
        );
        assertThat(Arrays.stream(
            ArtifactStorePort.V2ResolvedPublicationArtifact.class
                .getDeclaredFields()
        ).map(Field::getName))
            .containsExactly(
                "slot",
                "artifactHandle",
                "internalStorageObjectId",
                "checksum",
                "mimeType",
                "sizeBytes"
            )
            .doesNotContain("bucket", "objectKey", "versionId");
        ArtifactStorePort.V2ResolvedPublicationArtifact resolved =
            new ArtifactStorePort.V2ResolvedPublicationArtifact(
                BimOutputSlot.MANIFEST,
                artifactHandle(97),
                987_654_321L,
                "a".repeat(64),
                "application/json",
                19
            );
        assertThat(resolved.toString()).doesNotContain(
            "internalStorageObjectId",
            "987654321",
            "bucket",
            "objectKey",
            "versionId"
        );

        List<ArtifactStorePort.V2PublicationArtifactEvidence> missing =
            command.artifacts().stream()
                .filter(artifact ->
                    artifact.slot() != BimOutputSlot.MANIFEST
                )
                .toList();
        assertThatThrownBy(() ->
            new ArtifactStorePort.V2PublicationResolveCommand(
                command.batchHandle(),
                command.attemptHandle(),
                command.idempotencyKey(),
                missing
            )
        ).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("exact 8+1");
    }

    private static ArtifactStorePort.V2BatchHandle batchHandle(int value) {
        return new ArtifactStorePort.V2BatchHandle(
            "bimbatch_" + "%064x".formatted(value)
        );
    }

    private static ArtifactStorePort.V2PublicationResolveCommand
        publicationResolveCommand(int value) {
        int artifact = 1;
        java.util.ArrayList<
            ArtifactStorePort.V2PublicationArtifactEvidence
        > evidence = new java.util.ArrayList<>();
        for (BimOutputSlot slot : publicationSlots()) {
            String mimeType = slot == BimOutputSlot.MANIFEST
                ? "application/json"
                : com.zhuoyu.delivery.shared.contract.bimlw
                    .BimArtifactPayloadSlot.valueOf(slot.name())
                    .defaultMimeType();
            evidence.add(
                new ArtifactStorePort.V2PublicationArtifactEvidence(
                    slot,
                    artifactHandle(artifact),
                    "%064x".formatted(artifact + 100),
                    mimeType,
                    artifact
                )
            );
            artifact++;
        }
        return new ArtifactStorePort.V2PublicationResolveCommand(
            batchHandle(value),
            attemptHandle(value),
            new ArtifactStorePort.V2IdempotencyKey(
                "bimcmd_" + "%064x".formatted(value)
            ),
            evidence
        );
    }

    private static Set<BimOutputSlot> publicationSlots() {
        java.util.HashSet<BimOutputSlot> slots = new java.util.HashSet<>(
            ArtifactStorePort.v2BusinessSlots()
        );
        slots.add(BimOutputSlot.MANIFEST);
        return Set.copyOf(slots);
    }

    private static ArtifactStorePort.V2PayloadStageResult payloadStage(
        int value
    ) {
        EnumMap<BimOutputSlot, ArtifactStorePort.V2StagedArtifact> artifacts =
            new EnumMap<>(BimOutputSlot.class);
        int artifact = 1;
        for (BimOutputSlot slot : ArtifactStorePort.v2BusinessSlots()) {
            com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactPayloadSlot
                payloadSlot = com.zhuoyu.delivery.shared.contract.bimlw
                    .BimArtifactPayloadSlot.valueOf(slot.name());
            artifacts.put(slot, new ArtifactStorePort.V2StagedArtifact(
                artifactHandle(artifact++),
                "%064x".formatted(artifact),
                payloadSlot.defaultMimeType(),
                artifact
            ));
        }
        return new ArtifactStorePort.V2PayloadStageResult(
            batchHandle(value),
            attemptHandle(value),
            new ArtifactStorePort.V2IdempotencyKey(
                "bimcmd_" + "%064x".formatted(value)
            ),
            true,
            artifacts
        );
    }

    private static ArtifactStorePort.V2ArtifactHandle artifactHandle(
        int value
    ) {
        return new ArtifactStorePort.V2ArtifactHandle(
            "bimart_" + "%064x".formatted(value)
        );
    }

    private static ArtifactStorePort.V2AttemptHandle attemptHandle(int value) {
        return new ArtifactStorePort.V2AttemptHandle(
            "bimattempt_" + "%064x".formatted(value)
        );
    }

    private static ArtifactStorePort.V2IdempotencyKey idempotencyKey(int value) {
        return new ArtifactStorePort.V2IdempotencyKey(
            "bimcmd_" + "%064x".formatted(value)
        );
    }

    private static ArtifactStorePort.V2StagedArtifact stagedArtifact(
        BimOutputSlot slot,
        int value
    ) {
        String mimeType = slot == BimOutputSlot.MANIFEST
            ? "application/json"
            : com.zhuoyu.delivery.shared.contract.bimlw
                .BimArtifactPayloadSlot.valueOf(slot.name())
                .defaultMimeType();
        return new ArtifactStorePort.V2StagedArtifact(
            artifactHandle(value),
            "%064x".formatted(value + 100),
            mimeType,
            value
        );
    }

    private static ArtifactStorePort.V2BatchOperation[] allowedOperations(
        ArtifactStorePort.V2BatchState state
    ) {
        return Arrays.stream(ArtifactStorePort.V2BatchOperation.values())
            .filter(state::allows)
            .toArray(ArtifactStorePort.V2BatchOperation[]::new);
    }
}
