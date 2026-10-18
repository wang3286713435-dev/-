package com.zhuoyu.delivery.visualization.bimlw.transfer.control.http;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerControlContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerNodeContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerProtocolV1;
import com.zhuoyu.delivery.visualization.bimlw.transfer.control.BimWorkerRemoteControlService;
import com.zhuoyu.delivery.visualization.bimlw.transfer.http.BimWorkerRemoteIdentityException;
import com.zhuoyu.delivery.visualization.bimlw.transfer.http.BimWorkerRemoteNodePrincipal;
import java.security.Principal;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

class BimWorkerRemoteControlControllerTest {

    private static final Instant NOW = Instant.parse("2026-08-08T00:00:00Z");
    private static final String NODE = opaque("bimnode_", 'a');

    @Test
    void rejectsAWebPrincipalBeforeItCanReachTheControlService() {
        BimWorkerRemoteControlService service = mock(
            BimWorkerRemoteControlService.class
        );
        BimWorkerRemoteControlController controller =
            new BimWorkerRemoteControlController(service);
        Principal webPrincipal = () -> NODE;

        assertThatThrownBy(() -> controller.attemptHeartbeat(
            webPrincipal,
            binding().attemptHandle(),
            renewRequest()
        )).isInstanceOf(BimWorkerRemoteIdentityException.class);
        verifyNoInteractions(service);
    }

    @Test
    void rejectsAnAttemptPathThatDoesNotMatchTheSignedBody() {
        BimWorkerRemoteControlService service = mock(
            BimWorkerRemoteControlService.class
        );
        BimWorkerRemoteControlController controller =
            new BimWorkerRemoteControlController(service);

        assertThatThrownBy(() -> controller.attemptHeartbeat(
            null,
            opaque("bimattempt_", '9'),
            renewRequest()
        ))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("attempt path does not match request body");
        verifyNoInteractions(service);
    }

    @Test
    void passesOnlyTheCertificateBoundNodeIdentityToTheService() {
        BimWorkerRemoteControlService service = mock(
            BimWorkerRemoteControlService.class
        );
        BimWorkerRemoteControlController controller =
            new BimWorkerRemoteControlController(service);
        var request = new BimWorkerControlContracts.AttemptClaimRequest(
            metadata(),
            NODE,
            "c".repeat(64),
            java.util.List.of(
                BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE
            ),
            0,
            1
        );
        var principal = new BimWorkerRemoteNodePrincipal(
            NODE,
            opaque("certfp_", 'd')
        );

        controller.claim(principal, request);

        verify(service).claim(request, NODE);
    }

    @Test
    void acceptsTheAuthenticatedNodePrincipalShapeUsedBySpringMvc() {
        BimWorkerRemoteControlService service = mock(
            BimWorkerRemoteControlService.class
        );
        BimWorkerRemoteControlController controller =
            new BimWorkerRemoteControlController(service);
        var request = new BimWorkerControlContracts.AttemptClaimRequest(
            metadata(),
            NODE,
            "c".repeat(64),
            java.util.List.of(
                BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE
            ),
            0,
            1
        );
        var node = new BimWorkerRemoteNodePrincipal(
            NODE,
            opaque("certfp_", 'd')
        );
        Principal authentication = new UsernamePasswordAuthenticationToken(
            node,
            null,
            java.util.List.of()
        );

        controller.claim(authentication, request);

        verify(service).claim(request, NODE);
    }

    @Test
    void sendsDrainThroughTheCertificateBoundControlRoute() {
        BimWorkerRemoteControlService service = mock(
            BimWorkerRemoteControlService.class
        );
        BimWorkerRemoteControlController controller =
            new BimWorkerRemoteControlController(service);
        var request = new BimWorkerControlContracts.NodeDrainRequest(
            metadata(),
            NODE,
            BimWorkerControlContracts.DrainMode.GRACEFUL,
            BimWorkerControlContracts.DrainReason.OPERATOR_REQUEST
        );
        var principal = new BimWorkerRemoteNodePrincipal(
            NODE,
            opaque("certfp_", 'd')
        );

        controller.drain(principal, request);

        verify(service).drain(request, NODE);
    }

