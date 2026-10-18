package com.zhuoyu.delivery.visualization.bimlw.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.datasteward.storage.StorageService.ObjectWriteResult;
import com.zhuoyu.delivery.datasteward.storage.StorageService.VerifiedBimArtifactObject;
import com.zhuoyu.delivery.datasteward.storage.StorageService.VerifiedBimArtifactV2Object;
import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactDigestV3;
import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactPayloadSlot;
import com.zhuoyu.delivery.shared.contract.bimlw.BimProfile;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.visualization.bimlw.artifact.VerifiedBimArtifactPackage;
import com.zhuoyu.delivery.visualization.bimlw.domain.BimOutputSlot;
import com.zhuoyu.delivery.visualization.bimlw.port.ArtifactStorePort;
import com.zhuoyu.delivery.visualization.bimlw.port.V2ManifestSealCommandTestFactory;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

class MinioArtifactStoreAdapterTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String SOURCE_CHECKSUM = "b".repeat(64);
    private static final long SOURCE_SIZE = 123L;

    @Test
    void v2StagesExactlyEightBusinessPayloadsWithoutTheV1CandidateManifest(
        @TempDir Path packageRoot
    ) throws Exception {
        VerifiedBimArtifactPackage verified = writePackage(packageRoot);
        StorageService storage = mock(StorageService.class);
        when(storage.stageVerifiedBimArtifactV2(
            anyString(),
            anyString(),
            anyString(),
            anyString(),
            anyString(),
            anyString(),
            anyLong(),
            any(InputStream.class)
        )).thenAnswer(invocation -> new VerifiedBimArtifactV2Object(
            invocation.getArgument(3),
            "bimart_" + sha256(
                invocation.<String>getArgument(3)
                    .getBytes(StandardCharsets.UTF_8)
            ),
            invocation.getArgument(4),
            invocation.getArgument(5),
            invocation.getArgument(6),
            true
        ));
        ArtifactStorePort.V2BatchHandle batch = batchHandle(1);
        ArtifactStorePort.V2AttemptHandle attempt = attemptHandle(1);
        ArtifactStorePort.V2IdempotencyKey key = idempotencyKey(1);

        ArtifactStorePort.V2PayloadStageResult result =
            new MinioArtifactStoreAdapter(storage).storeVerifiedBimViewV2(
                batch,
                attempt,
                key,
                packageRoot,
                verified
            );

        verify(storage, times(8)).stageVerifiedBimArtifactV2(
            anyString(),
            anyString(),
            anyString(),
            anyString(),
            anyString(),
            anyString(),
            anyLong(),
            any(InputStream.class)
        );
        assertThat(result.businessArtifacts()).hasSize(8);
        assertThat(result.businessArtifacts().values())
            .extracting(ArtifactStorePort.V2StagedArtifact::handle)
            .doesNotHaveDuplicates();
        verify(storage, never()).stageVerifiedBimArtifactV2(
            anyString(), anyString(), anyString(),
            org.mockito.ArgumentMatchers.eq("MANIFEST"),
            anyString(), anyString(), anyLong(), any(InputStream.class)
        );
    }

    @Test
    void v2PartialStageFailureRequestsWholeBatchCleanup(
        @TempDir Path packageRoot
    ) throws Exception {
        VerifiedBimArtifactPackage verified = writePackage(packageRoot);
        StorageService storage = mock(StorageService.class);
        when(storage.stageVerifiedBimArtifactV2(
            anyString(), anyString(), anyString(), anyString(), anyString(),
            anyString(), anyLong(), any(InputStream.class)
        )).thenAnswer(invocation -> new VerifiedBimArtifactV2Object(
            invocation.getArgument(3),
            "bimart_" + sha256(
                invocation.<String>getArgument(3)
                    .getBytes(StandardCharsets.UTF_8)
            ),
            invocation.getArgument(4),
            invocation.getArgument(5),
            invocation.getArgument(6),
            true
        )).thenThrow(new BusinessException(
            "BIM_ARTIFACT_TEST_FAILURE",
            "测试中断。",
            org.springframework.http.HttpStatus.PRECONDITION_FAILED
        ));
        ArtifactStorePort.V2BatchHandle batch = batchHandle(2);
        ArtifactStorePort.V2AttemptHandle attempt = attemptHandle(2);
        ArtifactStorePort.V2IdempotencyKey key = idempotencyKey(2);

        assertThatThrownBy(() ->
            new MinioArtifactStoreAdapter(storage).storeVerifiedBimViewV2(
                batch,
                attempt,
                key,
                packageRoot,
                verified
            )
        ).isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("BIM_ARTIFACT_TEST_FAILURE");

        verify(storage).cleanupVerifiedBimArtifactBatchV2(
            batch.value(),
            attempt.value(),
            key.value()
        );
    }

    @Test
    void v2SealWritesOnlyTheBoundManifestAndMapsAnExactReplay()
        throws Exception {
        StorageService storage = mock(StorageService.class);
        ArtifactStorePort.V2PayloadStageResult staged = v2PayloadStage(5);
        BimArtifactManifestV2 manifest = v2Manifest(staged);
        byte[] expectedManifest = JSON.writeValueAsBytes(manifest);
        String expectedManifestChecksum = sha256(expectedManifest);
        when(storage.sealVerifiedBimArtifactBatchV2(
            eq(staged.batchHandle().value()),
            eq(staged.attemptHandle().value()),
            eq(staged.idempotencyKey().value()),
            eq(BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION),
            eq(manifest.payloads().stream()
                .map(BimArtifactManifestV2.Payload::artifactRef)
                .toList()),
            anyString(),
            anyLong(),
            any(InputStream.class)
        )).thenReturn(v2StorageResult(
            StorageService.VerifiedBimArtifactV2BatchState.STAGED,
            false,
            expectedManifestChecksum,
            expectedManifest.length
        ));
        MinioArtifactStoreAdapter adapter =
            new MinioArtifactStoreAdapter(storage);

        ArtifactStorePort.V2BatchResult result =
            adapter.sealVerifiedBimViewV2(
                V2ManifestSealCommandTestFactory.create(staged, manifest)
            );

        ArgumentCaptor<String> checksum =
            ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Long> size = ArgumentCaptor.forClass(Long.class);
        ArgumentCaptor<InputStream> content =
            ArgumentCaptor.forClass(InputStream.class);
        verify(storage).sealVerifiedBimArtifactBatchV2(
            eq(staged.batchHandle().value()),
            eq(staged.attemptHandle().value()),
            eq(staged.idempotencyKey().value()),
            eq(BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION),
            eq(manifest.payloads().stream()
                .map(BimArtifactManifestV2.Payload::artifactRef)
                .toList()),
            checksum.capture(),
            size.capture(),
            content.capture()
        );
        byte[] serialized = content.getValue().readAllBytes();
        assertThat(checksum.getValue()).isEqualTo(sha256(serialized));
        assertThat(size.getValue()).isEqualTo(serialized.length);
        assertThat(JSON.readValue(serialized, BimArtifactManifestV2.class))
            .isEqualTo(manifest);
        assertThat(result.state())
            .isEqualTo(ArtifactStorePort.V2BatchState.STAGED);
        assertThat(result.idempotentReplay()).isTrue();
        assertThat(result.artifactBatch().manifestEvidence()).satisfies(evidence -> {
            assertThat(evidence.checksum()).isEqualTo(checksum.getValue());
            assertThat(evidence.mimeType()).isEqualTo("application/json");
            assertThat(evidence.sizeBytes()).isEqualTo(size.getValue());
        });
        assertThat(result.artifactBatch()
            .publicationResolveCommand(staged.idempotencyKey())
            .artifacts()).hasSize(9);
        verify(storage, never()).stageVerifiedBimArtifactV2(
            anyString(), anyString(), anyString(), anyString(), anyString(),
            anyString(), anyLong(), any(InputStream.class)
        );
    }

    @Test
    void v2PublishDelegatesOpaqueIdentityAndMapsExactEightPlusOneBatch() {
        StorageService storage = mock(StorageService.class);
        ArtifactStorePort.V2BatchHandle batch = batchHandle(3);
        ArtifactStorePort.V2AttemptHandle attempt = attemptHandle(3);
        ArtifactStorePort.V2IdempotencyKey key = idempotencyKey(3);
        when(storage.publishVerifiedBimArtifactBatchV2(
            batch.value(),
            attempt.value(),
            key.value()
        )).thenReturn(v2StorageResult(
            StorageService.VerifiedBimArtifactV2BatchState.COMPLETED,
            true
        ));

        ArtifactStorePort.V2BatchResult result =
            new MinioArtifactStoreAdapter(storage).publishV2(
                new ArtifactStorePort.V2BatchCommand(batch, attempt, key)
            );

        assertThat(result.state())
            .isEqualTo(ArtifactStorePort.V2BatchState.COMPLETED);
        assertThat(result.changed()).isTrue();
        assertThat(result.artifactBatch().businessArtifacts()).hasSize(8);
        assertThat(result.artifactBatch().businessArtifactEvidence()).hasSize(8);
        assertThat(result.artifactBatch().manifest())
            .isNotIn(result.artifactBatch().businessArtifacts().values());
    }

    @Test
    void v2CleanupAndReconcileDelegateWithoutStorageCoordinates() {
        StorageService storage = mock(StorageService.class);
        ArtifactStorePort.V2BatchHandle batch = batchHandle(4);
        ArtifactStorePort.V2AttemptHandle attempt = attemptHandle(4);
        ArtifactStorePort.V2IdempotencyKey key = idempotencyKey(4);
        ArtifactStorePort.V2BatchCommand command =
            new ArtifactStorePort.V2BatchCommand(batch, attempt, key);
        when(storage.cleanupVerifiedBimArtifactBatchV2(
            batch.value(), attempt.value(), key.value()
        )).thenReturn(new StorageService.VerifiedBimArtifactV2BatchResult(
            StorageService.VerifiedBimArtifactV2BatchState.CLEANED,
            true,
            List.of()
        ));
        when(storage.reconcileVerifiedBimArtifactBatchV2(
            batch.value(), attempt.value(), key.value()
        )).thenReturn(v2StorageResult(
            StorageService.VerifiedBimArtifactV2BatchState.STAGED,
            false
        ));
        MinioArtifactStoreAdapter adapter =
            new MinioArtifactStoreAdapter(storage);

        ArtifactStorePort.V2BatchResult cleaned = adapter.cleanupV2(command);
        ArtifactStorePort.V2BatchResult reconciled = adapter.reconcileV2(
            command
        );

        assertThat(cleaned.state())
            .isEqualTo(ArtifactStorePort.V2BatchState.CLEANED);
        assertThat(cleaned.artifactBatch()).isNull();
        assertThat(reconciled.state())
            .isEqualTo(ArtifactStorePort.V2BatchState.STAGED);
        assertThat(reconciled.idempotentReplay()).isTrue();
        assertThat(reconciled.artifactBatch().businessArtifacts()).hasSize(8);
    }

    @Test
    void v2StagedPayloadReaderDelegatesTheCompleteOpaqueIdentity()
        throws Exception {
        StorageService storage = mock(StorageService.class);
        ArtifactStorePort.V2PayloadStageResult staged = v2PayloadStage(41);
        BimOutputSlot slot = BimOutputSlot.PROPERTIES;
        ArtifactStorePort.V2StagedArtifact artifact =
            staged.businessArtifacts().get(slot);
        byte[] body = "staged-properties".getBytes(StandardCharsets.UTF_8);
        when(storage.openStagedVerifiedBimArtifactV2Payload(
            staged.batchHandle().value(),
            staged.attemptHandle().value(),
            staged.idempotencyKey().value(),
            slot.name(),
            artifact.handle().value(),
            artifact.checksum(),
            artifact.mimeType(),
            artifact.sizeBytes()
        )).thenReturn(
            new StorageService.VerifiedBimArtifactV2PayloadContent(
                new java.io.ByteArrayInputStream(body),
                artifact.checksum(),
                artifact.mimeType(),
                artifact.sizeBytes()
            )
        );
        ArtifactStorePort.V2PayloadReadCommand command =
            new ArtifactStorePort.V2PayloadReadCommand(
                staged.batchHandle(),
                staged.attemptHandle(),
                staged.idempotencyKey(),
                slot,
                artifact.handle(),
                artifact.checksum(),
                artifact.mimeType(),
                artifact.sizeBytes()
            );

        ArtifactStorePort.V2PayloadContent content =
            new MinioArtifactStoreAdapter(storage)
                .openStagedV2Payload(command);

        try (InputStream input = content.inputStream()) {
            assertThat(input.readAllBytes()).isEqualTo(body);
        }
        assertThat(content.checksum()).isEqualTo(artifact.checksum());
        assertThat(content.mimeType()).isEqualTo(artifact.mimeType());
        assertThat(content.sizeBytes()).isEqualTo(artifact.sizeBytes());
        verify(storage).openStagedVerifiedBimArtifactV2Payload(
            staged.batchHandle().value(),
            staged.attemptHandle().value(),
            staged.idempotencyKey().value(),
            slot.name(),
            artifact.handle().value(),
            artifact.checksum(),
            artifact.mimeType(),
            artifact.sizeBytes()
        );
    }

    @Test
    void v2PublicationResolverMapsExactNineEvidenceAndNoCoordinates() {
        StorageService storage = mock(StorageService.class);
        ArtifactStorePort.V2PublicationResolveCommand command =
            v2PublicationResolveCommand(42);
        List<StorageService.ResolvedVerifiedBimArtifactV2PublicationObject>
            storageObjects = new ArrayList<>();
        for (int index = 0; index < command.artifacts().size(); index++) {
            var artifact = command.artifacts().get(index);
            storageObjects.add(
                new StorageService
                    .ResolvedVerifiedBimArtifactV2PublicationObject(
                        artifact.slot().name(),
                        artifact.artifactHandle().value(),
                        20_001L + index,
                        artifact.checksum(),
                        artifact.mimeType(),
                        artifact.sizeBytes()
                    )
            );
        }
        when(storage.resolveVerifiedBimArtifactPublicationV2(
            eq(command.batchHandle().value()),
            eq(command.attemptHandle().value()),
            eq(command.idempotencyKey().value()),
            any(List.class)
        )).thenReturn(storageObjects);

        List<ArtifactStorePort.V2ResolvedPublicationArtifact> resolved =
            new MinioArtifactStoreAdapter(storage)
                .resolveV2Publication(command);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<
            StorageService.VerifiedBimArtifactV2PublicationEvidence
        >> evidence = ArgumentCaptor.forClass(List.class);
        verify(storage).resolveVerifiedBimArtifactPublicationV2(
            eq(command.batchHandle().value()),
            eq(command.attemptHandle().value()),
            eq(command.idempotencyKey().value()),
            evidence.capture()
        );
        assertThat(evidence.getValue()).hasSize(9);
        assertThat(evidence.getValue())
            .extracting(
                StorageService.VerifiedBimArtifactV2PublicationEvidence
                    ::slotCode
            )
            .containsExactlyElementsOf(
                ArtifactStorePort.v2PublicationSlots().stream()
                    .map(Enum::name)
                    .toList()
            );
        assertThat(resolved).hasSize(9);
        assertThat(resolved)
            .extracting(
                ArtifactStorePort.V2ResolvedPublicationArtifact::slot
            )
            .containsExactlyElementsOf(ArtifactStorePort.v2PublicationSlots());
        for (int index = 0; index < resolved.size(); index++) {
            var mapped = resolved.get(index);
            var expected = command.artifacts().get(index);
            assertThat(mapped.artifactHandle())
                .isEqualTo(expected.artifactHandle());
            assertThat(mapped.internalStorageObjectId())
                .isEqualTo(20_001L + index);
            assertThat(mapped.checksum()).isEqualTo(expected.checksum());
            assertThat(mapped.mimeType()).isEqualTo(expected.mimeType());
            assertThat(mapped.sizeBytes()).isEqualTo(expected.sizeBytes());
        }
        assertThatThrownBy(resolved::clear)
            .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void storesEightBusinessSlotsAndOneOutOfBandManifest(
        @TempDir Path packageRoot
    ) throws Exception {
        VerifiedBimArtifactPackage verified = writePackage(packageRoot);
        StorageService storage = mock(StorageService.class);
        AtomicInteger sequence = new AtomicInteger();
        when(storage.writeVerifiedBimArtifact(
            anyString(),
            anyString(),
            anyLong(),
            any(InputStream.class)
        )).thenAnswer(invocation -> {
            try (InputStream input = invocation.getArgument(3)) {
                input.transferTo(java.io.OutputStream.nullOutputStream());
            }
            int index = sequence.incrementAndGet();
            return writeResult(index, invocation.getArgument(0),
                invocation.getArgument(1), invocation.getArgument(2));
        });

        ArtifactStorePort.StagedArtifactSet stored =
            new MinioArtifactStoreAdapter(storage).storeVerifiedBimView(
                packageRoot,
                verified
            );

        verify(storage, times(9)).writeVerifiedBimArtifact(
            anyString(),
            anyString(),
            anyLong(),
            any(InputStream.class)
        );
        verify(storage, never()).removeStagedVerifiedBimArtifactObject(any());
        assertThat(stored.businessArtifacts())
            .hasSize(8)
            .doesNotContainKey(BimOutputSlot.MANIFEST);
        assertThat(stored.manifestRef().value()).matches("bimart_[0-9a-f]{64}");
        assertThat(stored.manifestRef().internalStorageObjectId())
            .isEqualTo(9L);
        assertThat(stored.businessArtifacts().values())
            .allSatisfy(ref ->
                assertThat(ref.value()).matches("bimart_[0-9a-f]{64}")
            );
        assertThat(stored.manifestRef().toString())
            .doesNotContain("isolated", "bim-lw/isolation", "MINIO");
        stored.markPublished();
        assertThat(stored.published()).isTrue();
        verify(storage).markVerifiedBimArtifactsPublished(any());
        stored.close();
        verify(storage, never()).removeStagedVerifiedBimArtifactObject(any());
    }

    @Test
    void compensatesOnlyObjectsCreatedByThisAttempt(
        @TempDir Path packageRoot
    ) throws Exception {
        VerifiedBimArtifactPackage verified = writePackage(packageRoot);
        StorageService storage = mock(StorageService.class);
        List<VerifiedBimArtifactObject> created = new ArrayList<>();
        AtomicInteger sequence = new AtomicInteger();
        when(storage.writeVerifiedBimArtifact(
            anyString(),
            anyString(),
            anyLong(),
            any(InputStream.class)
        )).thenAnswer(invocation -> {
            int index = sequence.incrementAndGet();
            if (index == 4) {
                throw new BusinessException(
                    "BIM_ARTIFACT_UPLOAD_FAILED",
                    "isolated failure",
                    HttpStatus.PRECONDITION_FAILED
                );
            }
            VerifiedBimArtifactObject result = writeResult(
                index,
                invocation.getArgument(0),
                invocation.getArgument(1),
                invocation.getArgument(2)
            );
            created.add(result);
            return result;
        });

        assertThatThrownBy(() ->
            new MinioArtifactStoreAdapter(storage).storeVerifiedBimView(
                packageRoot,
                verified
            )
        ).isInstanceOf(BusinessException.class);

        ArgumentCaptor<VerifiedBimArtifactObject> removed =
            ArgumentCaptor.forClass(VerifiedBimArtifactObject.class);
        verify(storage, times(3))
            .removeStagedVerifiedBimArtifactObject(removed.capture());
        assertThat(removed.getAllValues())
            .containsExactlyInAnyOrderElementsOf(created);
        assertThat(removed.getAllValues())
            .allMatch(result ->
                result.object().objectKey().startsWith("new-attempt/")
            );
    }

    @Test
    void failedPublicationAttemptStillAllowsExactStagedCleanup(
        @TempDir Path packageRoot
    ) throws Exception {
        VerifiedBimArtifactPackage verified = writePackage(packageRoot);
        StorageService storage = mock(StorageService.class);
        AtomicInteger sequence = new AtomicInteger();
        when(storage.writeVerifiedBimArtifact(
            anyString(),
            anyString(),
            anyLong(),
            any(InputStream.class)
        )).thenAnswer(invocation -> writeResult(
            sequence.incrementAndGet(),
            invocation.getArgument(0),
            invocation.getArgument(1),
            invocation.getArgument(2)
        ));
        doThrow(new BusinessException(
            "BIM_ARTIFACT_PUBLISH_LEDGER_FAILED",
            "isolated publication failure",
            HttpStatus.INTERNAL_SERVER_ERROR
        )).when(storage).markVerifiedBimArtifactsPublished(any());
        ArtifactStorePort.StagedArtifactSet stored =
            new MinioArtifactStoreAdapter(storage).storeVerifiedBimView(
                packageRoot,
                verified
            );

        assertThatThrownBy(stored::markPublished)
            .isInstanceOf(BusinessException.class);
        assertThat(stored.published()).isFalse();

        stored.close();

        verify(storage, times(9))
            .removeStagedVerifiedBimArtifactObject(any());
    }

    @Test
    void rejectsSymlinkBeforeWritingAnyObject(@TempDir Path packageRoot)
        throws Exception {
        VerifiedBimArtifactPackage verified = writePackage(packageRoot);
        Path preview = packageRoot.resolve("preview.png");
        Path target = packageRoot.resolve("preview-target.png");
        Files.move(preview, target);
        Files.createSymbolicLink(preview, target.getFileName());
        StorageService storage = mock(StorageService.class);

        assertThatThrownBy(() ->
            new MinioArtifactStoreAdapter(storage).storeVerifiedBimView(
                packageRoot,
                verified
            )
        ).isInstanceOf(IllegalArgumentException.class);

        verify(storage, never()).writeVerifiedBimArtifact(
            anyString(),
            anyString(),
            anyLong(),
            any(InputStream.class)
        );
    }

    @Test
    void rejectsManifestReplacedAfterTheClaimWasVerified(
        @TempDir Path packageRoot
    ) throws Exception {
        VerifiedBimArtifactPackage verified = writePackage(packageRoot);
        ObjectNode replacement = (ObjectNode) JSON.readTree(
            packageRoot.resolve("manifest.json").toFile()
        );
        JSON.writeValue(
            packageRoot.resolve("manifest.json").toFile(),
            replacement
        );
        StorageService storage = mock(StorageService.class);

        assertThatThrownBy(() ->
            new MinioArtifactStoreAdapter(storage).storeVerifiedBimView(
                packageRoot,
                verified
            )
        )
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("no longer matches");

        verify(storage, never()).writeVerifiedBimArtifact(
            anyString(),
            anyString(),
            anyLong(),
            any(InputStream.class)
        );
    }

    @Test
    void rejectsNonFragmentsBytesBeforeWritingAnyObject(
        @TempDir Path packageRoot
    ) throws Exception {
        Map<BimOutputSlot, Fixture> fixtures = fixtures();
        fixtures.put(BimOutputSlot.FRAGMENTS_MODEL, fixture(
            "model.frag",
            "application/vnd.zhuoyu.bim.fragments",
            "not-a-fragments-model".getBytes(StandardCharsets.UTF_8)
        ));
        VerifiedBimArtifactPackage verified = writePackage(
            packageRoot,
            fixtures
        );
        StorageService storage = mock(StorageService.class);

        assertThatThrownBy(() ->
            new MinioArtifactStoreAdapter(storage).storeVerifiedBimView(
                packageRoot,
                verified
            )
        )
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("content signature");

        verify(storage, never()).writeVerifiedBimArtifact(
            anyString(),
            anyString(),
            anyLong(),
            any(InputStream.class)
        );
    }

    @Test
    void rejectsJsonWithTrailingDocumentBeforeWritingAnyObject(
        @TempDir Path packageRoot
    ) throws Exception {
        Map<BimOutputSlot, Fixture> fixtures = fixtures();
        fixtures.put(BimOutputSlot.PROPERTIES, fixture(
            "properties.json",
            "application/json",
            "{\"records\":[]}{\"trailing\":true}"
        ));
        VerifiedBimArtifactPackage verified = writePackage(
            packageRoot,
            fixtures
        );
        StorageService storage = mock(StorageService.class);

        assertThatThrownBy(() ->
            new MinioArtifactStoreAdapter(storage).storeVerifiedBimView(
                packageRoot,
                verified
            )
        )
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("content signature");

        verify(storage, never()).writeVerifiedBimArtifact(
            anyString(),
            anyString(),
            anyLong(),
            any(InputStream.class)
        );
    }

    @Test
    void acceptsAPropertiesDocumentAboveTheLegacyTwoMillionTokenLimit(
        @TempDir Path packageRoot
    ) throws Exception {
        Map<BimOutputSlot, Fixture> fixtures = fixtures();
        fixtures.put(BimOutputSlot.PROPERTIES, fixture(
            "properties.json",
            "application/json",
            largePropertiesJson(2_000_100)
        ));
        VerifiedBimArtifactPackage verified = writePackage(
            packageRoot,
            fixtures
        );
        StorageService storage = mock(StorageService.class);
        stubSuccessfulWrites(storage);

        try (
            ArtifactStorePort.StagedArtifactSet staged =
                new MinioArtifactStoreAdapter(storage).storeVerifiedBimView(
                    packageRoot,
                    verified
                )
        ) {
            assertThat(staged.businessArtifacts()).hasSize(8);
        }

        assertThat(MinioArtifactStoreAdapter.jsonTokenLimit(
            BimOutputSlot.PROPERTIES
        )).isGreaterThan(4_563_289L);
        verify(storage, times(9)).writeVerifiedBimArtifact(
            anyString(),
            anyString(),
            anyLong(),
            any(InputStream.class)
        );
    }

    @Test
    void rejectsInvalidPngSignatureBeforeWritingAnyObject(
        @TempDir Path packageRoot
    ) throws Exception {
        Map<BimOutputSlot, Fixture> fixtures = fixtures();
        fixtures.put(BimOutputSlot.THUMBNAIL_IMAGE, fixture(
            "thumbnail.png",
            "image/png",
            "not-a-png".getBytes(StandardCharsets.UTF_8)
        ));
        VerifiedBimArtifactPackage verified = writePackage(
            packageRoot,
            fixtures
        );
        StorageService storage = mock(StorageService.class);

        assertThatThrownBy(() ->
            new MinioArtifactStoreAdapter(storage).storeVerifiedBimView(
                packageRoot,
                verified
            )
        )
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("content signature");

        verify(storage, never()).writeVerifiedBimArtifact(
            anyString(),
            anyString(),
            anyLong(),
            any(InputStream.class)
        );
    }

    @Test
    void closeCleansAllNineObjectsWhenTheBatchWasNotPublished(
        @TempDir Path packageRoot
    ) throws Exception {
        VerifiedBimArtifactPackage verified = writePackage(packageRoot);
        StorageService storage = mock(StorageService.class);
        stubSuccessfulWrites(storage);
        ArtifactStorePort.StagedArtifactSet staged =
            new MinioArtifactStoreAdapter(storage).storeVerifiedBimView(
                packageRoot,
                verified
            );

        staged.close();

        verify(storage, times(9))
            .removeStagedVerifiedBimArtifactObject(any());
        verify(storage, never()).markVerifiedBimArtifactsPublished(any());
    }

    @Test
    void failedCleanupContinuesAndKeepsItsStagedLedgerRecoverable(
        @TempDir Path packageRoot
    ) throws Exception {
        VerifiedBimArtifactPackage verified = writePackage(packageRoot);
        StorageService storage = mock(StorageService.class);
        stubSuccessfulWrites(storage);
        doThrow(new BusinessException(
            "BIM_ARTIFACT_COMPENSATION_FAILED",
            "isolated cleanup failure",
            HttpStatus.INTERNAL_SERVER_ERROR
        ))
            .doNothing()
            .when(storage)
            .removeStagedVerifiedBimArtifactObject(any());
        ArtifactStorePort.StagedArtifactSet staged =
            new MinioArtifactStoreAdapter(storage).storeVerifiedBimView(
                packageRoot,
                verified
            );

        assertThatThrownBy(staged::close)
            .isInstanceOf(IllegalStateException.class)
            .satisfies(error ->
                assertThat(error.getSuppressed()).hasSize(1)
            );

        verify(storage, times(9))
            .removeStagedVerifiedBimArtifactObject(any());
    }

    @Test
    void partialCleanupPermanentlyForbidsPublishButAllowsCleanupRetry(
        @TempDir Path packageRoot
    ) throws Exception {
        VerifiedBimArtifactPackage verified = writePackage(packageRoot);
        StorageService storage = mock(StorageService.class);
        stubSuccessfulWrites(storage);
        doThrow(new BusinessException(
            "BIM_ARTIFACT_COMPENSATION_FAILED",
            "isolated cleanup failure",
            HttpStatus.INTERNAL_SERVER_ERROR
        ))
            .doNothing()
            .when(storage)
            .removeStagedVerifiedBimArtifactObject(any());
        ArtifactStorePort.StagedArtifactSet staged =
            new MinioArtifactStoreAdapter(storage).storeVerifiedBimView(
                packageRoot,
                verified
            );

        assertThatThrownBy(staged::close)
            .isInstanceOf(IllegalStateException.class);

        assertThatThrownBy(staged::markPublished)
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("cleanup");
        verify(storage, never()).markVerifiedBimArtifactsPublished(any());

        staged.close();
        verify(storage, times(10))
            .removeStagedVerifiedBimArtifactObject(any());
    }

    private static VerifiedBimArtifactObject writeResult(
        int index,
        String checksum,
        String contentType,
        long size
    ) {
        return new VerifiedBimArtifactObject(
            index,
            new ObjectWriteResult(
                "MINIO",
                "isolated",
                "new-attempt/" + index,
                "etag-" + index,
                checksum,
                contentType,
                size,
                sha256(("opaque-" + index).getBytes(StandardCharsets.UTF_8)),
                Instant.parse("2026-07-25T03:00:00Z")
            )
        );
    }

    private static void stubSuccessfulWrites(StorageService storage)
        throws Exception {
        AtomicInteger sequence = new AtomicInteger();
        when(storage.writeVerifiedBimArtifact(
            anyString(),
            anyString(),
            anyLong(),
            any(InputStream.class)
        )).thenAnswer(invocation -> {
            try (InputStream input = invocation.getArgument(3)) {
                input.transferTo(java.io.OutputStream.nullOutputStream());
            }
            int index = sequence.incrementAndGet();
            return writeResult(
                index,
                invocation.getArgument(0),
                invocation.getArgument(1),
                invocation.getArgument(2)
            );
        });
    }

    private static VerifiedBimArtifactPackage writePackage(Path root)
        throws IOException {
        return writePackage(root, fixtures());
    }

    private static VerifiedBimArtifactPackage writePackage(
        Path root,
        Map<BimOutputSlot, Fixture> fixtures
    ) throws IOException {
        for (Fixture fixture : fixtures.values()) {
            Files.write(root.resolve(fixture.path()), fixture.content());
        }
        ObjectNode manifest = manifest(fixtures);
        JSON.writerWithDefaultPrettyPrinter()
            .writeValue(root.resolve("manifest.json").toFile(), manifest);

        List<VerifiedBimArtifactPackage.VerifiedArtifact> artifacts =
            fixtures.entrySet().stream()
                .map(entry -> new VerifiedBimArtifactPackage.VerifiedArtifact(
                    entry.getKey(),
                    entry.getValue().path(),
                    entry.getValue().mimeType(),
                    sha256(entry.getValue().content()),
                    entry.getValue().content().length
                ))
                .toList();
        return new VerifiedBimArtifactPackage(
            "bim-lw-artifact-set/1",
            BimProfile.BIM_VIEW,
            "CANDIDATE_UNBOUND",
            new VerifiedBimArtifactPackage.VerifiedManifest(
                sha256(Files.readAllBytes(root.resolve("manifest.json"))),
                Files.size(root.resolve("manifest.json"))
            ),
            new VerifiedBimArtifactPackage.VerifiedSource(
                "IFC", "IFC4", SOURCE_CHECKSUM, SOURCE_SIZE
            ),
            new VerifiedBimArtifactPackage.VerifiedConverter(
                "THAT_OPEN_FRAGMENTS",
                "3.4.7",
                "0.0.77",
                "sha256:" + "a".repeat(64)
            ),
            new VerifiedBimArtifactPackage.VerifiedConfig(
                sha256("{}\n".getBytes(StandardCharsets.UTF_8))
            ),
            new VerifiedBimArtifactPackage.VerifiedComponentCoverage(
                true, 2, 2, 2, 0,
                "IFC_VOID_FEATURES_V1", "IFCOPENSHELL"
            ),
            artifacts
        );
    }

    private static ObjectNode manifest(Map<BimOutputSlot, Fixture> fixtures) {
        ObjectNode manifest = JSON.createObjectNode();
        manifest.put("manifestSchemaVersion", "bim-lw-artifact-set/1");
        manifest.put("checksumAlgorithm", "SHA-256");
        manifest.put("profile", "BIM_VIEW");
        manifest.put("publicationState", "CANDIDATE_UNBOUND");
        manifest.put("readyForThumbnail", true);
        manifest.put("readyForQuick3d", true);
        manifest.put("readyForBimView", false);
        ObjectNode binding = manifest.putObject("binding");
        binding.put("state", "UNBOUND_CANDIDATE");
        binding.putNull("revisionId");
        binding.putNull("artifactSetId");
        ObjectNode converter = manifest.putObject("converter");
        converter.put("name", "THAT_OPEN_FRAGMENTS");
        converter.put("version", "3.4.7");
        converter.put("webIfcVersion", "0.0.77");
        converter.put("workerBuildId", "sha256:" + "a".repeat(64));
        ObjectNode config = manifest.putObject("config");
        config.put("hash", sha256("{}\n".getBytes(StandardCharsets.UTF_8)));
        config.putObject("parameters");
        ObjectNode source = manifest.putObject("source");
        source.put("format", "IFC");
        source.put("ifcSchema", "IFC4");
        source.put("checksum", SOURCE_CHECKSUM);
        source.put("sizeBytes", SOURCE_SIZE);
        ObjectNode coverage = manifest.putObject("componentCoverage");
        coverage.put("complete", true);
        coverage.put("sourceGeometryComponents", 2);
        coverage.put("expectedGeometryComponents", 2);
        coverage.put("mappedGeometryComponents", 2);
        coverage.put("excludedNonPickableComponents", 0);
        coverage.put("exclusionPolicy", "IFC_VOID_FEATURES_V1");
        coverage.putArray("excludedComponents");
        coverage.put("evidenceSource", "IFCOPENSHELL");
        ArrayNode artifacts = manifest.putArray("artifacts");
        fixtures.forEach((slot, fixture) -> {
            ObjectNode artifact = artifacts.addObject();
            artifact.put("slot", slot.name());
            artifact.put("path", fixture.path());
            artifact.put("mimeType", fixture.mimeType());
            artifact.put("checksum", sha256(fixture.content()));
            artifact.put("sizeBytes", fixture.content().length);
        });
        return manifest;
    }

    private static Map<BimOutputSlot, Fixture> fixtures() {
        Map<BimOutputSlot, Fixture> fixtures = new LinkedHashMap<>();
        fixtures.put(BimOutputSlot.FRAGMENTS_MODEL, fixture(
            "model.frag",
            "application/vnd.zhuoyu.bim.fragments",
            HexFormat.of().parseHex(
                "789cecbdd0d714d5f9f73d4080888888112322c6101431ac"
            )
        ));
        fixtures.put(BimOutputSlot.PROPERTIES, fixture(
            "properties.json", "application/json", "{\"records\":[]}"
        ));
        fixtures.put(BimOutputSlot.RELATIONS, fixture(
            "relations.json", "application/json", "{\"relations\":[]}"
        ));
        fixtures.put(BimOutputSlot.COMPONENT_INDEX, fixture(
            "component-index.json", "application/json", "{\"components\":[]}"
        ));
        fixtures.put(BimOutputSlot.MODEL_METADATA, fixture(
            "model-metadata.json", "application/json", "{\"ifcSchema\":\"IFC4\"}"
        ));
        fixtures.put(BimOutputSlot.QUALITY_REPORT, fixture(
            "quality-report.json", "application/json", "{\"status\":\"PASS\"}"
        ));
        fixtures.put(BimOutputSlot.THUMBNAIL_IMAGE, fixture(
            "thumbnail.png", "image/png", png()
        ));
        fixtures.put(BimOutputSlot.PREVIEW_IMAGE, fixture(
            "preview.png", "image/png", png()
        ));
        return fixtures;
    }

    private static Fixture fixture(
        String path,
        String mimeType,
        String content
    ) {
        return new Fixture(
            path,
            mimeType,
            content.getBytes(StandardCharsets.UTF_8)
        );
    }

    private static Fixture fixture(
        String path,
        String mimeType,
        byte[] content
    ) {
        return new Fixture(path, mimeType, content);
    }

    private static byte[] png() {
        return Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwC"
                + "AAAAC0lEQVR42mP8/x8AAusB9WlR2SAAAAAASUVORK5CYII="
        );
    }

    private static ArtifactStorePort.V2BatchHandle batchHandle(int value) {
        return new ArtifactStorePort.V2BatchHandle(
            "bimbatch_" + "%064x".formatted(value)
        );
    }

    private static ArtifactStorePort.V2PayloadStageResult v2PayloadStage(
        int value
    ) {
        EnumMap<BimOutputSlot, ArtifactStorePort.V2StagedArtifact> artifacts =
            new EnumMap<>(BimOutputSlot.class);
        for (BimArtifactPayloadSlot slot
            : BimArtifactPayloadSlot.requiredSlots()) {
            byte[] bytes = ("payload-" + slot.name())
                .getBytes(StandardCharsets.UTF_8);
            artifacts.put(
                BimOutputSlot.valueOf(slot.name()),
                new ArtifactStorePort.V2StagedArtifact(
                    new ArtifactStorePort.V2ArtifactHandle(
                        "bimart_" + sha256(slot.name()
                            .getBytes(StandardCharsets.UTF_8))
                    ),
                    sha256(bytes),
                    slot.defaultMimeType(),
                    bytes.length
                )
            );
        }
        return new ArtifactStorePort.V2PayloadStageResult(
            batchHandle(value),
            attemptHandle(value),
            idempotencyKey(value),
            true,
            artifacts
        );
    }

    private static ArtifactStorePort.V2PublicationResolveCommand
        v2PublicationResolveCommand(int value) {
        ArrayList<ArtifactStorePort.V2PublicationArtifactEvidence> artifacts =
            new ArrayList<>();
        int ordinal = 1;
        for (BimOutputSlot slot : ArtifactStorePort.v2PublicationSlots()) {
            String mimeType = slot == BimOutputSlot.MANIFEST
                ? "application/json"
                : BimArtifactPayloadSlot.valueOf(slot.name())
                    .defaultMimeType();
            artifacts.add(
                new ArtifactStorePort.V2PublicationArtifactEvidence(
                    slot,
                    new ArtifactStorePort.V2ArtifactHandle(
                        "bimart_" + "%064x".formatted(ordinal)
                    ),
                    "%064x".formatted(ordinal + 100),
                    mimeType,
                    ordinal
                )
            );
            ordinal++;
        }
        return new ArtifactStorePort.V2PublicationResolveCommand(
            batchHandle(value),
            attemptHandle(value),
            idempotencyKey(value),
            artifacts
        );
    }

    private static BimArtifactManifestV2 v2Manifest(
        ArtifactStorePort.V2PayloadStageResult staged
    ) {
        List<BimArtifactManifestV2.Payload> payloads =
            BimArtifactPayloadSlot.requiredSlots().stream()
                .map(slot -> {
                    ArtifactStorePort.V2StagedArtifact artifact =
                        staged.businessArtifacts().get(
                            BimOutputSlot.valueOf(slot.name())
                        );
                    return new BimArtifactManifestV2.Payload(
                        slot,
                        artifact.handle().value(),
                        artifact.checksum(),
                        artifact.sizeBytes(),
                        artifact.mimeType(),
                        true
                    );
                })
                .toList();
        BimArtifactManifestV2 unsigned = new BimArtifactManifestV2(
            BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION,
            new BimArtifactManifestV2.Binding(
                "project-1",
                "model-1",
                "asset-1",
                "file-1",
                "revision-1"
            ),
            new BimArtifactManifestV2.Source(
                "source-version-1",
                "storage-object-1",
                "physical-v1",
                SOURCE_CHECKSUM,
                SOURCE_SIZE
            ),
            new BimArtifactManifestV2.Converter(
                "that-open-fragments",
                "3.4.7",
                "worker-build-1"
            ),
            sha256("config".getBytes(StandardCharsets.UTF_8)),
            payloads,
            "0".repeat(64),
            "0".repeat(64),
            "0".repeat(64)
        );
        BimArtifactDigestV3.Digests digests =
            BimArtifactDigestV3.compute(unsigned);
        return new BimArtifactManifestV2(
            unsigned.manifestSchemaVersion(),
            unsigned.binding(),
            unsigned.source(),
            unsigned.converter(),
            unsigned.configHash(),
            unsigned.payloads(),
            digests.payloadSetDigest(),
            digests.bindingManifestDigest(),
            digests.artifactSetDigest()
        );
    }

    private static StorageService.VerifiedBimArtifactV2BatchResult v2StorageResult(
        StorageService.VerifiedBimArtifactV2BatchState state,
        boolean changed
    ) {
        return v2StorageResult(state, changed, "a".repeat(64), 1L);
    }

    private static StorageService.VerifiedBimArtifactV2BatchResult v2StorageResult(
        StorageService.VerifiedBimArtifactV2BatchState state,
        boolean changed,
        String manifestChecksum,
        long manifestSize
    ) {
        List<StorageService.VerifiedBimArtifactV2Object> artifacts =
            List.of(
                "FRAGMENTS_MODEL",
                "PROPERTIES",
                "RELATIONS",
                "COMPONENT_INDEX",
                "MODEL_METADATA",
                "QUALITY_REPORT",
                "THUMBNAIL_IMAGE",
                "PREVIEW_IMAGE",
                "MANIFEST"
            ).stream().map(slot -> {
                String mimeType = "MANIFEST".equals(slot)
                    ? "application/json"
                    : com.zhuoyu.delivery.shared.contract.bimlw
                        .BimArtifactPayloadSlot.valueOf(slot)
                        .defaultMimeType();
                return new StorageService.VerifiedBimArtifactV2Object(
                    slot,
                    "bimart_" + sha256(
                        slot.getBytes(StandardCharsets.UTF_8)
                    ),
                    "MANIFEST".equals(slot)
                        ? manifestChecksum
                        : "a".repeat(64),
                    mimeType,
                    "MANIFEST".equals(slot) ? manifestSize : 1L,
                    false
                );
            }).toList();
        return new StorageService.VerifiedBimArtifactV2BatchResult(
            state,
            changed,
            artifacts
        );
    }

    private static ArtifactStorePort.V2AttemptHandle attemptHandle(int value) {
        return new ArtifactStorePort.V2AttemptHandle(
            "bimattempt_" + "%064x".formatted(value)
        );
    }

    private static ArtifactStorePort.V2IdempotencyKey idempotencyKey(
        int value
    ) {
        return new ArtifactStorePort.V2IdempotencyKey(
            "bimcmd_" + "%064x".formatted(value)
        );
    }

    private static String largePropertiesJson(int recordCount) {
        StringBuilder json = new StringBuilder(recordCount * 2 + 16);
        json.append("{\"records\":[");
        for (int index = 0; index < recordCount; index++) {
            if (index > 0) {
                json.append(',');
            }
            json.append('0');
        }
        return json.append("]}").toString();
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(content)
            );
        } catch (Exception impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private record Fixture(String path, String mimeType, byte[] content) {
    }
}
