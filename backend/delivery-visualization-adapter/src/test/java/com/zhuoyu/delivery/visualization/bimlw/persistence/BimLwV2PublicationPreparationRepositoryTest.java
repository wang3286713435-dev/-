package com.zhuoyu.delivery.visualization.bimlw.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactDigestV3;
import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactPayloadSlot;
import com.zhuoyu.delivery.shared.contract.bimlw.BimProfile;
import com.zhuoyu.delivery.visualization.bimlw.application.binding.BimLwV2ManifestBinder;
import com.zhuoyu.delivery.visualization.bimlw.application.projection.ComponentProjectionSeed;
import com.zhuoyu.delivery.visualization.bimlw.application.validation.BimArtifactSemanticValidator;
import com.zhuoyu.delivery.visualization.bimlw.artifact.VerifiedBimArtifactPackage;
import com.zhuoyu.delivery.visualization.bimlw.domain.BimOutputSlot;
import com.zhuoyu.delivery.visualization.bimlw.domain.ComponentSourceSystem;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2DesiredTarget;
import com.zhuoyu.delivery.visualization.bimlw.port.ArtifactStorePort;
import com.zhuoyu.delivery.visualization.bimlw.port.BimLwV2PublicationEvidenceGate;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

class BimLwV2PublicationPreparationRepositoryTest {

    @Test
    void rejectsHistoricalTargetWithoutFrozenPhysicalMinioBinding() {
        assertThatThrownBy(() -> new BimLwV2PublicationPreparationRepository.TargetScope(
            503L,
            31L,
            41L,
            "asset-31",
            51L,
            61L,
            71L,
            0L,
            null,
            "BIM_VIEW",
            "2.0",
            sha('a'),
            1024L,
            "application/octet-stream"
        ))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("frozen physical MinIO source");
    }

    @Test
    void publicationLocksOnlyTheCurrentUnretiredRevisionObjectBinding()
        throws Exception {
        String source = Files.readString(Path.of(
            "src/main/java/com/zhuoyu/delivery/visualization/bimlw/persistence/"
                + "BimLwV2PublicationPreparationRepository.java"
        ));
        String method = source.substring(
            source.indexOf("public void lockCanonicalTarget"),
            source.indexOf("public JobState lockJob")
        );
        String fence = Files.readString(Path.of(
            "src/main/java/com/zhuoyu/delivery/visualization/bimlw/persistence/"
                + "BimLwV2CanonicalSourceFence.java"
        ));

        assertThat(method)
            .contains("canonicalSourceFence.lockAndVerify");
        assertThat(fence)
            .contains("source_binding.current_read AS source_binding_current_read")
            .contains("retired_at IS NULL")
            .contains("FOR UPDATE");
    }

    @Test
    void preparedReplayLocksOnlyThePersistedArtifactBatch() throws Exception {
        String source = Files.readString(Path.of(
            "src/main/java/com/zhuoyu/delivery/visualization/bimlw/persistence/"
                + "BimLwV2PublicationPreparationRepository.java"
        ));
        String method = source.substring(
            source.indexOf("public List<PreparedStorageEvidence> lockPreparedStorageEvidence"),
            source.indexOf("public long insertArtifactSet")
        );

        assertThat(method)
            .contains("WHERE source_uri_digest = :batchDigest")
            .contains("FOR UPDATE")
            .doesNotContain("OR id IN")
            .doesNotContain("storageObjectIds\",");
    }

    @Test
    void preparationOwnsOneReadCommittedRequiresNewTransaction() throws Exception {
        String source = Files.readString(Path.of(
            "src/main/java/com/zhuoyu/delivery/visualization/bimlw/persistence/"
                + "BimLwV2PublicationPreparationRepository.java"
        ));

        assertThat(source)
            .contains("TransactionDefinition.PROPAGATION_REQUIRES_NEW")
            .contains("TransactionDefinition.ISOLATION_READ_COMMITTED");
    }

    @Test
    void prepareCommandCannotAcceptForgeableRawManifestOrProjection() {
        List<Class<?>> components = Arrays.stream(
            BimLwV2PublicationPreparationRepository
                .PrepareVisualPublicationCommand.class
                .getDeclaredConstructors()[0]
                .getParameterTypes()
        ).toList();

        assertThat(components)
            .containsExactly(
                BimLwV2AttemptClaim.class,
                String.class,
                BimLwV2DesiredTarget.class,
                com.zhuoyu.delivery.visualization.bimlw.port
                    .BimLwV2PublicationEvidenceGate.ValidatedManifest.class,
                ArtifactStorePort.V2ArtifactBatch.class
            );
    }

    @Test
    void rejectsManifestEvidenceThatDoesNotSealTheValidatedManifest() {
        BimLwV2PublicationPreparationRepository.Ledger ledger = mock(
            BimLwV2PublicationPreparationRepository.Ledger.class
        );
        ArtifactStorePort artifactStore = mock(ArtifactStorePort.class);
        var repository = new BimLwV2PublicationPreparationRepository(
            ledger,
            work -> work.get(),
            artifactStore
        );
        var command = prepareCommand(scope(503L));
        ArtifactStorePort.V2StagedArtifact manifest = command
            .sealedBatch().manifestEvidence();
        ArtifactStorePort.V2ArtifactBatch tampered =
            new ArtifactStorePort.V2ArtifactBatch(
                command.sealedBatch().batchHandle(),
                command.sealedBatch().attemptHandle(),
                new ArtifactStorePort.V2StagedArtifact(
                    manifest.handle(),
                    sha('e'),
                    manifest.mimeType(),
                    manifest.sizeBytes()
                ),
                command.sealedBatch().businessArtifactEvidence()
            );
        var forged = new BimLwV2PublicationPreparationRepository
            .PrepareVisualPublicationCommand(
                command.claim(),
                command.leaseOwner(),
                command.desiredTarget(),
                command.validatedManifest(),
                tampered
            );

        assertThatThrownBy(() -> repository.prepareVisualPublication(forged))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("sealed manifest");
        verifyNoInteractions(ledger, artifactStore);
    }