    @Test
    void sendsCancellationAcknowledgementThroughTheBoundAttemptRoute() {
        BimWorkerRemoteControlService service = mock(
            BimWorkerRemoteControlService.class
        );
        BimWorkerRemoteControlController controller =
            new BimWorkerRemoteControlController(service);
        var request = cancelAcknowledgement();
        var principal = new BimWorkerRemoteNodePrincipal(
            NODE,
            opaque("certfp_", 'd')
        );

        controller.acknowledgeCancellation(
            principal,
            binding().attemptHandle(),
            request
        );

        verify(service).acknowledgeCancellation(request, NODE);
    }

    @Test
    void sendsTerminalCleanupThroughDedicatedBoundAttemptRoutes() {
        BimWorkerRemoteControlService service = mock(
            BimWorkerRemoteControlService.class
        );
        BimWorkerRemoteControlController controller =
            new BimWorkerRemoteControlController(service);
        var authorization = new BimWorkerControlContracts
            .AttemptTerminalCleanupAuthorizationRequest(
                metadata(),
                binding(),
                opaque("bimcred_", '2')
            );
        var acknowledgement = new BimWorkerControlContracts
            .AttemptTerminalCleanupAcknowledgement(
                metadata(),
                binding(),
                opaque("bimattemptcleanupauth_", '3'),
                opaque("bimattemptcleanup_", '4'),
                BimWorkerControlContracts.AttemptCleanupResult.DELETED,
                null,
                null,
                "5".repeat(64),
                NOW
            );
        var principal = new BimWorkerRemoteNodePrincipal(
            NODE,
            opaque("certfp_", 'd')
        );

        controller.authorizeTerminalCleanup(
            principal,
            binding().attemptHandle(),
            authorization
        );
        controller.acknowledgeTerminalCleanup(
            principal,
            binding().attemptHandle(),
            acknowledgement
        );

        verify(service).authorizeTerminalCleanup(authorization, NODE);
        verify(service).acknowledgeTerminalCleanup(acknowledgement, NODE);
    }

    private static BimWorkerControlContracts.AttemptLeaseRenewRequest
        renewRequest() {
        return new BimWorkerControlContracts.AttemptLeaseRenewRequest(
            new BimWorkerProtocolV1.Metadata(
                BimWorkerProtocolV1.VERSION,
                opaque("bimrequest_", '0'),
                NOW
            ),
            binding(),
            opaque("bimcred_", '2'),
            BimWorkerControlContracts.LocalAttemptPhase.CONVERTING,
            5_000,
            NOW
        );
    }

    private static BimWorkerControlContracts.AttemptCancelAcknowledgement
        cancelAcknowledgement() {
        return new BimWorkerControlContracts.AttemptCancelAcknowledgement(
            metadata(),
            binding(),
            opaque("bimcred_", '2'),
            BimWorkerControlContracts.CancellationReason.OPERATOR_CANCELED,
            BimWorkerControlContracts.LocalAttemptPhase.CONVERTING,
            NOW
        );
    }

    private static BimWorkerProtocolV1.Metadata metadata() {
        return new BimWorkerProtocolV1.Metadata(
            BimWorkerProtocolV1.VERSION,
            opaque("bimrequest_", '0'),
            NOW
        );
    }

    private static BimWorkerProtocolV1.WorkerBinding binding() {
        return new BimWorkerProtocolV1.WorkerBinding(
            NODE,
            opaque("bimattempt_", '1'),
            1L,
            "b".repeat(64)
        );
    }

    private static String opaque(String prefix, char value) {
        return prefix + String.valueOf(value).repeat(64);
    }
}
