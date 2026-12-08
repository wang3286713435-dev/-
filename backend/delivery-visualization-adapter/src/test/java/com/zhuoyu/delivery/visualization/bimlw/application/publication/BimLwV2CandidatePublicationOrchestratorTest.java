package com.zhuoyu.delivery.visualization.bimlw.application.publication;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactPayloadSlot;
import com.zhuoyu.delivery.visualization.bimlw.application.binding.BimLwV2AttemptTargetMapper;
import com.zhuoyu.delivery.visualization.bimlw.application.binding.BimLwV2ManifestBinder;
import com.zhuoyu.delivery.visualization.bimlw.application.validation.BimArtifactSemanticValidator;
import com.zhuoyu.delivery.visualization.bimlw.application.validation.BimArtifactValidationException;
import com.zhuoyu.delivery.visualization.bimlw.artifact.BimArtifactPackageReader;
import com.zhuoyu.delivery.visualization.bimlw.artifact.BimArtifactPackageVerificationException;
import com.zhuoyu.delivery.visualization.bimlw.artifact.VerifiedBimArtifactPackage;
import com.zhuoyu.delivery.visualization.bimlw.domain.BimOutputSlot;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationPreparationRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptContext;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptContextRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2DesiredTarget;
import com.zhuoyu.delivery.visualization.bimlw.port.ArtifactStorePort;
import com.zhuoyu.delivery.visualization.bimlw.port.BimLwV2PublicationEvidenceGate;
import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

class BimLwV2CandidatePublicationOrchestratorTest {

    private static final String FENCE = "f".repeat(64);
    private static final String CONFIG = "c".repeat(64);
    private static final String SOURCE = "a".repeat(64);
    private static final String ARTIFACT_DIGEST = "d".repeat(64);
    private static final UUID READY_EVENT =
        UUID.fromString("01234567-89ab-8def-8123-456789abcdef");

    @Test
    void publishesOneCandidateInTheFencedV2Order() {
        Fixture fixture = new Fixture();

        BimLwV2CandidatePublicationOrchestrator.CandidatePublicationResult result =
            fixture.orchestrator.publish(fixture.command);

        assertThat(result.operationIdentity()).isEqualTo(fixture.identity);
        assertThat(result.artifactSetId()).isEqualTo(801L);
        assertThat(result.readyPublication()).isSameAs(fixture.readyPublication);

        InOrder order = inOrder(
            fixture.contextRepository,
            fixture.targetMapper,
            fixture.packageReader,
            fixture.identityFactory,
            fixture.artifactStore,
            fixture.preparationRepository,
            fixture.manifestBinder,
            fixture.semanticValidator,
            fixture.evidenceGate,
            fixture.publicationRepository
        );
        order.verify(fixture.contextRepository)
            .loadForPublication(fixture.claim);
        order.verify(fixture.targetMapper).map(fixture.context);
        order.verify(fixture.contextRepository).assertStillOwned(fixture.claim);
        order.verify(fixture.packageReader).readAndVerify(
            fixture.command.packageRoot(),
            fixture.expectedSource
        );
        order.verify(fixture.contextRepository).assertStillOwned(fixture.claim);
        order.verify(fixture.identityFactory).derive(
            fixture.context,
            fixture.targets,
            fixture.candidate
        );
        order.verify(fixture.contextRepository).assertStillOwned(fixture.claim);
        order.verify(fixture.artifactStore).storeVerifiedBimViewV2(
            fixture.identity.batchHandle(),
            fixture.identity.attemptHandle(),
            fixture.identity.idempotencyKey(),
            fixture.command.packageRoot(),
            fixture.candidate
        );
        order.verify(fixture.contextRepository).assertStillOwned(fixture.claim);
        order.verify(fixture.preparationRepository).beginValidation(any());
        order.verify(fixture.contextRepository).assertStillOwned(fixture.claim);
        order.verify(fixture.manifestBinder).bind(
            fixture.targets.canonicalTarget(),
            fixture.targets.desiredTarget(),
            fixture.candidate,
            fixture.payloadStage
        );
        order.verify(fixture.semanticValidator).validate(
            eq(fixture.bound.manifest()),
            eq(fixture.targets.expectedTarget()),
            any(),
            any()
        );
        order.verify(fixture.evidenceGate).accept(
            fixture.bound,
            fixture.semanticEvidence
        );
        order.verify(fixture.contextRepository).assertStillOwned(fixture.claim);
        order.verify(fixture.artifactStore).sealVerifiedBimViewV2(
            fixture.sealCommand
        );
        order.verify(fixture.contextRepository).assertStillOwned(fixture.claim);
        order.verify(fixture.preparationRepository)
            .prepareVisualPublication(any());
        order.verify(fixture.contextRepository).assertStillOwned(fixture.claim);
        order.verify(fixture.artifactStore).publishV2(any());
        order.verify(fixture.contextRepository).assertStillOwned(fixture.claim);
        order.verify(fixture.publicationRepository).publishVisualReady(any());

        ArgumentCaptor<BimLwV2PublicationRepository.PublishReadyCommand>
            readyCommand = ArgumentCaptor.forClass(
                BimLwV2PublicationRepository.PublishReadyCommand.class
            );
        org.mockito.Mockito.verify(fixture.publicationRepository)
            .publishVisualReady(readyCommand.capture());
        assertThat(readyCommand.getValue()).isEqualTo(
            new BimLwV2PublicationRepository.PublishReadyCommand(
                801L,
                fixture.claim.attemptId(),
                fixture.claim.leaseEpoch(),
                fixture.claim.fencingToken(),
                READY_EVENT.toString(),
                fixture.identity.idempotencyKey().value()
            )
        );
    }