    @Test
    void beginsValidationInCanonicalJobAttemptBatchLockOrder() {
        BimLwV2PublicationPreparationRepository.Ledger ledger = mock(
            BimLwV2PublicationPreparationRepository.Ledger.class
        );
        ArtifactStorePort artifactStore = mock(ArtifactStorePort.class);
        BimLwV2PublicationPreparationRepository repository =
            new BimLwV2PublicationPreparationRepository(
                ledger,
                work -> work.get(),
                artifactStore
            );
        var scope = scope(503L);
        var job = job(scope, "RUNNING", 2L);
        var attempt = attempt("RUNNING");
        var command = beginCommand();
        var binding = BimLwV2PublicationPreparationRepository.BatchBinding.from(
            command
        );
        when(ledger.readTargetScope(71L)).thenReturn(scope);
        when(ledger.lockJob(71L)).thenReturn(job);
        when(ledger.newestTargetGeneration(scope)).thenReturn(2L);
        when(ledger.lockAttempt(71L, 81L)).thenReturn(attempt);
        when(ledger.lockBatch(71L, 81L)).thenReturn(null, binding);
        when(ledger.compareAndSetAttemptStatus(
            attempt,
            "RUNNING",
            "VALIDATING"
        )).thenReturn(true);

        var result = repository.beginValidation(command);

        assertThat(result.changed()).isTrue();
        assertThat(result.batchBinding()).isEqualTo(binding);
        InOrder order = inOrder(ledger);
        order.verify(ledger).readTargetScope(71L);
        order.verify(ledger).lockCanonicalTarget(scope);
        order.verify(ledger).lockJob(71L);
        order.verify(ledger).newestTargetGeneration(scope);
        order.verify(ledger).lockAttempt(71L, 81L);
        order.verify(ledger).lockBatch(71L, 81L);
        order.verify(ledger).insertBatch(binding);
        order.verify(ledger).lockBatch(71L, 81L);
        verify(ledger).compareAndSetAttemptStatus(
            attempt,
            "RUNNING",
            "VALIDATING"
        );
    }

    @Test
    void preparesExactNineObjectPublicationAndCompleteUnmappedProjection() {
        BimLwV2PublicationPreparationRepository.Ledger ledger = mock(
            BimLwV2PublicationPreparationRepository.Ledger.class
        );
        ArtifactStorePort artifactStore = mock(ArtifactStorePort.class);
        BimLwV2PublicationPreparationRepository repository =
            new BimLwV2PublicationPreparationRepository(
                ledger,
                work -> work.get(),
                artifactStore
            );
        var scope = scope(503L);
        var job = job(scope, "RUNNING", 2L);
        var attempt = attempt("VALIDATING");
        var command = prepareCommand(scope);
        assertThat(command.projectionVersion())
            .isEqualTo("bim-component-projection/1");
        assertThat(command.sourceSystem())
            .isEqualTo(ComponentSourceSystem.IFC_GLOBAL_ID.name());
        var binding = batchBinding();
        var resolved = resolvedArtifacts(command.resolverCommand());
        assertThat(command.resolverCommand().artifacts())
            .extracting(ArtifactStorePort.V2PublicationArtifactEvidence::slot)
            .containsExactlyElementsOf(ArtifactStorePort.v2PublicationSlots());
        assertThat(resolved)
            .extracting(ArtifactStorePort.V2ResolvedPublicationArtifact::slot)
            .containsExactlyElementsOf(ArtifactStorePort.v2PublicationSlots());
        when(ledger.readTargetScope(71L)).thenReturn(scope);
        when(ledger.lockJob(71L)).thenReturn(job);
        when(ledger.newestTargetGeneration(scope)).thenReturn(2L);
        when(ledger.lockAttempt(71L, 81L)).thenReturn(attempt);
        when(ledger.lockBatch(71L, 81L)).thenReturn(binding);
        when(ledger.lockPreparedArtifactSet(71L, 81L, scope)).thenReturn(null);
        when(artifactStore.resolveV2Publication(command.resolverCommand()))
            .thenReturn(resolved);
        when(ledger.insertArtifactSet(
            org.mockito.ArgumentMatchers.any()
        )).thenReturn(91L);
        when(ledger.compareAndSetAttemptStatus(
            attempt,
            "VALIDATING",
            "PUBLISHING"
        )).thenReturn(true);

        var result = repository.prepareVisualPublication(command);

        assertThat(result).isEqualTo(
            new BimLwV2PublicationPreparationRepository.PreparationResult(
                91L,
                command.manifest().artifactSetDigest(),
                true
            )
        );
        verify(artifactStore).resolveV2Publication(command.resolverCommand());
        verify(ledger).insertArtifactSlots(91L, resolved);
        verify(ledger).insertCompleteProjection(
            91L,
            scope,
            command.projectionVersion(),
            command.sourceSystem(),
            command.projectionSeed()
        );
        verify(ledger).compareAndSetAttemptStatus(
            attempt,
            "VALIDATING",
            "PUBLISHING"
        );
        InOrder order = inOrder(ledger, artifactStore);
        order.verify(ledger).readTargetScope(71L);
        order.verify(ledger).lockCanonicalTarget(scope);
        order.verify(ledger).lockJob(71L);
        order.verify(ledger).newestTargetGeneration(scope);
        order.verify(ledger).lockAttempt(71L, 81L);
        order.verify(ledger).lockBatch(71L, 81L);
        order.verify(ledger).lockPreparedArtifactSet(71L, 81L, scope);
        order.verify(artifactStore).resolveV2Publication(
            command.resolverCommand()
        );
        order.verify(ledger).insertArtifactSet(
            org.mockito.ArgumentMatchers.any()
        );
        order.verify(ledger).insertArtifactSlots(91L, resolved);
        order.verify(ledger).insertCompleteProjection(
            91L,
            scope,
            command.projectionVersion(),
            command.sourceSystem(),
            command.projectionSeed()
        );
        order.verify(ledger).compareAndSetAttemptStatus(
            attempt,
            "VALIDATING",
            "PUBLISHING"
        );
    }

