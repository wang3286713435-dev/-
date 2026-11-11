package com.zhuoyu.delivery.visualization.bimlw.transfer.control;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerControlContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerAttemptContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactPayloadSlot;
import com.zhuoyu.delivery.shared.contract.bimlw.BimProfile;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerNodeContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerProtocolV1;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class BimWorkerRemoteControlServiceTest {

    private static final Instant NOW = Instant.parse("2026-08-08T00:00:00Z");
    private static final String NODE = opaque("bimnode_", 'a');

    @Test
    void rejectsRegistrationWhenTheMtlsNodeDoesNotMatchTheReport() {
        BimWorkerRemoteControlLedgerPort ledger = mock(
            BimWorkerRemoteControlLedgerPort.class
        );
        BimWorkerRemoteControlService service = new BimWorkerRemoteControlService(
            ledger,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
        BimWorkerControlContracts.NodeRegistrationRequest request =
            new BimWorkerControlContracts.NodeRegistrationRequest(
                metadata(),
                capabilityReport(NODE)
            );

        assertThatThrownBy(() -> service.register(
            request,
            opaque("bimnode_", 'b')
        ))
            .isInstanceOf(BimWorkerRemoteControlException.class)
            .hasMessage("worker device identity does not match the request");
        verifyNoInteractions(ledger);
    }

    @Test
    void recordsNodeAndAttemptHeartbeatOnlyForTheMtlsNode() {
        BimWorkerRemoteControlLedgerPort ledger = mock(
            BimWorkerRemoteControlLedgerPort.class
        );
        BimWorkerRemoteControlService service = new BimWorkerRemoteControlService(
            ledger,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
        BimWorkerControlContracts.NodeHeartbeatRequest request =
            new BimWorkerControlContracts.NodeHeartbeatRequest(
                metadata(),
                NODE,
                BimWorkerControlContracts.NodeRuntimeState.ACTIVE,
                List.of(),
                capabilityReport(NODE).resources()
            );
        when(ledger.heartbeat(request)).thenReturn(
            new BimWorkerRemoteControlLedgerPort.HeartbeatResult(
                BimWorkerControlContracts.HeartbeatDirective.CONTINUE
            )
        );

        BimWorkerControlContracts.NodeHeartbeatResponse response =
            service.heartbeat(request, NODE);

        assertThat(response.directive())
            .isEqualTo(BimWorkerControlContracts.HeartbeatDirective.CONTINUE);
        verify(ledger).heartbeat(request);
    }

    @Test
    void drainsOnlyTheCertificateBoundNodeAndReturnsAnAcknowledgement() {
        BimWorkerRemoteControlLedgerPort ledger = mock(
            BimWorkerRemoteControlLedgerPort.class
        );
        BimWorkerRemoteControlService service = new BimWorkerRemoteControlService(
            ledger,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
        var request = new BimWorkerControlContracts.NodeDrainRequest(
            metadata(),
            NODE,
            BimWorkerControlContracts.DrainMode.GRACEFUL,
            BimWorkerControlContracts.DrainReason.OPERATOR_REQUEST
        );
        when(ledger.drain(request)).thenReturn(
            new BimWorkerRemoteControlLedgerPort.DrainResult(true)
        );

        var response = service.drain(request, NODE);

        assertThat(response.accepted()).isTrue();
        assertThat(response.nodeId()).isEqualTo(NODE);
        verify(ledger).drain(request);
    }

    @Test
    void claimPassesTheServerAuthenticatedNodeSeparatelyToTheLedger() {
        var ledger = mock(BimWorkerRemoteControlLedgerPort.class);
        var service = new BimWorkerRemoteControlService(ledger, Clock.fixed(NOW, ZoneOffset.UTC));
        var request = new BimWorkerControlContracts.AttemptClaimRequest(
            metadata(), NODE, "c".repeat(64),
            List.of(BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE), 0, 1
        );
        when(ledger.claimResult(request, NODE))
            .thenReturn(BimWorkerRemoteControlLedgerPort.ClaimResult.noWork());

        assertThat(service.claim(request, NODE).disposition())
            .isEqualTo(BimWorkerControlContracts.ClaimDisposition.NO_WORK);
        verify(ledger).claimResult(request, NODE);
    }

    @Test
    void returnsDrainedAsANormalClaimDisposition() {
        BimWorkerRemoteControlLedgerPort ledger = mock(
            BimWorkerRemoteControlLedgerPort.class
        );
        BimWorkerRemoteControlService service = new BimWorkerRemoteControlService(
            ledger,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
        var request = new BimWorkerControlContracts.AttemptClaimRequest(
            metadata(),
            NODE,
            "c".repeat(64),
            List.of(BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE),
            0,
            1
        );
        when(ledger.claimResult(request, NODE)).thenReturn(
            BimWorkerRemoteControlLedgerPort.ClaimResult.drained()
        );

        var response = service.claim(request, NODE);

        assertThat(response.disposition())
            .isEqualTo(BimWorkerControlContracts.ClaimDisposition.DRAINED);
        assertThat(response.claimedAttempt()).isNull();
        assertThat(response.retryAfter()).isAfter(NOW);
    }

    @Test
    void returnsTheOnceOnlyCredentialFromOneAuthoritativeClaim() {
        BimWorkerRemoteControlLedgerPort ledger = mock(
            BimWorkerRemoteControlLedgerPort.class
        );
        BimWorkerRemoteControlService service = new BimWorkerRemoteControlService(
            ledger,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
        BimWorkerControlContracts.AttemptClaimRequest request =
            new BimWorkerControlContracts.AttemptClaimRequest(
                metadata(),
                NODE,
                "c".repeat(64),
                List.of(
                    BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE
                ),
                0,
                1
            );
        BimWorkerRemoteControlLedgerPort.ClaimedWork claimed =
            new BimWorkerRemoteControlLedgerPort.ClaimedWork(
                claimedAttempt(),
                executionDescriptor()
            );
        when(ledger.claimResult(request, NODE)).thenReturn(
            BimWorkerRemoteControlLedgerPort.ClaimResult.claimed(claimed)
        );

        BimWorkerControlContracts.AttemptClaimResponse response =
            service.claim(request, NODE);

        assertThat(response.disposition())
            .isEqualTo(BimWorkerControlContracts.ClaimDisposition.CLAIMED);
        assertThat(response.claimedAttempt().attemptCredential())
            .isEqualTo(opaque("bimcred_", '2'));
        verify(ledger).claimResult(request, NODE);
    }

    @Test
    void renewsOnlyTheExactNodeAttemptEpochAndFenceBinding() {
        BimWorkerRemoteControlLedgerPort ledger = mock(
            BimWorkerRemoteControlLedgerPort.class
        );
        BimWorkerRemoteControlService service = new BimWorkerRemoteControlService(
            ledger,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
        BimWorkerControlContracts.AttemptLeaseRenewRequest request =
            new BimWorkerControlContracts.AttemptLeaseRenewRequest(
                metadata(),
                binding(),
                opaque("bimcred_", '2'),
                BimWorkerControlContracts.LocalAttemptPhase.CONVERTING,
                4_000,
                NOW
            );
        when(ledger.renewLease(request)).thenReturn(
            new BimWorkerRemoteControlLedgerPort.LeaseResult(
                BimWorkerControlContracts.LeaseDirective.CONTINUE,
                binding(),
                NOW.plusSeconds(600),
                null
            )
        );

        BimWorkerControlContracts.AttemptLeaseRenewResponse response =
            service.renewLease(request, NODE);

        assertThat(response.binding()).isEqualTo(binding());
        assertThat(response.leaseExpiresAt()).isEqualTo(NOW.plusSeconds(600));
        verify(ledger).renewLease(request);
    }

    @Test
    void acceptsAStableFinalFailureOnlyAfterLedgerRevalidation() {
        BimWorkerRemoteControlLedgerPort ledger = mock(
            BimWorkerRemoteControlLedgerPort.class
        );
        BimWorkerRemoteControlService service = new BimWorkerRemoteControlService(
            ledger,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
        BimWorkerControlContracts.AttemptFinalReport request =
            new BimWorkerControlContracts.AttemptFinalReport(
                metadata(),
                binding(),
                opaque("bimcred_", '2'),
                BimWorkerControlContracts.ServerAttemptStatus.RETRYABLE_FAILED,
                "IFC_CONVERSION_FAILED",
                "The IFC converter stopped safely.",
                "e".repeat(64),
                NOW
            );
        when(ledger.finalStatus(request)).thenReturn(
            new BimWorkerRemoteControlLedgerPort.FinalResult(
                BimWorkerControlContracts.ServerAttemptStatus.RETRYABLE_FAILED,
                true
            )
        );

        BimWorkerControlContracts.AttemptFinalResponse response =
            service.finalStatus(request, NODE);

        assertThat(response.accepted()).isTrue();
        assertThat(response.serverStatus())
            .isEqualTo(
                BimWorkerControlContracts.ServerAttemptStatus.RETRYABLE_FAILED
            );
        verify(ledger).finalStatus(request);
    }

    @Test
    void acknowledgesCancellationOnlyThroughTheExactLedgerBinding() {
        BimWorkerRemoteControlLedgerPort ledger = mock(
            BimWorkerRemoteControlLedgerPort.class
        );
        BimWorkerRemoteControlService service = new BimWorkerRemoteControlService(
            ledger,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
        var request = new BimWorkerControlContracts
            .AttemptCancelAcknowledgement(
                metadata(),
                binding(),
                opaque("bimcred_", '2'),
                BimWorkerControlContracts.CancellationReason.OPERATOR_CANCELED,
                BimWorkerControlContracts.LocalAttemptPhase.CONVERTING,
                NOW
            );
        var result = new BimWorkerRemoteControlLedgerPort.CancelAckResult(
            binding(),
            opaque("bimcancelack_", '6'),
            BimWorkerControlContracts.ServerAttemptStatus.CANCELED,
            true
        );
        when(ledger.acknowledgeCancellation(request)).thenReturn(result);

        var response = service.acknowledgeCancellation(request, NODE);

        assertThat(response.receiptHandle()).isEqualTo(result.receiptHandle());
        assertThat(response.serverStatus())
            .isEqualTo(BimWorkerControlContracts.ServerAttemptStatus.CANCELED);
        verify(ledger).acknowledgeCancellation(request);
    }

    @Test
    void failedAttemptCleanupAuthorizationStaysOnTheControlLedger() {
        BimWorkerRemoteControlLedgerPort ledger = mock(
            BimWorkerRemoteControlLedgerPort.class
        );
        BimWorkerRemoteControlService service = new BimWorkerRemoteControlService(
            ledger,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
        var request = new BimWorkerControlContracts
            .AttemptTerminalCleanupAuthorizationRequest(
                metadata(),
                binding(),
                opaque("bimcred_", '2')
            );
        var result = new BimWorkerRemoteControlLedgerPort
            .TerminalCleanupAuthorizationResult(
                binding(),
                opaque("bimattemptcleanupauth_", '7'),
                opaque("bimattemptcleanup_", '8'),
                BimWorkerControlContracts.ServerAttemptStatus.FINAL_FAILED,
                NOW,
                NOW.plusSeconds(600)
            );
        when(ledger.authorizeTerminalCleanup(request)).thenReturn(result);

        var response = service.authorizeTerminalCleanup(request, NODE);

        assertThat(response.authorizationHandle())
            .isEqualTo(result.authorizationHandle());
        assertThat(response.cleanupCredential())
            .isEqualTo(result.cleanupCredential());
        verify(ledger).authorizeTerminalCleanup(request);
    }

    @Test
    void failedAttemptCleanupAcknowledgementStaysOnTheControlLedger() {
        BimWorkerRemoteControlLedgerPort ledger = mock(
            BimWorkerRemoteControlLedgerPort.class
        );
        BimWorkerRemoteControlService service = new BimWorkerRemoteControlService(
            ledger,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
        var request = new BimWorkerControlContracts
            .AttemptTerminalCleanupAcknowledgement(
                metadata(),
                binding(),
                opaque("bimattemptcleanupauth_", '7'),
                opaque("bimattemptcleanup_", '8'),
                BimWorkerControlContracts.AttemptCleanupResult.DELETED,
                null,
                null,
                "9".repeat(64),
                NOW
            );
        var result = new BimWorkerRemoteControlLedgerPort
            .TerminalCleanupAckResult(
                binding(),
                request.authorizationHandle(),
                opaque("bimattemptcleanupack_", 'a'),
                request.result(),
                true
            );
        when(ledger.acknowledgeTerminalCleanup(request)).thenReturn(result);

        var response = service.acknowledgeTerminalCleanup(request, NODE);

        assertThat(response.receiptHandle()).isEqualTo(result.receiptHandle());
        verify(ledger).acknowledgeTerminalCleanup(request);
    }

    @Test
    void recoveryReturnsOnlyDecisionsBoundToTheAuthenticatedNode() {
        BimWorkerRemoteControlLedgerPort ledger = mock(
            BimWorkerRemoteControlLedgerPort.class
        );
        BimWorkerRemoteControlService service = new BimWorkerRemoteControlService(
            ledger,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
        BimWorkerControlContracts.AttemptRecoveryRequest request =
            new BimWorkerControlContracts.AttemptRecoveryRequest(
                metadata(),
                NODE,
                List.of(new BimWorkerControlContracts.RecoveryCandidate(
                    binding(),
                    BimWorkerControlContracts.LocalAttemptPhase.CONVERTING,
                    "f".repeat(64),
                    NOW
                ))
            );
        BimWorkerControlContracts.RecoveryDecision decision =
            new BimWorkerControlContracts.RecoveryDecision(
                binding().attemptHandle(),
                BimWorkerControlContracts.RecoveryAction.RESUME,
                claimedAttempt(),
                executionDescriptor()
            );
        when(ledger.recover(request)).thenReturn(List.of(decision));

        BimWorkerControlContracts.AttemptRecoveryResponse response =
            service.recover(request, NODE);

        assertThat(response.nodeId()).isEqualTo(NODE);
        assertThat(response.decisions()).containsExactly(decision);
        assertThat(response.decisions().getFirst().execution())
            .isEqualTo(executionDescriptor());
        verify(ledger).recover(request);
    }

    private static BimWorkerNodeContracts.CapabilityReport capabilityReport(
        String nodeId
    ) {
        return new BimWorkerNodeContracts.CapabilityReport(
            nodeId,
            "1.0.0",
            "c".repeat(64),
            "Windows 11 Pro",
            "26100",
            Set.of(BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE),
            List.of(new BimWorkerNodeContracts.ToolIdentity(
                BimWorkerNodeContracts.ToolKind.IFC_OPEN_SHELL,
                "0.8.3",
                "d".repeat(64)
            )),
            new BimWorkerNodeContracts.ResourceCapacity(
                16,
                24,
                64L * 1024 * 1024 * 1024,
                48L * 1024 * 1024 * 1024,
                1_000_000_000_000L,
                800_000_000_000L,
                0,
                1,
                2,
                2
            ),
            NOW
        );
    }

    private static BimWorkerProtocolV1.Metadata metadata() {
        return new BimWorkerProtocolV1.Metadata(
            BimWorkerProtocolV1.VERSION,
            opaque("bimrequest_", '1'),
            NOW
        );
    }

    private static BimWorkerAttemptContracts.ClaimedAttempt claimedAttempt() {
        return new BimWorkerAttemptContracts.ClaimedAttempt(
            opaque("bimcred_", '2'),
            NODE,
            opaque("bimjob_", '3'),
            opaque("bimattempt_", '4'),
            BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE,
            1L,
            "5".repeat(64),
            NOW,
            NOW.plusSeconds(600),
            new BimWorkerAttemptContracts.SourceDescriptor(
                opaque("bimsource_", '6'),
                opaque("bimproject_", '7'),
                opaque("bimmodel_", '8'),
                opaque("bimfile_", '9'),
                opaque("bimrevision_", 'a'),
                "b".repeat(64),
                BimWorkerAttemptContracts.SourceFormat.IFC,
                1024L,
                "d".repeat(64),
                "application/ifc"
            )
        );
    }

    private static BimWorkerProtocolV1.WorkerBinding binding() {
        return new BimWorkerProtocolV1.WorkerBinding(
            NODE,
            opaque("bimattempt_", '4'),
            1L,
            "5".repeat(64)
        );
    }

    private static BimWorkerControlContracts.AttemptExecutionDescriptor
        executionDescriptor() {
        return new BimWorkerControlContracts.AttemptExecutionDescriptor(
            1,
            BimProfile.BIM_VIEW,
            "IFC_OPEN_SOURCE",
            "e".repeat(64),
            new BimWorkerControlContracts.ArtifactPackagePlan(
                BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION,
                BimArtifactPayloadSlot.requiredSlots(),
                "f".repeat(64)
            )
        );
    }

    private static String opaque(String prefix, char value) {
        return prefix + String.valueOf(value).repeat(64);
    }
}