    @Test
    void macReadyTransactionUsesTheHostSlotRatherThanReenteringTheWorkerLeaseGate() {
        Fixture fixture = new Fixture();
        var expected = new BimLwV2PublicationRepository.ExactPendingIdentity(fixture.claim.jobId(),
            2, 3, 4, 5, 6, 7, 8, "fixture-version", SOURCE, 12, 1);
        var insideSql = new AtomicBoolean();
        var hostChecks = new AtomicInteger();
        var ordinaryChecks = new AtomicInteger();
        var command = new BimLwV2CandidatePublicationOrchestrator.Command(fixture.claim, fixture.command.leaseOwner(),
            fixture.command.packageRoot(), fixture.command.fragmentsProbe(), () -> {
                assertThat(insideSql.get()).isFalse();
                ordinaryChecks.incrementAndGet();
            });
        when(fixture.publicationRepository.publishExactMacReady(any(), eq(expected), eq(fixture.claim), any()))
            .thenAnswer(invocation -> {
                insideSql.set(true);
                try {
                    invocation.<com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptOwnershipProbe>
                        getArgument(3).assertOwned();
                } finally {
                    insideSql.set(false);
                }
                return fixture.readyPublication;
            });

        assertThat(fixture.orchestrator.publishMac(command, expected, hostChecks::incrementAndGet).readyPublication())
            .isSameAs(fixture.readyPublication);
        assertThat(hostChecks.get()).isEqualTo(1);
        assertThat(ordinaryChecks.get()).isPositive();
        verify(fixture.publicationRepository, never()).publishVisualReady(any());
    }

    @Test
    void rejectsAMismatchedCandidateBeforeStagingAnyPayload() {
        Fixture fixture = new Fixture();
        when(fixture.candidate.config()).thenReturn(
            new VerifiedBimArtifactPackage.VerifiedConfig("e".repeat(64))
        );

        assertThatThrownBy(() -> fixture.orchestrator.publish(fixture.command))
            .isInstanceOf(BimLwV2PublicationException.class)
            .satisfies(failure -> {
                BimLwV2PublicationException typed =
                    (BimLwV2PublicationException) failure;
                assertThat(typed.disposition()).isEqualTo(
                    BimLwV2PublicationException.Disposition.FINAL
                );
                assertThat(typed.code()).isEqualTo(
                    "BIM_LW_PUBLICATION_CANDIDATE_REJECTED"
                );
            })
            .hasRootCauseMessage(
                "candidate config does not match desired target"
            );

        verify(fixture.artifactStore, never())
            .storeVerifiedBimViewV2(any(), any(), any(), any(), any());
        verify(fixture.preparationRepository, never())
            .beginValidation(any());
    }