    @Test
    void rejectsAReplayWhoseStoredSlotDiffersWithoutCallingTheResolver() {
        BimLwV2PublicationPreparationRepository.Ledger ledger = mock(
            BimLwV2PublicationPreparationRepository.Ledger.class
        );
        ArtifactStorePort artifactStore = mock(ArtifactStorePort.class);
        BimLwV2PublicationPreparationRepository repository =
            new BimLwV2PublicationPreparationRepository(
                ledger,
                work -> work.get(),
                artifactStore
            );
        var scope = scope(503L);
        var command = prepareCommand(scope);
        var resolved = resolvedArtifacts(command.resolverCommand());
        var existing = preparedSnapshot(command, scope, resolved, true);
        stubLockedPreparation(
            ledger,
            scope,
            job(scope, "RUNNING", 2L),
            attempt("PUBLISHING"),
            existing
        );

        assertThatThrownBy(() -> repository.prepareVisualPublication(command))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("existing publication differs");
        verifyNoInteractions(artifactStore);
    }

    @Test
    void exactReplayReturnsThePreparedSetWithoutResolvingStorageAgain() {
        BimLwV2PublicationPreparationRepository.Ledger ledger = mock(
            BimLwV2PublicationPreparationRepository.Ledger.class
        );
        ArtifactStorePort artifactStore = mock(ArtifactStorePort.class);
        BimLwV2PublicationPreparationRepository repository =
            new BimLwV2PublicationPreparationRepository(
                ledger,
                work -> work.get(),
                artifactStore
            );
        var scope = scope(503L);
        var command = prepareCommand(scope);
        var existing = preparedSnapshot(
            command,
            scope,
            resolvedArtifacts(command.resolverCommand()),
            false
        );
        stubLockedPreparation(
            ledger,
            scope,
            job(scope, "RUNNING", 2L),
            attempt("PUBLISHING"),
            existing
        );

        assertThat(repository.prepareVisualPublication(command)).isEqualTo(
            new BimLwV2PublicationPreparationRepository.PreparationResult(
                91L,
                command.manifest().artifactSetDigest(),
                false
            )
        );
        verifyNoInteractions(artifactStore);
        verify(ledger).assertFenceStillLive(
            attempt("PUBLISHING"),
            "PUBLISHING"
        );
    }

    @Test
    void rejectsReplayWhenAuthoritativeStorageEvidenceWasRebound() {
        BimLwV2PublicationPreparationRepository.Ledger ledger = mock(
            BimLwV2PublicationPreparationRepository.Ledger.class
        );
        ArtifactStorePort artifactStore = mock(ArtifactStorePort.class);
        var repository = new BimLwV2PublicationPreparationRepository(
            ledger,
            work -> work.get(),
            artifactStore
        );
        var scope = scope(503L);
        var command = prepareCommand(scope);
        var existing = preparedSnapshot(
            command,
            scope,
            resolvedArtifacts(command.resolverCommand()),
            false
        );
        stubLockedPreparation(
            ledger,
            scope,
            job(scope, "RUNNING", 2L),
            attempt("PUBLISHING"),
            existing
        );
        List<BimLwV2PublicationPreparationRepository.PreparedStorageEvidence>
            tampered = new ArrayList<>(preparedStorageEvidence(command, existing));
        BimLwV2PublicationPreparationRepository.PreparedStorageEvidence first =
            tampered.getFirst();
        tampered.set(0, new BimLwV2PublicationPreparationRepository
            .PreparedStorageEvidence(
                first.storageObjectId(),
                first.provider(),
                first.sourceProvider(),
                first.objectVersion(),
                first.checksum(),
                first.contentType(),
                first.sizeBytes(),
                first.batchDigest(),
                sha('e'),
                first.storageState(),
                first.migrationState(),
                first.deleted(),
                first.verified()
            ));
        when(ledger.lockPreparedStorageEvidence(
            batchBinding(),
            preparedStorageIds(existing)
        )).thenReturn(List.copyOf(tampered));

        assertThatThrownBy(() -> repository.prepareVisualPublication(command))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("existing publication differs");
        verifyNoInteractions(artifactStore);
    }

