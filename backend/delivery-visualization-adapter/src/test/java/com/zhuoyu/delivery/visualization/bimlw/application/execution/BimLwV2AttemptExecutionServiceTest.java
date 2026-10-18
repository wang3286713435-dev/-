package com.zhuoyu.delivery.visualization.bimlw.application.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import com.zhuoyu.delivery.visualization.bimlw.application.publication.BimLwV2PublicationException;
import com.zhuoyu.delivery.visualization.bimlw.application.validation.BimArtifactSemanticValidator;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptContext;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2DesiredTarget;
import com.zhuoyu.delivery.visualization.bimlw.source.BimSourceMaterializationException;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

class BimLwV2AttemptExecutionServiceTest {

    private static final String FENCE = "f".repeat(64);
    private static final String SOURCE = "a".repeat(64);
    private static final String CONFIG = "c".repeat(64);

    @Test
    void sourceMaterializationPortExposesAnAtomicOwnedEntryPoint() {
        assertThat(java.util.Arrays.stream(
            BimLwV2SourceMaterializationPort.class.getDeclaredMethods()
        ).map(java.lang.reflect.Method::getName))
            .contains("materializeOwned");
    }

    @Test
    void executesExactIfcCandidateInOrderAndCleansBeforeHeartbeatClose() {
        Fixture fixture = new Fixture(context());

        BimLwV2AttemptExecutionService.ExecutionResult result =
            fixture.service.execute(fixture.command);

        assertThat(result.attemptId()).isEqualTo(fixture.claim.attemptId());
        assertThat(result.jobId()).isEqualTo(fixture.claim.jobId());
        InOrder order = inOrder(
            fixture.contexts,
            fixture.heartbeatFactory,
            fixture.heartbeat,
            fixture.localCleanup,
            fixture.sources,
            fixture.runtime,
            fixture.publisher,
            fixture.materialized
        );
        order.verify(fixture.contexts).loadForExecution(fixture.claim);
        order.verify(fixture.heartbeatFactory).start(
            fixture.claim,
            "worker-a",
            90L
        );
        order.verify(fixture.heartbeat).assertOwned();
        order.verify(fixture.contexts).assertStillOwned(fixture.claim);
        order.verify(fixture.localCleanup).register(fixture.claim);
        order.verify(fixture.sources).materializeOwned(
            any(BimLwV2SourceMaterializationPort.SourceRequest.class),
            eq(fixture.command.newAttemptRoot()),
            any(),
            eq(fixture.cleanupRegistration)
        );
        order.verify(fixture.runtime).execute(any());
        order.verify(fixture.publisher).publish(any());
        order.verify(fixture.materialized).close();
        order.verify(fixture.localCleanup).complete(
            fixture.cleanupRegistration
        );
        order.verify(fixture.heartbeat).close();

        ArgumentCaptor<BimLwV2SourceMaterializationPort.SourceRequest> source =
            ArgumentCaptor.forClass(
                BimLwV2SourceMaterializationPort.SourceRequest.class
            );
        verify(fixture.sources).materializeOwned(
            source.capture(),
            eq(fixture.command.newAttemptRoot()),
            any(),
            eq(fixture.cleanupRegistration)
        );
        assertThat(source.getValue()).isEqualTo(
            new BimLwV2SourceMaterializationPort.SourceRequest(
                fixture.claim.attemptId(),
                fixture.claim.jobId(),
                fixture.claim.leaseEpoch(),
                FENCE,
                BimLwV2SourceMaterializationPort.SOURCE_AUDIENCE,
                503L,
                3813L,
                9001L,
                9101L,
                3026L,
                4026L,
                "physical-v1",
                SOURCE,
                1024L,
                "application/x-step",
                "IFC"
            )
        );
        assertThat(source.getValue().toString())
            .contains("<redacted>")
            .doesNotContain(FENCE, sha256(FENCE), SOURCE);

        ArgumentCaptor<BimLwV2IfcWorkerRuntimePort.Command> runtime =
            ArgumentCaptor.forClass(BimLwV2IfcWorkerRuntimePort.Command.class);
        verify(fixture.runtime).execute(runtime.capture());
        assertThat(runtime.getValue().sourcePath())
            .isEqualTo(fixture.sourcePath);
        assertThat(runtime.getValue().outputRoot())
            .isEqualTo(fixture.attemptRoot.resolve("output"));
        assertThat(runtime.getValue().modelIdentity().modelId())
            .isEqualTo(601L);
        assertThat(runtime.getValue().desiredTarget())
            .isEqualTo(context().desiredTarget());
        assertThat(runtime.getValue().localSourceIdentity())
            .isEqualTo(fixture.materialized.localSourceIdentity());
        assertThat(runtime.getValue().executionScope().executionId())
            .isEqualTo("job-attempt-" + fixture.claim.attemptId());
        assertThat(runtime.getValue().executionScope().launchNonce())
            .isEqualTo(
                BimLwV2ContainerExecutionScope.forPersistentAttempt(
                    fixture.claim.attemptId(),
                    fixture.claim.leaseEpoch(),
                    fixture.claim.fencingToken(),
                    fixture.command.leaseOwner(),
                    runtime.getValue().modelIdentity()
                ).launchNonce()
            );
        assertThat(runtime.getValue().executionScope().sourceBindingDigest())
            .isEqualTo(
                BimLwV2ContainerExecutionScope.sourceBindingDigest(
                    runtime.getValue().modelIdentity()
                )
            );

        ArgumentCaptor<BimLwV2CandidatePublicationPort.Command> publication =
            ArgumentCaptor.forClass(
                BimLwV2CandidatePublicationPort.Command.class
            );
        verify(fixture.publisher).publish(publication.capture());
        assertThat(publication.getValue().packageRoot())
            .isEqualTo(fixture.packageRoot);
        assertThat(publication.getValue().ownershipProbe())
            .isSameAs(runtime.getValue().ownershipProbe());
        verify(fixture.lifecycle, never()).failOwnedAttempt(
            any(), any(), any(), any(), any()
        );
        verify(fixture.lifecycle, never()).markOutcomeUnknown(any());
    }