    @Test
    void classifiesMalformedCandidatePackageAsFinal() {
        Fixture fixture = new Fixture();
        when(fixture.packageReader.readAndVerify(any(), any())).thenThrow(
            new BimArtifactPackageVerificationException(
                "BIM_ARTIFACT_MANIFEST_INVALID",
                "untrusted detail"
            )
        );

        assertThatThrownBy(() -> fixture.orchestrator.publish(fixture.command))
            .isInstanceOf(BimLwV2PublicationException.class)
            .extracting("code", "disposition")
            .containsExactly(
                "BIM_LW_PUBLICATION_CANDIDATE_REJECTED",
                BimLwV2PublicationException.Disposition.FINAL
            );
    }

    @Test
    void keepsCandidatePackageReadFailureRetryable() {
        Fixture fixture = new Fixture();
        when(fixture.packageReader.readAndVerify(any(), any())).thenThrow(
            new BimArtifactPackageVerificationException(
                "BIM_ARTIFACT_PACKAGE_READ_FAILED",
                "untrusted detail"
            )
        );

        assertThatThrownBy(() -> fixture.orchestrator.publish(fixture.command))
            .isInstanceOf(BimLwV2PublicationException.class)
            .extracting("code", "disposition")
            .containsExactly(
                "BIM_LW_PUBLICATION_OWNED_FAILURE",
                BimLwV2PublicationException.Disposition.RETRYABLE
            );
    }

    @Test
    void keepsCandidateRootIoFailureRetryable() {
        Fixture fixture = new Fixture();
        when(fixture.packageReader.readAndVerify(any(), any())).thenThrow(
            new BimArtifactPackageVerificationException(
                "BIM_ARTIFACT_ROOT_INVALID",
                "untrusted detail"
            )
        );

        assertThatThrownBy(() -> fixture.orchestrator.publish(fixture.command))
            .isInstanceOf(BimLwV2PublicationException.class)
            .extracting("code", "disposition")
            .containsExactly(
                "BIM_LW_PUBLICATION_OWNED_FAILURE",
                BimLwV2PublicationException.Disposition.RETRYABLE
            );
    }

    @Test
    void classifiesSemanticChecksumMismatchAsFinal() {
        Fixture fixture = new Fixture();
        when(fixture.semanticValidator.validate(any(), any(), any(), any()))
            .thenThrow(new BimArtifactValidationException(
                "BIM_LW_PAYLOAD_CHECKSUM_MISMATCH"
            ));

        assertThatThrownBy(() -> fixture.orchestrator.publish(fixture.command))
            .isInstanceOf(BimLwV2PublicationException.class)
            .extracting("code", "disposition")
            .containsExactly(
                "BIM_LW_PUBLICATION_CANDIDATE_REJECTED",
                BimLwV2PublicationException.Disposition.FINAL
            );
    }

    @Test
    void keepsSemanticPayloadReadFailureRetryable() {
        Fixture fixture = new Fixture();
        when(fixture.semanticValidator.validate(any(), any(), any(), any()))
            .thenThrow(new BimArtifactValidationException(
                "BIM_LW_PAYLOAD_READ_FAILED"
            ));

        assertThatThrownBy(() -> fixture.orchestrator.publish(fixture.command))
            .isInstanceOf(BimLwV2PublicationException.class)
            .extracting("code", "disposition")
            .containsExactly(
                "BIM_LW_PUBLICATION_OWNED_FAILURE",
                BimLwV2PublicationException.Disposition.RETRYABLE
            );
    }

    @Test
    void keepsFragmentsProbeInfrastructureFailureRetryable() {
        Fixture fixture = new Fixture();
        when(fixture.semanticValidator.validate(any(), any(), any(), any()))
            .thenThrow(new BimArtifactValidationException(
                "BIM_LW_FRAGMENTS_PROBE_FAILED",
                new IllegalStateException("untrusted probe detail")
            ));

        assertThatThrownBy(() -> fixture.orchestrator.publish(fixture.command))
            .isInstanceOf(BimLwV2PublicationException.class)
            .extracting("code", "disposition")
            .containsExactly(
                "BIM_LW_PUBLICATION_OWNED_FAILURE",
                BimLwV2PublicationException.Disposition.RETRYABLE
            );
    }