    @Test
    void validationReplayRechecksTheFenceImmediatelyBeforeReturning() {
        BimLwV2PublicationPreparationRepository.Ledger ledger = mock(
            BimLwV2PublicationPreparationRepository.Ledger.class
        );
        ArtifactStorePort artifactStore = mock(ArtifactStorePort.class);
        var repository = new BimLwV2PublicationPreparationRepository(
            ledger,
            work -> work.get(),
            artifactStore
        );
        var scope = scope(503L);
        var attempt = attempt("VALIDATING");
        when(ledger.readTargetScope(71L)).thenReturn(scope);
        when(ledger.lockJob(71L)).thenReturn(job(scope, "RUNNING", 2L));
        when(ledger.newestTargetGeneration(scope)).thenReturn(2L);
        when(ledger.lockAttempt(71L, 81L)).thenReturn(attempt);
        when(ledger.lockBatch(71L, 81L)).thenReturn(batchBinding());
        org.mockito.Mockito.doThrow(new IllegalStateException("lease expired"))
            .when(ledger).assertFenceStillLive(attempt, "VALIDATING");

        assertThatThrownBy(() -> repository.beginValidation(beginCommand()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("lease expired");
        verifyNoInteractions(artifactStore);
    }

    @Test
    void preparedReplayRechecksTheFenceImmediatelyBeforeReturning() {
        BimLwV2PublicationPreparationRepository.Ledger ledger = mock(
            BimLwV2PublicationPreparationRepository.Ledger.class
        );
        ArtifactStorePort artifactStore = mock(ArtifactStorePort.class);
        var repository = new BimLwV2PublicationPreparationRepository(
            ledger,
            work -> work.get(),
            artifactStore
        );
        var scope = scope(503L);
        var command = prepareCommand(scope);
        var attempt = attempt("PUBLISHING");
        var existing = preparedSnapshot(
            command,
            scope,
            resolvedArtifacts(command.resolverCommand()),
            false
        );
        stubLockedPreparation(
            ledger,
            scope,
            job(scope, "RUNNING", 2L),
            attempt,
            existing
        );
        org.mockito.Mockito.doThrow(new IllegalStateException("lease expired"))
            .when(ledger).assertFenceStillLive(attempt, "PUBLISHING");

        assertThatThrownBy(() -> repository.prepareVisualPublication(command))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("lease expired");
        verifyNoInteractions(artifactStore);
    }

    @Test
    void rejectsCallerAttemptToSwapThePersistedBatch() {
        BimLwV2PublicationPreparationRepository.Ledger ledger = mock(
            BimLwV2PublicationPreparationRepository.Ledger.class
        );
        ArtifactStorePort artifactStore = mock(ArtifactStorePort.class);
        var repository = new BimLwV2PublicationPreparationRepository(
            ledger,
            work -> work.get(),
            artifactStore
        );
        var scope = scope(503L);
        var command = prepareCommand(scope);
        stubLockedPreparation(
            ledger,
            scope,
            job(scope, "RUNNING", 2L),
            attempt("VALIDATING"),
            null
        );
        when(ledger.lockBatch(71L, 81L)).thenReturn(
            new BimLwV2PublicationPreparationRepository.BatchBinding(
                81L,
                71L,
                "bimbatch_" + sha('e'),
                "bimattempt_" + sha('b'),
                "bimcmd_" + sha('d'),
                sha('e')
            )
        );

        assertThatThrownBy(() -> repository.prepareVisualPublication(command))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("persisted batch");
        verifyNoInteractions(artifactStore);
    }

    @Test
    void rejectsAnExpiredLeaseBeforeResolvingStorage() {
        BimLwV2PublicationPreparationRepository.Ledger ledger = mock(
            BimLwV2PublicationPreparationRepository.Ledger.class
        );
        ArtifactStorePort artifactStore = mock(ArtifactStorePort.class);
        var repository = new BimLwV2PublicationPreparationRepository(
            ledger,
            work -> work.get(),
            artifactStore
        );
        var scope = scope(503L);
        var command = prepareCommand(scope);
        stubLockedPreparation(
            ledger,
            scope,
            job(scope, "RUNNING", 2L),
            attempt("VALIDATING", false, sha('f')),
            null
        );

        assertThatThrownBy(() -> repository.prepareVisualPublication(command))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("lease, owner, fence");
        verifyNoInteractions(artifactStore);
    }

    @Test
    void rejectsAStaleFenceBeforeResolvingStorage() {
        BimLwV2PublicationPreparationRepository.Ledger ledger = mock(
            BimLwV2PublicationPreparationRepository.Ledger.class
        );
        ArtifactStorePort artifactStore = mock(ArtifactStorePort.class);
        var repository = new BimLwV2PublicationPreparationRepository(
            ledger,
            work -> work.get(),
            artifactStore
        );
        var scope = scope(503L);
        var command = prepareCommand(scope);
        stubLockedPreparation(
            ledger,
            scope,
            job(scope, "RUNNING", 2L),
            attempt("VALIDATING", true, sha('e')),
            null
        );

        assertThatThrownBy(() -> repository.prepareVisualPublication(command))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("lease, owner, fence");
        verifyNoInteractions(artifactStore);
    }

    @Test
    void rejectsAnOlderTargetGenerationBeforeLockingTheAttempt() {
        BimLwV2PublicationPreparationRepository.Ledger ledger = mock(
            BimLwV2PublicationPreparationRepository.Ledger.class
        );
        ArtifactStorePort artifactStore = mock(ArtifactStorePort.class);
        var repository = new BimLwV2PublicationPreparationRepository(
            ledger,
            work -> work.get(),
            artifactStore
        );
        var scope = scope(503L);
        when(ledger.readTargetScope(71L)).thenReturn(scope);
        when(ledger.lockJob(71L)).thenReturn(job(scope, "RUNNING", 2L));
        when(ledger.newestTargetGeneration(scope)).thenReturn(3L);

        assertThatThrownBy(() -> repository.prepareVisualPublication(
            prepareCommand(scope)
        )).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("superseded");
        verifyNoInteractions(artifactStore);
    }

    @Test
    void rejectsAValidatedManifestBoundToAnotherProject() {
        BimLwV2PublicationPreparationRepository.Ledger ledger = mock(
            BimLwV2PublicationPreparationRepository.Ledger.class
        );
        ArtifactStorePort artifactStore = mock(ArtifactStorePort.class);
        var repository = new BimLwV2PublicationPreparationRepository(
            ledger,
            work -> work.get(),
            artifactStore
        );
        var authoritativeScope = scope(503L);
        stubLockedPreparation(
            ledger,
            authoritativeScope,
            job(authoritativeScope, "RUNNING", 2L),
            attempt("VALIDATING"),
            null
        );

        assertThatThrownBy(() -> repository.prepareVisualPublication(
            prepareCommand(scope(504L))
        )).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("another project");
        verifyNoInteractions(artifactStore);
    }

    @Test
    void aProjectionWriteFailureEscapesTheRequiredTransactionBeforeStateCas() {
        BimLwV2PublicationPreparationRepository.Ledger ledger = mock(
            BimLwV2PublicationPreparationRepository.Ledger.class
        );
        ArtifactStorePort artifactStore = mock(ArtifactStorePort.class);
        RecordingTransactionRunner transactions = new RecordingTransactionRunner();
        var repository = new BimLwV2PublicationPreparationRepository(
            ledger,
            transactions,
            artifactStore
        );
        var scope = scope(503L);
        var command = prepareCommand(scope);
        var attempt = attempt("VALIDATING");
        stubLockedPreparation(
            ledger,
            scope,
            job(scope, "RUNNING", 2L),
            attempt,
            null
        );
        var resolved = resolvedArtifacts(command.resolverCommand());
        when(artifactStore.resolveV2Publication(command.resolverCommand()))
            .thenReturn(resolved);
        when(ledger.insertArtifactSet(
            org.mockito.ArgumentMatchers.any()
        )).thenReturn(91L);
        ComponentProjectionSeed projectionSeed = command.projectionSeed();
        org.mockito.Mockito.doThrow(new IllegalStateException("projection failed"))
            .when(ledger).insertCompleteProjection(
                91L,
                scope,
                command.projectionVersion(),
                command.sourceSystem(),
                projectionSeed
            );

        assertThatThrownBy(() -> repository.prepareVisualPublication(command))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("projection failed");
        assertThat(transactions.rolledBack).isTrue();
        verify(ledger, never()).compareAndSetAttemptStatus(
            attempt,
            "VALIDATING",
            "PUBLISHING"
        );
    }

    private static BimLwV2PublicationPreparationRepository.BeginValidationCommand
    beginCommand() {
        return new BimLwV2PublicationPreparationRepository.BeginValidationCommand(
            new BimLwV2AttemptClaim(81L, 71L, 4L, sha('f')),
            "worker-1",
            attemptTarget(),
            new ArtifactStorePort.V2BatchHandle("bimbatch_" + sha('a')),
            new ArtifactStorePort.V2AttemptHandle("bimattempt_" + sha('b')),
            new ArtifactStorePort.V2IdempotencyKey("bimcmd_" + sha('d'))
        );
    }

    private static BimLwV2PublicationPreparationRepository.PrepareVisualPublicationCommand
    prepareCommand(BimLwV2PublicationPreparationRepository.TargetScope scope) {
        BimLwV2PublicationEvidenceGate.ValidatedManifest validated =
            validatedManifest(scope);
        ArtifactStorePort.V2ManifestSealCommand seal = validated.sealCommand();
        ArtifactStorePort.V2ArtifactBatch sealedBatch = new ArtifactStorePort
            .V2ArtifactBatch(
                seal.batchHandle(),
                seal.attemptHandle(),
                manifestEvidence(validated.manifest()),
                seal.payloadStage().businessArtifacts()
            );
        return new BimLwV2PublicationPreparationRepository
            .PrepareVisualPublicationCommand(
                new BimLwV2AttemptClaim(81L, 71L, 4L, sha('f')),
                "worker-1",
                attemptTarget(),
                validated,
                sealedBatch
            );
    }

    private static BimLwV2PublicationEvidenceGate.ValidatedManifest
    validatedManifest(
        BimLwV2PublicationPreparationRepository.TargetScope scope
    ) {
        ArtifactStorePort.V2PayloadStageResult stage = payloadStage();
        BimLwV2ManifestBinder.BoundUnvalidatedManifest bound =
            new BimLwV2ManifestBinder().bind(
                new BimLwV2ManifestBinder.CanonicalTarget(
                    Long.toString(scope.projectId()),
                    Long.toString(scope.modelId()),
                    scope.canonicalAssetUuid(),
                    Long.toString(scope.fileId()),
                    Long.toString(scope.revisionId()),
                    Long.toString(scope.sourceObjectVersionId()),
                    Long.toString(scope.sourceStorageObjectId()),
                    scope.sourcePhysicalObjectVersionId(),
                    scope.sourceChecksum(),
                    scope.sourceSizeBytes()
                ),
                new BimLwV2ManifestBinder.DesiredTarget(
                    BimProfile.BIM_VIEW,
                    scope.packageSchemaVersion(),
                    "THAT_OPEN_FRAGMENTS",
                    "2.4.0",
                    "worker-build-1",
                    sha('c')
                ),
                verifiedCandidate(scope),
                stage
            );
        BimArtifactSemanticValidator.ValidationResult semantic = mock(
            BimArtifactSemanticValidator.ValidationResult.class
        );
        EnumMap<
            BimArtifactPayloadSlot,
            BimArtifactSemanticValidator.PayloadEvidence
        > payloads = new EnumMap<>(BimArtifactPayloadSlot.class);
        bound.manifest().payloads().forEach(payload -> payloads.put(
            payload.slot(),
            new BimArtifactSemanticValidator.PayloadEvidence(
                payload.checksum(),
                payload.sizeBytes(),
                payload.mimeType()
            )
        ));
        ComponentProjectionSeed seed = new ComponentProjectionSeed(
            bound.manifest().artifactSetDigest(),
            new ComponentProjectionSeed.PayloadDigests(
                payload(bound.manifest(), BimArtifactPayloadSlot.COMPONENT_INDEX)
                    .checksum(),
                payload(bound.manifest(), BimArtifactPayloadSlot.PROPERTIES)
                    .checksum(),
                payload(bound.manifest(), BimArtifactPayloadSlot.RELATIONS)
                    .checksum()
            ),
            List.of(new ComponentProjectionSeed.Component(
                1L,
                "ifc-guid-1",
                "外墙",
                "IfcWall",
                "200mm",
                "1F"
            ))
        );
        when(semantic.artifactSetDigest()).thenReturn(
            bound.manifest().artifactSetDigest()
        );
        when(semantic.componentCount()).thenReturn(1);
        when(semantic.payloads()).thenReturn(Map.copyOf(payloads));
        when(semantic.projectionSeed()).thenReturn(seed);
        return new BimLwV2PublicationEvidenceGate().accept(bound, semantic);
    }

    private static VerifiedBimArtifactPackage verifiedCandidate(
        BimLwV2PublicationPreparationRepository.TargetScope scope
    ) {
        return new VerifiedBimArtifactPackage(
            "bim-lw-artifact-set/1",
            BimProfile.BIM_VIEW,
            "CANDIDATE_UNBOUND",
            new VerifiedBimArtifactPackage.VerifiedManifest(sha('9'), 900L),
            new VerifiedBimArtifactPackage.VerifiedSource(
                "IFC",
                "IFC4",
                scope.sourceChecksum(),
                scope.sourceSizeBytes()
            ),
            new VerifiedBimArtifactPackage.VerifiedConverter(
                "THAT_OPEN_FRAGMENTS",
                "2.4.0",
                "0.0.66",
                "worker-build-1"
            ),
            new VerifiedBimArtifactPackage.VerifiedConfig(sha('c')),
            new VerifiedBimArtifactPackage.VerifiedComponentCoverage(
                true,
                1L,
                1L,
                1L,
                0L,
                "NONE",
                "COMPONENT_INDEX"
            ),
            BimArtifactPayloadSlot.requiredSlots().stream()
                .map(slot -> new VerifiedBimArtifactPackage.VerifiedArtifact(
                    BimOutputSlot.valueOf(slot.name()),
                    slot.defaultFileName(),
                    slot.defaultMimeType(),
                    slotChecksum(slot),
                    1_000L + slot.ordinal()
                ))
                .toList()
        );
    }

    private static ArtifactStorePort.V2PayloadStageResult payloadStage() {
        EnumMap<BimOutputSlot, ArtifactStorePort.V2StagedArtifact> artifacts =
            new EnumMap<>(BimOutputSlot.class);
        for (BimArtifactPayloadSlot slot : BimArtifactPayloadSlot.requiredSlots()) {
            BimOutputSlot outputSlot = BimOutputSlot.valueOf(slot.name());
            artifacts.put(outputSlot, new ArtifactStorePort.V2StagedArtifact(
                new ArtifactStorePort.V2ArtifactHandle(
                    "bimart_" + operationDigest(outputSlot)
                ),
                slotChecksum(slot),
                slot.defaultMimeType(),
                1_000L + slot.ordinal()
            ));
        }
        return new ArtifactStorePort.V2PayloadStageResult(
            new ArtifactStorePort.V2BatchHandle("bimbatch_" + sha('a')),
            new ArtifactStorePort.V2AttemptHandle("bimattempt_" + sha('b')),
            new ArtifactStorePort.V2IdempotencyKey("bimcmd_" + sha('d')),
            true,
            Map.copyOf(artifacts)
        );
    }

    private static ArtifactStorePort.V2StagedArtifact manifestEvidence(
        BimArtifactManifestV2 manifest
    ) {
        byte[] bytes;
        try {
            bytes = new ObjectMapper().writeValueAsBytes(manifest);
        } catch (JsonProcessingException failure) {
            throw new AssertionError(failure);
        }
        return new ArtifactStorePort.V2StagedArtifact(
            new ArtifactStorePort.V2ArtifactHandle(
                "bimart_" + operationDigest(BimOutputSlot.MANIFEST)
            ),
            sha256(bytes),
            "application/json",
            bytes.length
        );
    }

    private static String slotChecksum(BimArtifactPayloadSlot slot) {
        return sha(Character.forDigit(slot.ordinal() + 1, 16));
    }

    private static String operationDigest(BimOutputSlot slot) {
        return sha256((
            "BIM_LW_ARTIFACT_V2_SLOT\u0000"
                + "bimbatch_" + sha('a') + "\u0000"
                + "bimattempt_" + sha('b') + "\u0000"
                + slot.name() + "\u0000"
                + "bimcmd_" + sha('d')
        ).getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(bytes)
            );
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static BimArtifactManifestV2 legacyManifest(
        BimLwV2PublicationPreparationRepository.TargetScope scope
    ) {
        List<BimArtifactManifestV2.Payload> payloads = new ArrayList<>();
        int index = 1;
        for (BimArtifactPayloadSlot slot : BimArtifactPayloadSlot.requiredSlots()) {
            char digest = Character.forDigit(index, 16);
            payloads.add(new BimArtifactManifestV2.Payload(
                slot,
                "bimart_" + sha(digest),
                sha(digest),
                100L + index,
                slot.defaultMimeType(),
                true
            ));
            index++;
        }
        BimArtifactManifestV2 unsigned = new BimArtifactManifestV2(
            BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION,
            new BimArtifactManifestV2.Binding(
                Long.toString(scope.projectId()),
                Long.toString(scope.modelId()),
                scope.canonicalAssetUuid(),
                Long.toString(scope.fileId()),
                Long.toString(scope.revisionId())
            ),
            new BimArtifactManifestV2.Source(
                Long.toString(scope.sourceObjectVersionId()),
                Long.toString(scope.sourceStorageObjectId()),
                scope.sourcePhysicalObjectVersionId(),
                scope.sourceChecksum(),
                scope.sourceSizeBytes()
            ),
            new BimArtifactManifestV2.Converter(
                "THAT_OPEN_FRAGMENTS",
                "2.4.0",
                "worker-build-1"
            ),
            sha('c'),
            payloads,
            sha('0'),
            sha('0'),
            sha('0')
        );
        BimArtifactDigestV3.Digests digests = BimArtifactDigestV3.compute(unsigned);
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

    private static BimArtifactManifestV2.Payload payload(
        BimArtifactManifestV2 manifest,
        BimArtifactPayloadSlot slot
    ) {
        return manifest.payloads().stream()
            .filter(candidate -> candidate.slot() == slot)
            .findFirst()
            .orElseThrow();
    }

    private static List<ArtifactStorePort.V2ResolvedPublicationArtifact>
    resolvedArtifacts(ArtifactStorePort.V2PublicationResolveCommand command) {
        long storageObjectId = 100L;
        List<ArtifactStorePort.V2ResolvedPublicationArtifact> resolved =
            new ArrayList<>();
        for (ArtifactStorePort.V2PublicationArtifactEvidence artifact
            : command.artifacts()) {
            resolved.add(new ArtifactStorePort.V2ResolvedPublicationArtifact(
                artifact.slot(),
                artifact.artifactHandle(),
                storageObjectId++,
                artifact.checksum(),
                artifact.mimeType(),
                artifact.sizeBytes()
            ));
        }
        return List.copyOf(resolved);
    }

    private static BimLwV2PublicationPreparationRepository
        .PreparedArtifactSetSnapshot preparedSnapshot(
            BimLwV2PublicationPreparationRepository.PrepareVisualPublicationCommand command,
            BimLwV2PublicationPreparationRepository.TargetScope scope,
            List<ArtifactStorePort.V2ResolvedPublicationArtifact> resolved,
            boolean corruptFirstSlot
        ) {
        ArtifactStorePort.V2ResolvedPublicationArtifact manifest = resolved.stream()
            .filter(artifact -> artifact.slot() == BimOutputSlot.MANIFEST)
            .findFirst()
            .orElseThrow();
        java.util.EnumMap<
            BimOutputSlot,
            BimLwV2PublicationPreparationRepository.StoredArtifact
        > slots = new java.util.EnumMap<>(BimOutputSlot.class);
        for (ArtifactStorePort.V2ResolvedPublicationArtifact artifact : resolved) {
            if (artifact.slot() == BimOutputSlot.MANIFEST) continue;
            String checksum = corruptFirstSlot && slots.isEmpty()
                ? sha('e')
                : artifact.checksum();
            slots.put(
                artifact.slot(),
                new BimLwV2PublicationPreparationRepository.StoredArtifact(
                    artifact.internalStorageObjectId(),
                    checksum,
                    artifact.mimeType(),
                    artifact.sizeBytes(),
                    "VERIFIED"
                )
            );
        }
        List<BimLwV2PublicationPreparationRepository.StoredProjectionRow> rows =
            command.projectionSeed().components().stream()
                .map(component -> new BimLwV2PublicationPreparationRepository
                    .StoredProjectionRow(
                        component.localId(),
                        command.sourceSystem(),
                        component.sourceStableId(),
                        component.name(),
                        component.category(),
                        component.type(),
                        component.floor(),
                        "UNMAPPED",
                        null
                    ))
                .toList();
        return new BimLwV2PublicationPreparationRepository
            .PreparedArtifactSetSnapshot(
                91L,
                71L,
                81L,
                scope,
                command.manifest().artifactSetDigest(),
                "VALIDATING",
                new BimLwV2PublicationPreparationRepository.StoredArtifact(
                    manifest.internalStorageObjectId(),
                    manifest.checksum(),
                    manifest.mimeType(),
                    manifest.sizeBytes(),
                    "VERIFIED"
                ),
                Map.copyOf(slots),
                new BimLwV2PublicationPreparationRepository.StoredProjection(
                    command.projectionVersion(),
                    command.projectionSeed().artifactSetDigest(),
                    command.projectionSeed().payloadDigests(),
                    rows,
                    "COMPLETE"
                )
            );
    }

    private static void stubLockedPreparation(
        BimLwV2PublicationPreparationRepository.Ledger ledger,
        BimLwV2PublicationPreparationRepository.TargetScope scope,
        BimLwV2PublicationPreparationRepository.JobState job,
        BimLwV2PublicationPreparationRepository.AttemptState attempt,
        BimLwV2PublicationPreparationRepository.PreparedArtifactSetSnapshot existing
    ) {
        when(ledger.readTargetScope(71L)).thenReturn(scope);
        when(ledger.lockJob(71L)).thenReturn(job);
        when(ledger.newestTargetGeneration(scope)).thenReturn(2L);
        when(ledger.lockAttempt(71L, 81L)).thenReturn(attempt);
        when(ledger.lockBatch(71L, 81L)).thenReturn(batchBinding());
        when(ledger.lockPreparedArtifactSet(71L, 81L, scope)).thenReturn(existing);
        if (existing != null) {
            var command = prepareCommand(scope);
            List<BimLwV2PublicationPreparationRepository.PreparedStorageEvidence>
                evidence = preparedStorageEvidence(command, existing);
            java.util.Set<Long> storageIds = preparedStorageIds(existing);
            when(ledger.lockPreparedStorageEvidence(
                batchBinding(),
                storageIds
            )).thenReturn(evidence);
        }
    }

    private static java.util.Set<Long> preparedStorageIds(
        BimLwV2PublicationPreparationRepository.PreparedArtifactSetSnapshot snapshot
    ) {
        java.util.HashSet<Long> ids = new java.util.HashSet<>();
        ids.add(snapshot.manifest().storageObjectId());
        snapshot.slots().values().forEach(slot -> ids.add(slot.storageObjectId()));
        return java.util.Set.copyOf(ids);
    }

    private static List<
        BimLwV2PublicationPreparationRepository.PreparedStorageEvidence
    > preparedStorageEvidence(
        BimLwV2PublicationPreparationRepository.PrepareVisualPublicationCommand command,
        BimLwV2PublicationPreparationRepository.PreparedArtifactSetSnapshot snapshot
    ) {
        Map<BimOutputSlot, ArtifactStorePort.V2PublicationArtifactEvidence> expected =
            command.resolverCommand().artifacts().stream().collect(
                java.util.stream.Collectors.toUnmodifiableMap(
                    ArtifactStorePort.V2PublicationArtifactEvidence::slot,
                    artifact -> artifact
                )
            );
        List<BimLwV2PublicationPreparationRepository.PreparedStorageEvidence>
            rows = new ArrayList<>();
        for (BimOutputSlot slot : ArtifactStorePort.v2PublicationSlots()) {
            BimLwV2PublicationPreparationRepository.StoredArtifact stored =
                slot == BimOutputSlot.MANIFEST
                    ? snapshot.manifest()
                    : snapshot.slots().get(slot);
            ArtifactStorePort.V2PublicationArtifactEvidence artifact =
                expected.get(slot);
            rows.add(new BimLwV2PublicationPreparationRepository
                .PreparedStorageEvidence(
                    stored.storageObjectId(),
                    "MINIO",
                    "BIM_LW_ARTIFACT",
                    "version-" + stored.storageObjectId(),
                    artifact.checksum(),
                    artifact.mimeType(),
                    artifact.sizeBytes(),
                    sha('a'),
                    operationDigest(slot),
                    "OBJECT_STORED",
                    "STAGED",
                    false,
                    true
                ));
        }
        return List.copyOf(rows);
    }

    private static BimLwV2PublicationPreparationRepository.BatchBinding
    batchBinding() {
        return BimLwV2PublicationPreparationRepository.BatchBinding.from(
            beginCommand()
        );
    }

    private static BimLwV2PublicationPreparationRepository.TargetScope scope(
        long projectId
    ) {
        return new BimLwV2PublicationPreparationRepository.TargetScope(
            projectId,
            12L,
            22L,
            "asset-uuid-22",
            32L,
            42L,
            52L,
            62L,
            "physical-v1",
            "BIM_VIEW",
            "bim-lw-artifact-set/3",
            sha('e'),
            1000L,
            "application/octet-stream"
        );
    }

    private static BimLwV2PublicationPreparationRepository.JobState job(
        BimLwV2PublicationPreparationRepository.TargetScope scope,
        String status,
        long generation
    ) {
        return new BimLwV2PublicationPreparationRepository.JobState(
            71L,
            status,
            generation,
            scope,
            new BimLwV2DesiredTarget("worker-build-1", "2.4.0", sha('c'))
        );
    }

    private static BimLwV2PublicationPreparationRepository.AttemptState attempt(
        String status
    ) {
        return attempt(status, true, sha('f'));
    }

    private static BimLwV2PublicationPreparationRepository.AttemptState attempt(
        String status,
        boolean leaseValid,
        String fencingToken
    ) {
        return new BimLwV2PublicationPreparationRepository.AttemptState(
            81L,
            71L,
            status,
            4L,
            fencingToken,
            "worker-1",
            leaseValid,
            "IFC_OPEN_SOURCE",
            attemptTarget()
        );
    }

    private static BimLwV2DesiredTarget attemptTarget() {
        return new BimLwV2DesiredTarget(
            "worker-build-1",
            "2.4.0",
            sha('c'),
            "sha256:" + sha('9')
        );
    }

    private static String sha(char value) {
        return String.valueOf(value).repeat(64);
    }

    private static final class RecordingTransactionRunner implements
        BimLwV2PublicationPreparationRepository.TransactionRunner {

        private boolean rolledBack;

        @Override
        public Object required(java.util.function.Supplier<?> work) {
            try {
                return work.get();
            } catch (RuntimeException error) {
                rolledBack = true;
                throw error;
            }
        }
    }
}