    private static String sha256(String value) {
        try {
            return java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(
                    value.getBytes(java.nio.charset.StandardCharsets.UTF_8)
                )
            );
        } catch (java.security.GeneralSecurityException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    @Test
    void sourceIdentityDriftFailsOwnedAttemptWithStableSafeCode() {
        Fixture fixture = new Fixture(context());
        when(fixture.sources.materializeOwned(any(), any(), any(), any())).thenThrow(
            new BimSourceMaterializationException(
                "BIM_SOURCE_IDENTITY_MISMATCH",
                "source path /private/attempt/source.ifc changed"
            )
        );

        assertThatThrownBy(() -> fixture.service.execute(fixture.command))
            .isInstanceOf(BimLwV2AttemptExecutionException.class)
            .hasMessageNotContaining("/private")
            .extracting("code")
            .isEqualTo("BIM_SOURCE_IDENTITY_MISMATCH");

        verify(fixture.lifecycle).failOwnedAttempt(
            fixture.claim,
            "worker-a",
            BimLwV2AttemptLifecyclePort.FailureDisposition.FINAL,
            "BIM_SOURCE_IDENTITY_MISMATCH",
            "BIM-LW source materialization failed"
        );
        verify(fixture.runtime, never()).execute(any());
        verify(fixture.publisher, never()).publish(any());
        verify(fixture.heartbeat).close();
        verify(fixture.localCleanup).defer(
            fixture.cleanupRegistration,
            "BIM_LW_LOCAL_CLEANUP_REQUIRED"
        );
    }

    @Test
    void runtimeFailureCleansAndFailsOwnedAttemptWithoutLeakingDiagnostics() {
        Fixture fixture = new Fixture(context());
        when(fixture.runtime.execute(any())).thenThrow(
            new IllegalStateException("token=s3cr3t at /private/attempt")
        );

        assertThatThrownBy(() -> fixture.service.execute(fixture.command))
            .isInstanceOf(BimLwV2AttemptExecutionException.class)
            .hasMessageNotContaining("s3cr3t")
            .hasMessageNotContaining("/private")
            .extracting("code")
            .isEqualTo("BIM_LW_IFC_RUNTIME_FAILED");

        verify(fixture.lifecycle).failOwnedAttempt(
            fixture.claim,
            "worker-a",
            BimLwV2AttemptLifecyclePort.FailureDisposition.RETRYABLE,
            "BIM_LW_IFC_RUNTIME_FAILED",
            "BIM-LW IFC candidate runtime failed"
        );
        InOrder cleanup = inOrder(fixture.materialized, fixture.heartbeat);
        cleanup.verify(fixture.materialized).close();
        cleanup.verify(fixture.heartbeat).close();
        verify(fixture.publisher, never()).publish(any());
    }

    @Test
    void cleanupFailureAfterReadyNeverRewritesTheCompletedAttempt() {
        Fixture fixture = new Fixture(context());
        doThrow(new IllegalStateException("cleanup /private/attempt failed"))
            .when(fixture.materialized)
            .close();

        BimLwV2AttemptExecutionService.ExecutionResult result =
            fixture.service.execute(fixture.command);

        assertThat(result.attemptId()).isEqualTo(fixture.claim.attemptId());
        verify(fixture.publisher).publish(any());
        verify(fixture.lifecycle, never()).failOwnedAttempt(
            any(), any(), any(), any(), any()
        );
        verify(fixture.lifecycle, never()).markOutcomeUnknown(any());
        verify(fixture.localCleanup).defer(
            fixture.cleanupRegistration,
            "BIM_LW_LOCAL_CLEANUP_REQUIRED"
        );
        verify(fixture.heartbeat).close();
    }

    @Test
    void cleanupLedgerCompletionFailureKeepsReadyAndLeavesRetryableObligation() {
        Fixture fixture = new Fixture(context());
        doThrow(new IllegalStateException("cleanup ledger unavailable"))
            .when(fixture.localCleanup)
            .complete(fixture.cleanupRegistration);

        BimLwV2AttemptExecutionService.ExecutionResult result =
            fixture.service.execute(fixture.command);

        assertThat(result.attemptId()).isEqualTo(fixture.claim.attemptId());
        verify(fixture.publisher).publish(any());
        verify(fixture.localCleanup).defer(
            fixture.cleanupRegistration,
            "BIM_LW_LOCAL_CLEANUP_REQUIRED"
        );
        verify(fixture.lifecycle, never()).failOwnedAttempt(
            any(), any(), any(), any(), any()
        );
    }

    @Test
    void heartbeatSchedulingFailureAfterFirstRenewalFailsSafely() {
        Fixture fixture = new Fixture(context());
        when(fixture.heartbeatFactory.start(fixture.claim, "worker-a", 90L))
            .thenThrow(new IllegalStateException("scheduler /private failed"));

        assertThatThrownBy(() -> fixture.service.execute(fixture.command))
            .isInstanceOf(BimLwV2AttemptExecutionException.class)
            .hasMessageNotContaining("/private")
            .extracting("code")
            .isEqualTo("BIM_LW_HEARTBEAT_START_FAILED");
        verify(fixture.lifecycle).failOwnedAttempt(
            fixture.claim,
            "worker-a",
            BimLwV2AttemptLifecyclePort.FailureDisposition.RETRYABLE,
            "BIM_LW_HEARTBEAT_START_FAILED",
            "BIM-LW heartbeat could not be started"
        );
        verify(fixture.sources, never()).materializeOwned(
            any(), any(), any(), any()
        );
    }

    @Test
    void honorsTypedRuntimeFinalAndRetryableDispositions() {
        assertRuntimeDisposition(
            "BIM_LW_RUNTIME_INVALID_OUTPUT",
            BimLwV2IfcWorkerRuntimeException.Disposition.FINAL,
            BimLwV2AttemptLifecyclePort.FailureDisposition.FINAL
        );
        assertRuntimeDisposition(
            "BIM_LW_RUNTIME_TIMEOUT",
            BimLwV2IfcWorkerRuntimeException.Disposition.RETRYABLE,
            BimLwV2AttemptLifecyclePort.FailureDisposition.RETRYABLE
        );
    }

    @Test
    void typedRuntimeOwnershipLossNeverWritesAttemptState() {
        Fixture fixture = new Fixture(context());
        when(fixture.runtime.execute(any())).thenThrow(
            new BimLwV2IfcWorkerRuntimeException(
                "BIM_LW_RUNTIME_LEASE_LOST",
                "BIM-LW runtime ownership lost",
                BimLwV2IfcWorkerRuntimeException.Disposition.OWNERSHIP_LOST,
                new IllegalStateException("worker lease expired")
            )
        );

        assertThatThrownBy(() -> fixture.service.execute(fixture.command))
            .isInstanceOf(BimLwV2AttemptOwnershipLostException.class);
        verify(fixture.lifecycle, never()).failOwnedAttempt(
            any(), any(), any(), any(), any()
        );
        verify(fixture.lifecycle, never()).markOutcomeUnknown(any());
    }

    @Test
    void heartbeatLossStopsRuntimeAndNeverWritesFailureState() {
        Fixture fixture = new Fixture(context());
        AtomicInteger checkpoints = new AtomicInteger();
        doAnswer(invocation -> {
            if (checkpoints.incrementAndGet() == 3) {
                throw new BimLwV2AttemptOwnershipLostException(
                    new IllegalStateException("lease lost")
                );
            }
            return null;
        }).when(fixture.heartbeat).assertOwned();
        when(fixture.runtime.execute(any())).thenAnswer(invocation -> {
            BimLwV2IfcWorkerRuntimePort.Command command =
                invocation.getArgument(0);
            command.ownershipProbe().assertOwned();
            return fixture.candidate;
        });

        assertThatThrownBy(() -> fixture.service.execute(fixture.command))
            .isInstanceOf(BimLwV2AttemptOwnershipLostException.class);

        verify(fixture.publisher, never()).publish(any());
        verify(fixture.lifecycle, never()).failOwnedAttempt(
            any(), any(), any(), any(), any()
        );
        verify(fixture.lifecycle, never()).markOutcomeUnknown(any());
        verify(fixture.materialized).close();
        verify(fixture.heartbeat).close();
    }

    @Test
    void heartbeatLossLatchedAlongsideRuntimeFailureWinsBeforeFailureWrite() {
        Fixture fixture = new Fixture(context());
        AtomicInteger checkpoints = new AtomicInteger();
        doAnswer(invocation -> {
            if (checkpoints.incrementAndGet() == 5) {
                throw new BimLwV2AttemptOwnershipLostException(
                    new IllegalStateException("renewal failed")
                );
            }
            return null;
        }).when(fixture.heartbeat).assertOwned();
        when(fixture.runtime.execute(any())).thenThrow(
            new IllegalStateException("runtime also failed")
        );

        assertThatThrownBy(() -> fixture.service.execute(fixture.command))
            .isInstanceOf(BimLwV2AttemptOwnershipLostException.class);
        verify(fixture.lifecycle, never()).failOwnedAttempt(
            any(), any(), any(), any(), any()
        );
        verify(fixture.lifecycle, never()).markOutcomeUnknown(any());
        verify(fixture.heartbeat).close();
    }

    @Test
    void sourceCheckpointOwnershipLossNeverWritesAttemptState() {
        Fixture fixture = new Fixture(context());
        when(fixture.sources.materializeOwned(any(), any(), any(), any())).thenThrow(
            new BimSourceMaterializationException(
                "BIM_SOURCE_OWNERSHIP_LOST",
                "source ownership lost",
                new BimLwV2AttemptOwnershipLostException(
                    new IllegalStateException("lease expired")
                )
            )
        );

        assertThatThrownBy(() -> fixture.service.execute(fixture.command))
            .isInstanceOf(BimLwV2AttemptOwnershipLostException.class);
        verify(fixture.lifecycle, never()).failOwnedAttempt(
            any(), any(), any(), any(), any()
        );
        verify(fixture.lifecycle, never()).markOutcomeUnknown(any());
        verify(fixture.runtime, never()).execute(any());
        verify(fixture.heartbeat).close();
    }

    @Test
    void ownedPublicationFailureFailsOnceAndDoesNotMarkUnknown() {
        Fixture fixture = new Fixture(context());
        BimLwV2PublicationException publicationFailure =
            BimLwV2PublicationException.ownedFailure(
                new IllegalStateException("stage unavailable")
            );
        doThrow(publicationFailure).when(fixture.publisher).publish(any());

        assertThatThrownBy(() -> fixture.service.execute(fixture.command))
            .isInstanceOf(BimLwV2AttemptExecutionException.class)
            .extracting("code")
            .isEqualTo(publicationFailure.code());

        verify(fixture.lifecycle).failOwnedAttempt(
            fixture.claim,
            "worker-a",
            BimLwV2AttemptLifecyclePort.FailureDisposition.RETRYABLE,
            publicationFailure.code(),
            "BIM-LW candidate publication failed"
        );
        verify(fixture.lifecycle, never()).markOutcomeUnknown(any());
    }

    @Test
    void deterministicPublicationRejectionFailsTheAttemptFinally() {
        Fixture fixture = new Fixture(context());
        BimLwV2PublicationException publicationFailure =
            BimLwV2PublicationException.finalOwnedFailure(
                new IllegalArgumentException("candidate identity mismatch")
            );
        doThrow(publicationFailure).when(fixture.publisher).publish(any());

        assertThatThrownBy(() -> fixture.service.execute(fixture.command))
            .isInstanceOf(BimLwV2AttemptExecutionException.class)
            .extracting("code")
            .isEqualTo(publicationFailure.code());

        verify(fixture.lifecycle).failOwnedAttempt(
            fixture.claim,
            "worker-a",
            BimLwV2AttemptLifecyclePort.FailureDisposition.FINAL,
            publicationFailure.code(),
            "BIM-LW candidate publication failed"
        );
        verify(fixture.lifecycle, never()).markOutcomeUnknown(any());
    }

    @Test
    void ownershipLossWrappedByPrepublicationBoundaryNeverWritesState() {
        Fixture fixture = new Fixture(context());
        doThrow(BimLwV2PublicationException.ownedFailure(
            new BimLwV2AttemptOwnershipLostException(
                new IllegalStateException("heartbeat failed")
            )
        )).when(fixture.publisher).publish(any());

        assertThatThrownBy(() -> fixture.service.execute(fixture.command))
            .isInstanceOf(BimLwV2AttemptOwnershipLostException.class);
        verify(fixture.lifecycle, never()).failOwnedAttempt(
            any(), any(), any(), any(), any()
        );
        verify(fixture.lifecycle, never()).markOutcomeUnknown(any());
    }

    @Test
    void repositoryOwnershipLossFromPublisherNeverWritesState() {
        Fixture fixture = new Fixture(context());
        doThrow(BimLwV2PublicationException.ownershipLost(
            new IllegalStateException("stale fence")
        )).when(fixture.publisher).publish(any());

        assertThatThrownBy(() -> fixture.service.execute(fixture.command))
            .isInstanceOf(BimLwV2AttemptOwnershipLostException.class);
        verify(fixture.lifecycle, never()).failOwnedAttempt(
            any(), any(), any(), any(), any()
        );
        verify(fixture.lifecycle, never()).markOutcomeUnknown(any());
    }

    @Test
    void uncertainPublicationMarksUnknownOnceAndNeverRetriesOrFails() {
        Fixture fixture = new Fixture(context());
        doThrow(BimLwV2PublicationException.outcomeUnknown(
            new IllegalStateException("response lost")
        )).when(fixture.publisher).publish(any());

        assertThatThrownBy(() -> fixture.service.execute(fixture.command))
            .isInstanceOf(BimLwV2AttemptExecutionException.class)
            .extracting("resolution")
            .isEqualTo(
                BimLwV2AttemptExecutionException.Resolution.OUTCOME_UNKNOWN
            );

        verify(fixture.lifecycle).markOutcomeUnknown(fixture.claim);
        verify(fixture.lifecycle, never()).failOwnedAttempt(
            any(), any(), any(), any(), any()
        );
        verify(fixture.publisher).publish(any());
        verify(fixture.runtime).execute(any());
    }

    @Test
    void rejectsAnythingOutsideTheFirstProviderNeutralIfcTarget() {
        Fixture fixture = new Fixture(contextWithProvider("REVIT_NATIVE"));

        assertThatThrownBy(() -> fixture.service.execute(fixture.command))
            .isInstanceOf(BimLwV2AttemptExecutionException.class)
            .extracting("code")
            .isEqualTo("BIM_LW_EXECUTION_TARGET_UNSUPPORTED");

        verify(fixture.heartbeatFactory, never()).start(any(), any(), anyLong());
        verify(fixture.sources, never()).materializeOwned(
            any(), any(), any(), any()
        );
        verify(fixture.lifecycle).failOwnedAttempt(
            fixture.claim,
            "worker-a",
            BimLwV2AttemptLifecyclePort.FailureDisposition.FINAL,
            "BIM_LW_EXECUTION_TARGET_UNSUPPORTED",
            "BIM-LW execution target is unsupported"
        );
    }

    @Test
    void rejectsOversizedSourceBeforeHeartbeatOrObjectStoreRead() {
        Fixture fixture = new Fixture(
            contextWithProviderAndSourceSize(
                "IFC_OPEN_SOURCE",
                1024L * 1024L * 1024L + 1L
            )
        );

        assertThatThrownBy(() -> fixture.service.execute(fixture.command))
            .isInstanceOf(BimLwV2AttemptExecutionException.class)
            .extracting("code")
            .isEqualTo("BIM_LW_EXECUTION_SOURCE_TOO_LARGE");

        verify(fixture.heartbeatFactory, never()).start(any(), any(), anyLong());
        verify(fixture.sources, never()).materializeOwned(
            any(), any(), any(), any()
        );
        verify(fixture.lifecycle).failOwnedAttempt(
            fixture.claim,
            "worker-a",
            BimLwV2AttemptLifecyclePort.FailureDisposition.FINAL,
            "BIM_LW_EXECUTION_SOURCE_TOO_LARGE",
            "BIM-LW source exceeds the execution input budget"
        );
    }

    @Test
    void commandTextRedactsTheLeaseOwnerAndPrivateRoot() {
        BimLwV2AttemptExecutionService.Command command =
            new BimLwV2AttemptExecutionService.Command(
                new BimLwV2AttemptClaim(701L, 501L, 3L, FENCE),
                "worker-secret",
                90L,
                Path.of("/private/worker-secret/attempt")
            );

        assertThat(command.toString())
            .doesNotContain("worker-secret")
            .doesNotContain("/private")
            .contains("<redacted>");
    }

    private static void assertRuntimeDisposition(
        String code,
        BimLwV2IfcWorkerRuntimeException.Disposition runtimeDisposition,
        BimLwV2AttemptLifecyclePort.FailureDisposition lifecycleDisposition
    ) {
        Fixture fixture = new Fixture(context());
        when(fixture.runtime.execute(any())).thenThrow(
            new BimLwV2IfcWorkerRuntimeException(
                code,
                "safe runtime failure",
                runtimeDisposition,
                new IllegalStateException("container detail")
            )
        );

        assertThatThrownBy(() -> fixture.service.execute(fixture.command))
            .isInstanceOf(BimLwV2AttemptExecutionException.class)
            .extracting("code")
            .isEqualTo(code);
        verify(fixture.lifecycle).failOwnedAttempt(
            fixture.claim,
            "worker-a",
            lifecycleDisposition,
            code,
            "BIM-LW IFC candidate runtime failed"
        );
    }

    private static final class Fixture {

        private final BimLwV2AttemptContextPort contexts =
            mock(BimLwV2AttemptContextPort.class);
        private final BimLwV2AttemptLifecyclePort lifecycle =
            mock(BimLwV2AttemptLifecyclePort.class);
        private final BimLwV2LocalAttemptCleanupPort localCleanup =
            mock(BimLwV2LocalAttemptCleanupPort.class);
        private final BimLwV2SourceMaterializationPort sources =
            mock(BimLwV2SourceMaterializationPort.class);
        private final BimLwV2IfcWorkerRuntimePort runtime =
            mock(BimLwV2IfcWorkerRuntimePort.class);
        private final BimLwV2CandidatePublicationPort publisher =
            mock(BimLwV2CandidatePublicationPort.class);
        private final BimLwV2LeaseHeartbeat.Factory heartbeatFactory =
            mock(BimLwV2LeaseHeartbeat.Factory.class);
        private final BimLwV2LeaseHeartbeat.Handle heartbeat =
            mock(BimLwV2LeaseHeartbeat.Handle.class);
        private final BimLwV2SourceMaterializationPort.MaterializedSource
            materialized = mock(
                BimLwV2SourceMaterializationPort.MaterializedSource.class
            );
        private final BimArtifactSemanticValidator.FragmentsProbe fragmentsProbe =
            mock(BimArtifactSemanticValidator.FragmentsProbe.class);
        private final BimLwV2AttemptClaim claim = new BimLwV2AttemptClaim(
            701L,
            501L,
            3L,
            FENCE
        );
        private final BimLwV2LocalAttemptCleanupPort.Registration
            cleanupRegistration =
                new BimLwV2LocalAttemptCleanupPort.Registration(
                    claim.jobId(),
                    claim.attemptId(),
                    claim.leaseEpoch(),
                    "d".repeat(64)
                );
        private final Path attemptRoot = Path.of("/private/attempt-701");
        private final Path sourcePath = attemptRoot.resolve("input/source.ifc");
        private final Path packageRoot = attemptRoot.resolve("output/package");
        private final BimLwV2IfcWorkerRuntimePort.CandidateResult candidate =
            new BimLwV2IfcWorkerRuntimePort.CandidateResult(
                packageRoot,
                fragmentsProbe
            );
        private final BimLwV2AttemptExecutionService.Command command =
            new BimLwV2AttemptExecutionService.Command(
                claim,
                "worker-a",
                90L,
                attemptRoot
            );
        private final BimLwV2AttemptExecutionService service;

        private Fixture(BimLwV2AttemptContext context) {
            when(contexts.loadForExecution(claim)).thenReturn(context);
            when(heartbeatFactory.start(claim, "worker-a", 90L))
                .thenReturn(heartbeat);
            when(localCleanup.register(claim)).thenReturn(cleanupRegistration);
            when(sources.materializeOwned(
                any(), eq(attemptRoot), any(), eq(cleanupRegistration)
            ))
                .thenReturn(materialized);
            when(materialized.attemptRoot()).thenReturn(attemptRoot);
            when(materialized.sourcePath()).thenReturn(sourcePath);
            when(materialized.localSourceIdentity()).thenReturn(
                new BimLwV2SourceMaterializationPort.LocalSourceIdentity(
                    "attempt-file-key-701",
                    context.sourceSizeBytes(),
                    context.sourceChecksum()
                )
            );
            when(runtime.execute(any())).thenReturn(candidate);
            service = new BimLwV2AttemptExecutionService(
                contexts,
                lifecycle,
                localCleanup,
                sources,
                runtime,
                publisher,
                heartbeatFactory
            );
        }
    }

    private static BimLwV2AttemptContext context() {
        return contextWithProvider("IFC_OPEN_SOURCE");
    }

    private static BimLwV2AttemptContext contextWithProvider(String provider) {
        return contextWithProviderAndSourceSize(provider, 1024L);
    }

    private static BimLwV2AttemptContext contextWithProviderAndSourceSize(
        String provider,
        long sourceSizeBytes
    ) {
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
            sourceSizeBytes,
            "application/x-step",
            "BIM_VIEW",
            BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION,
            provider,
            new BimLwV2DesiredTarget(
                "sha256:" + "b".repeat(64),
                "web-ifc-0.0.75",
                CONFIG
            )
        );
    }
}