    @Test
    void preservesOwnershipLossWrappedBySemanticValidation() {
        Fixture fixture = new Fixture();
        BimLwV2PublicationException ownershipLost =
            BimLwV2PublicationException.ownershipLost(
                new IllegalStateException("untrusted lease detail")
            );
        when(fixture.semanticValidator.validate(any(), any(), any(), any()))
            .thenThrow(new BimArtifactValidationException(
                "BIM_LW_PAYLOAD_READ_FAILED",
                ownershipLost
            ));

        assertThatThrownBy(() -> fixture.orchestrator.publish(fixture.command))
            .isSameAs(ownershipLost)
            .extracting("ownershipLost")
            .isEqualTo(true);
    }

    @Test
    void doesNotTrustANestedNonOwnershipPublicationClassification() {
        Fixture fixture = new Fixture();
        BimLwV2PublicationException forgedOutcome =
            BimLwV2PublicationException.outcomeUnknown(
                new IllegalStateException("untrusted nested classification")
            );
        when(fixture.semanticValidator.validate(any(), any(), any(), any()))
            .thenThrow(new BimArtifactValidationException(
                "BIM_LW_PAYLOAD_READ_FAILED",
                forgedOutcome
            ));

        assertThatThrownBy(() -> fixture.orchestrator.publish(fixture.command))
            .isInstanceOf(BimLwV2PublicationException.class)
            .isNotSameAs(forgedOutcome)
            .extracting("boundary", "disposition", "ownershipLost")
            .containsExactly(
                BimLwV2PublicationException.Boundary.OWNED_FAILURE,
                BimLwV2PublicationException.Disposition.RETRYABLE,
                false
            );
    }

    @Test
    void classifiesEvidenceMismatchAsFinal() {
        Fixture fixture = new Fixture();
        when(fixture.evidenceGate.accept(any(), any())).thenThrow(
            new IllegalArgumentException("untrusted mismatch detail")
        );

        assertThatThrownBy(() -> fixture.orchestrator.publish(fixture.command))
            .isInstanceOf(BimLwV2PublicationException.class)
            .extracting("code", "disposition")
            .containsExactly(
                "BIM_LW_PUBLICATION_CANDIDATE_REJECTED",
                BimLwV2PublicationException.Disposition.FINAL
            );
    }

    @Test
    void classifiesManifestBindingMismatchAsFinal() {
        Fixture fixture = new Fixture();
        when(fixture.manifestBinder.bind(any(), any(), any(), any())).thenThrow(
            new IllegalArgumentException("untrusted binding detail")
        );

        assertThatThrownBy(() -> fixture.orchestrator.publish(fixture.command))
            .isInstanceOf(BimLwV2PublicationException.class)
            .extracting("code", "disposition")
            .containsExactly(
                "BIM_LW_PUBLICATION_CANDIDATE_REJECTED",
                BimLwV2PublicationException.Disposition.FINAL
            );
    }

    @Test
    void keepsStorageStageFailureRetryable() {
        Fixture fixture = new Fixture();
        when(fixture.artifactStore.storeVerifiedBimViewV2(
            any(), any(), any(), any(), any()
        )).thenThrow(new IllegalStateException("temporary object-store failure"));

        assertThatThrownBy(() -> fixture.orchestrator.publish(fixture.command))
            .isInstanceOf(BimLwV2PublicationException.class)
            .extracting("code", "disposition")
            .containsExactly(
                "BIM_LW_PUBLICATION_OWNED_FAILURE",
                BimLwV2PublicationException.Disposition.RETRYABLE
            );
    }

    @Test
    void rechecksOwnershipAroundEveryStagedPayloadAndFragmentsProbe() {
        Fixture fixture = new Fixture();
        AtomicInteger ownershipChecks = new AtomicInteger();
        AtomicInteger payloadChecks = new AtomicInteger();
        AtomicInteger probeChecks = new AtomicInteger();
        doAnswer(invocation -> {
            ownershipChecks.incrementAndGet();
            return null;
        }).when(fixture.contextRepository).assertStillOwned(fixture.claim);

        ArtifactStorePort.V2StagedArtifact staged =
            new ArtifactStorePort.V2StagedArtifact(
                new ArtifactStorePort.V2ArtifactHandle(
                    "bimart_" + "4".repeat(64)
                ),
                "5".repeat(64),
                "image/png",
                1L
            );
        when(fixture.payloadStage.businessArtifacts()).thenReturn(
            Map.of(BimOutputSlot.THUMBNAIL_IMAGE, staged)
        );
        when(fixture.artifactStore.openStagedV2Payload(any())).thenReturn(
            new ArtifactStorePort.V2PayloadContent(
                new ByteArrayInputStream(new byte[] {1}),
                staged.checksum(),
                staged.mimeType(),
                staged.sizeBytes()
            )
        );
        BimArtifactManifestV2.Payload payload =
            new BimArtifactManifestV2.Payload(
                BimArtifactPayloadSlot.THUMBNAIL_IMAGE,
                staged.handle().value(),
                staged.checksum(),
                staged.sizeBytes(),
                staged.mimeType(),
                true
            );
        when(fixture.semanticValidator.validate(any(), any(), any(), any()))
            .thenAnswer(invocation -> {
                BimArtifactSemanticValidator.PayloadReader reader =
                    invocation.getArgument(2);
                BimArtifactSemanticValidator.FragmentsProbe probe =
                    invocation.getArgument(3);
                int beforePayload = ownershipChecks.get();
                reader.open(payload).inputStream().close();
                payloadChecks.set(ownershipChecks.get() - beforePayload);
                int beforeProbe = ownershipChecks.get();
                probe.inspect(new BimArtifactSemanticValidator.FragmentsSnapshot(
                    Path.of("/tmp/candidate.frag"),
                    "6".repeat(64),
                    1L
                ));
                probeChecks.set(ownershipChecks.get() - beforeProbe);
                return fixture.semanticEvidence;
            });

        fixture.orchestrator.publish(fixture.command);

        assertThat(payloadChecks).hasValue(2);
        assertThat(probeChecks).hasValue(2);
    }

    @Test
    void classifiesExternalOwnershipLossBeforePublishAsOwnedFailure() {
        Fixture fixture = new Fixture();
        RuntimeException ownershipLost = new IllegalStateException(
            "heartbeat lost at /private/attempt"
        );
        var command = new BimLwV2CandidatePublicationOrchestrator.Command(
            fixture.claim,
            "worker-secret",
            fixture.command.packageRoot(),
            fixture.command.fragmentsProbe(),
            () -> {
                throw ownershipLost;
            }
        );

        assertThatThrownBy(() -> fixture.orchestrator.publish(command))
            .isInstanceOf(BimLwV2PublicationException.class)
            .extracting("boundary", "ownershipLost", "cause")
            .containsExactly(
                BimLwV2PublicationException.Boundary.OWNED_FAILURE,
                true,
                ownershipLost
            );
        verify(fixture.packageReader, never()).readAndVerify(any(), any());
        assertThat(command.toString())
            .doesNotContain("worker-secret")
            .doesNotContain("/candidate");
    }

    @Test
    void classifiesRepositoryOwnershipFailureWithoutInvitingAFailureWrite() {
        Fixture fixture = new Fixture();
        doThrow(new IllegalStateException("lease expired at /private/path"))
            .when(fixture.contextRepository)
            .assertStillOwned(fixture.claim);

        assertThatThrownBy(() -> fixture.orchestrator.publish(fixture.command))
            .isInstanceOf(BimLwV2PublicationException.class)
            .extracting("boundary", "ownershipLost")
            .containsExactly(
                BimLwV2PublicationException.Boundary.OWNED_FAILURE,
                true
            );
        verify(fixture.packageReader, never()).readAndVerify(any(), any());
    }

    @Test
    void classifiesOwnershipLossAfterPublishCallAsOutcomeUnknown() {
        Fixture fixture = new Fixture();
        AtomicBoolean crossedPublish = new AtomicBoolean();
        when(fixture.artifactStore.publishV2(any())).thenAnswer(invocation -> {
            crossedPublish.set(true);
            return fixture.publishedResult;
        });
        var command = new BimLwV2CandidatePublicationOrchestrator.Command(
            fixture.claim,
            "worker-a",
            fixture.command.packageRoot(),
            fixture.command.fragmentsProbe(),
            () -> {
                if (crossedPublish.get()) {
                    throw new IllegalStateException("heartbeat lost");
                }
            }
        );

        assertThatThrownBy(() -> fixture.orchestrator.publish(command))
            .isInstanceOf(BimLwV2PublicationException.class)
            .extracting("boundary")
            .isEqualTo(
                BimLwV2PublicationException.Boundary.OUTCOME_UNKNOWN
            );
        verify(fixture.publicationRepository, never())
            .publishVisualReady(any());
    }

    @ParameterizedTest
    @EnumSource(FailurePoint.class)
    void stopsAtTheFailedBoundaryAndNeverForgesReady(FailurePoint point) {
        Fixture fixture = new Fixture();
        RuntimeException failure = new IllegalStateException(
            "simulated " + point
        );
        point.fail(fixture, failure);

        assertThatThrownBy(() -> fixture.orchestrator.publish(fixture.command))
            .isInstanceOf(BimLwV2PublicationException.class)
            .extracting("boundary", "cause")
            .containsExactly(point.boundary(), failure);

        point.verifyNoLaterBoundary(fixture);
    }

    private enum FailurePoint {
        STAGE {
            @Override
            void fail(Fixture fixture, RuntimeException failure) {
                when(fixture.artifactStore.storeVerifiedBimViewV2(
                    any(), any(), any(), any(), any()
                )).thenThrow(failure);
            }

            @Override
            void verifyNoLaterBoundary(Fixture fixture) {
                verify(fixture.artifactStore, never())
                    .sealVerifiedBimViewV2(any());
                verify(fixture.preparationRepository, never())
                    .prepareVisualPublication(any());
                verify(fixture.artifactStore, never()).publishV2(any());
                verify(fixture.publicationRepository, never())
                    .publishVisualReady(any());
            }
        },
        SEAL {
            @Override
            void fail(Fixture fixture, RuntimeException failure) {
                when(fixture.artifactStore.sealVerifiedBimViewV2(any()))
                    .thenThrow(failure);
            }

            @Override
            void verifyNoLaterBoundary(Fixture fixture) {
                verify(fixture.preparationRepository, never())
                    .prepareVisualPublication(any());
                verify(fixture.artifactStore, never()).publishV2(any());
                verify(fixture.publicationRepository, never())
                    .publishVisualReady(any());
            }
        },
        PREPARE {
            @Override
            void fail(Fixture fixture, RuntimeException failure) {
                when(fixture.preparationRepository
                    .prepareVisualPublication(any())).thenThrow(failure);
            }

            @Override
            void verifyNoLaterBoundary(Fixture fixture) {
                verify(fixture.artifactStore, never()).publishV2(any());
                verify(fixture.publicationRepository, never())
                    .publishVisualReady(any());
            }
        },
        PUBLISH {
            @Override
            void fail(Fixture fixture, RuntimeException failure) {
                when(fixture.artifactStore.publishV2(any()))
                    .thenThrow(failure);
            }

            @Override
            void verifyNoLaterBoundary(Fixture fixture) {
                verify(fixture.publicationRepository, never())
                    .publishVisualReady(any());
            }
        },
        READY {
            @Override
            void fail(Fixture fixture, RuntimeException failure) {
                when(fixture.publicationRepository.publishVisualReady(any()))
                    .thenThrow(failure);
            }

            @Override
            void verifyNoLaterBoundary(Fixture fixture) {
                verify(fixture.publicationRepository)
                    .publishVisualReady(any());
            }
        };

        abstract void fail(Fixture fixture, RuntimeException failure);

        abstract void verifyNoLaterBoundary(Fixture fixture);

        BimLwV2PublicationException.Boundary boundary() {
            return switch (this) {
                case PUBLISH, READY ->
                    BimLwV2PublicationException.Boundary.OUTCOME_UNKNOWN;
                case STAGE, SEAL, PREPARE ->
                    BimLwV2PublicationException.Boundary.OWNED_FAILURE;
            };
        }
    }

    private static final class Fixture {

        private final BimLwV2AttemptContextRepository contextRepository =
            mock(BimLwV2AttemptContextRepository.class);
        private final BimLwV2AttemptTargetMapper targetMapper =
            mock(BimLwV2AttemptTargetMapper.class);
        private final BimArtifactPackageReader packageReader =
            mock(BimArtifactPackageReader.class);
        private final BimLwV2OperationIdentityFactory identityFactory =
            mock(BimLwV2OperationIdentityFactory.class);
        private final ArtifactStorePort artifactStore = mock(
            ArtifactStorePort.class
        );
        private final BimLwV2PublicationPreparationRepository
            preparationRepository = mock(
                BimLwV2PublicationPreparationRepository.class
            );
        private final BimLwV2ManifestBinder manifestBinder =
            mock(BimLwV2ManifestBinder.class);
        private final BimArtifactSemanticValidator semanticValidator =
            mock(BimArtifactSemanticValidator.class);
        private final BimLwV2PublicationEvidenceGate evidenceGate =
            mock(BimLwV2PublicationEvidenceGate.class);
        private final BimLwV2PublicationRepository publicationRepository =
            mock(BimLwV2PublicationRepository.class);

        private final BimLwV2AttemptClaim claim = new BimLwV2AttemptClaim(
            701L,
            501L,
            3L,
            FENCE
        );
        private final BimLwV2AttemptContext context = context();
        private final BimLwV2AttemptTargetMapper.MappedTargets targets =
            new BimLwV2AttemptTargetMapper().map(context);
        private final VerifiedBimArtifactPackage candidate = mock(
            VerifiedBimArtifactPackage.class
        );
        private final com.zhuoyu.delivery.visualization.bimlw.artifact
            .BimArtifactExpectedSource expectedSource =
                new com.zhuoyu.delivery.visualization.bimlw.artifact
                    .BimArtifactExpectedSource(SOURCE, 1024L);
        private final BimLwV2OperationIdentityFactory.OperationIdentity identity =
            new BimLwV2OperationIdentityFactory.OperationIdentity(
                new ArtifactStorePort.V2BatchHandle(
                    "bimbatch_" + "1".repeat(64)
                ),
                new ArtifactStorePort.V2AttemptHandle(
                    "bimattempt_" + "2".repeat(64)
                ),
                new ArtifactStorePort.V2IdempotencyKey(
                    "bimcmd_" + "3".repeat(64)
                ),
                READY_EVENT
            );
        private final ArtifactStorePort.V2PayloadStageResult payloadStage =
            mock(ArtifactStorePort.V2PayloadStageResult.class);
        private final BimLwV2ManifestBinder.BoundUnvalidatedManifest bound =
            mock(BimLwV2ManifestBinder.BoundUnvalidatedManifest.class);
        private final BimArtifactSemanticValidator.ValidationResult
            semanticEvidence = mock(
                BimArtifactSemanticValidator.ValidationResult.class
            );
        private final BimLwV2PublicationEvidenceGate.ValidatedManifest
            validatedManifest = mock(
                BimLwV2PublicationEvidenceGate.ValidatedManifest.class
            );
        private final ArtifactStorePort.V2ManifestSealCommand sealCommand =
            mock(ArtifactStorePort.V2ManifestSealCommand.class);
        private final ArtifactStorePort.V2ArtifactBatch sealedBatch =
            mock(ArtifactStorePort.V2ArtifactBatch.class);
        private final ArtifactStorePort.V2BatchResult sealedResult =
            mock(ArtifactStorePort.V2BatchResult.class);
        private final ArtifactStorePort.V2BatchResult publishedResult =
            mock(ArtifactStorePort.V2BatchResult.class);
        private final BimLwV2PublicationRepository.PublicationResult
            readyPublication = new BimLwV2PublicationRepository.PublicationResult(
                901L,
                801L,
                null,
                1L
            );
        private final BimLwV2CandidatePublicationOrchestrator.Command command =
            new BimLwV2CandidatePublicationOrchestrator.Command(
                claim,
                "canary-worker-1",
                Path.of("/candidate/package"),
                snapshot -> mock(
                    BimArtifactSemanticValidator.FragmentsProbeResult.class
                )
            );
        private final BimLwV2CandidatePublicationOrchestrator orchestrator;

        private Fixture() {
            BimArtifactManifestV2 manifest = mock(BimArtifactManifestV2.class);
            when(contextRepository.loadForPublication(claim)).thenReturn(context);
            when(targetMapper.map(context)).thenReturn(targets);
            when(packageReader.readAndVerify(
                command.packageRoot(),
                expectedSource
            )).thenReturn(candidate);
            when(candidate.profile()).thenReturn(
                com.zhuoyu.delivery.shared.contract.bimlw.BimProfile.BIM_VIEW
            );
            when(candidate.manifestSchemaVersion()).thenReturn(
                "bim-lw-artifact-set/1"
            );
            when(candidate.converter()).thenReturn(
                new VerifiedBimArtifactPackage.VerifiedConverter(
                    targets.desiredTarget().converterName(),
                    targets.desiredTarget().converterVersion(),
                    "0.0.77",
                    targets.desiredTarget().workerBuildId()
                )
            );
            when(candidate.config()).thenReturn(
                new VerifiedBimArtifactPackage.VerifiedConfig(CONFIG)
            );
            when(identityFactory.derive(context, targets, candidate))
                .thenReturn(identity);
            when(payloadStage.batchHandle()).thenReturn(identity.batchHandle());
            when(payloadStage.attemptHandle()).thenReturn(identity.attemptHandle());
            when(payloadStage.idempotencyKey())
                .thenReturn(identity.idempotencyKey());
            when(artifactStore.storeVerifiedBimViewV2(
                identity.batchHandle(),
                identity.attemptHandle(),
                identity.idempotencyKey(),
                command.packageRoot(),
                candidate
            )).thenReturn(payloadStage);
            when(bound.manifest()).thenReturn(manifest);
            when(manifestBinder.bind(
                targets.canonicalTarget(),
                targets.desiredTarget(),
                candidate,
                payloadStage
            )).thenReturn(bound);
            when(semanticValidator.validate(
                org.mockito.ArgumentMatchers.same(manifest),
                org.mockito.ArgumentMatchers.eq(targets.expectedTarget()),
                any(),
                any()
            )).thenReturn(semanticEvidence);
            when(evidenceGate.accept(bound, semanticEvidence))
                .thenReturn(validatedManifest);
            when(validatedManifest.sealCommand()).thenReturn(sealCommand);
            when(sealCommand.batchHandle()).thenReturn(identity.batchHandle());
            when(sealCommand.attemptHandle())
                .thenReturn(identity.attemptHandle());
            when(sealCommand.idempotencyKey())
                .thenReturn(identity.idempotencyKey());
            when(sealCommand.manifest()).thenReturn(manifest);
            when(artifactStore.sealVerifiedBimViewV2(sealCommand))
                .thenReturn(sealedResult);
            when(sealedResult.batchHandle()).thenReturn(identity.batchHandle());
            when(sealedResult.attemptHandle())
                .thenReturn(identity.attemptHandle());
            when(sealedResult.state())
                .thenReturn(ArtifactStorePort.V2BatchState.STAGED);
            when(sealedResult.artifactBatch()).thenReturn(sealedBatch);
            when(sealedBatch.batchHandle()).thenReturn(identity.batchHandle());
            when(sealedBatch.attemptHandle())
                .thenReturn(identity.attemptHandle());
            when(preparationRepository.prepareVisualPublication(any()))
                .thenReturn(
                    new BimLwV2PublicationPreparationRepository
                        .PreparationResult(801L, ARTIFACT_DIGEST, true)
                );
            when(artifactStore.publishV2(any())).thenReturn(publishedResult);
            when(publishedResult.batchHandle())
                .thenReturn(identity.batchHandle());
            when(publishedResult.attemptHandle())
                .thenReturn(identity.attemptHandle());
            when(publishedResult.state())
                .thenReturn(ArtifactStorePort.V2BatchState.COMPLETED);
            when(publishedResult.artifactBatch()).thenReturn(sealedBatch);
            when(publicationRepository.publishVisualReady(any()))
                .thenReturn(readyPublication);

            orchestrator = new BimLwV2CandidatePublicationOrchestrator(
                contextRepository,
                targetMapper,
                packageReader,
                identityFactory,
                artifactStore,
                preparationRepository,
                manifestBinder,
                semanticValidator,
                evidenceGate,
                publicationRepository
            );
        }
    }

    private static BimLwV2AttemptContext context() {
        return new BimLwV2AttemptContext(
            701L,
            501L,
            2,
            3L,
            FENCE,
            503L,
            601L,
            3813L,
            "75fc1d47-da52-4737-9491-b8a825a4e2d0",
            9001L,
            9101L,
            3026L,
            4026L,
            "physical-v1",
            SOURCE,
            1024L,
            "application/x-step",
            "BIM_VIEW",
            BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION,
            "IFC_OPEN_SOURCE",
            new BimLwV2DesiredTarget(
                "sha256:" + "b".repeat(64),
                "web-ifc-0.0.75",
                CONFIG
            )
        );
    }
}
