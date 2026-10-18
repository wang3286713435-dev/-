package com.zhuoyu.delivery.visualization.bimlw.transfer.control.http;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerControlContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerRemoteGatewayRoutes;
import com.zhuoyu.delivery.visualization.bimlw.transfer.control.BimWorkerRemoteControlService;
import com.zhuoyu.delivery.visualization.bimlw.transfer.http.BimWorkerRemoteIdentityException;
import com.zhuoyu.delivery.visualization.bimlw.transfer.http.BimWorkerRemoteNodePrincipal;
import java.security.Principal;
import java.util.Objects;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** mTLS-only HTTP adapter for node lifecycle and remote attempt control. */
@RestController
@RequestMapping(BimWorkerRemoteGatewayRoutes.BASE)
@ConditionalOnProperty(
    name = "delivery.bim-lw.remote-gateway.enabled",
    havingValue = "true"
)
public final class BimWorkerRemoteControlController {

    private final BimWorkerRemoteControlService service;

    public BimWorkerRemoteControlController(
        BimWorkerRemoteControlService service
    ) {
        this.service = Objects.requireNonNull(service, "service");
    }

    @PostMapping("/nodes:register")
    public BimWorkerControlContracts.NodeRegistrationResponse register(
        Principal principal,
        @RequestBody BimWorkerControlContracts.NodeRegistrationRequest request
    ) {
        return service.register(request, requireNodeId(principal));
    }

    @PostMapping("/nodes:heartbeat")
    public BimWorkerControlContracts.NodeHeartbeatResponse nodeHeartbeat(
        Principal principal,
        @RequestBody BimWorkerControlContracts.NodeHeartbeatRequest request
    ) {
        return service.heartbeat(request, requireNodeId(principal));
    }

    @PostMapping("/nodes:drain")
    public BimWorkerControlContracts.NodeDrainResponse drain(
        Principal principal,
        @RequestBody BimWorkerControlContracts.NodeDrainRequest request
    ) {
        return service.drain(request, requireNodeId(principal));
    }

    @PostMapping("/attempts:claim")
    public BimWorkerControlContracts.AttemptClaimResponse claim(
        Principal principal,
        @RequestBody BimWorkerControlContracts.AttemptClaimRequest request
    ) {
        return service.claim(request, requireNodeId(principal));
    }

    @PostMapping("/attempts/{attemptHandle}:heartbeat")
    public BimWorkerControlContracts.AttemptLeaseRenewResponse attemptHeartbeat(
        Principal principal,
        @PathVariable String attemptHandle,
        @RequestBody BimWorkerControlContracts.AttemptLeaseRenewRequest request
    ) {
        requireSameAttempt(attemptHandle, request.binding().attemptHandle());
        return service.renewLease(request, requireNodeId(principal));
    }

    @PostMapping("/attempts/{attemptHandle}:final-status")
    public BimWorkerControlContracts.AttemptFinalResponse finalStatus(
        Principal principal,
        @PathVariable String attemptHandle,
        @RequestBody BimWorkerControlContracts.AttemptFinalReport request
    ) {
        requireSameAttempt(attemptHandle, request.binding().attemptHandle());
        return service.finalStatus(request, requireNodeId(principal));
    }

    @PostMapping("/attempts/{attemptHandle}/cancel-acknowledgements")
    public BimWorkerControlContracts.AttemptCancelAcknowledgementResponse
        acknowledgeCancellation(
            Principal principal,
            @PathVariable String attemptHandle,
            @RequestBody BimWorkerControlContracts
                .AttemptCancelAcknowledgement request
        ) {
        requireSameAttempt(attemptHandle, request.binding().attemptHandle());
        return service.acknowledgeCancellation(
            request,
            requireNodeId(principal)
        );
    }

    @PostMapping(
        "/attempts/{attemptHandle}/terminal-cleanup-authorization"
    )
    public BimWorkerControlContracts.AttemptTerminalCleanupAuthorizationResponse
        authorizeTerminalCleanup(
            Principal principal,
            @PathVariable String attemptHandle,
            @RequestBody BimWorkerControlContracts
                .AttemptTerminalCleanupAuthorizationRequest request
        ) {
        requireSameAttempt(attemptHandle, request.binding().attemptHandle());
        return service.authorizeTerminalCleanup(
            request,
            requireNodeId(principal)
        );
    }

    @PostMapping(
        "/attempts/{attemptHandle}/terminal-cleanup-acknowledgements"
    )
    public BimWorkerControlContracts
        .AttemptTerminalCleanupAcknowledgementResponse
        acknowledgeTerminalCleanup(
            Principal principal,
            @PathVariable String attemptHandle,
            @RequestBody BimWorkerControlContracts
                .AttemptTerminalCleanupAcknowledgement request
        ) {
        requireSameAttempt(attemptHandle, request.binding().attemptHandle());
        return service.acknowledgeTerminalCleanup(
            request,
            requireNodeId(principal)
        );
    }

    @PostMapping("/attempts:recover")
    public BimWorkerControlContracts.AttemptRecoveryResponse recover(
        Principal principal,
        @RequestBody BimWorkerControlContracts.AttemptRecoveryRequest request
    ) {
        return service.recover(request, requireNodeId(principal));
    }

    private static String requireNodeId(Principal principal) {
        if (principal instanceof BimWorkerRemoteNodePrincipal trusted) {
            return trusted.nodeId();
        }
        if (principal instanceof Authentication authentication
            && authentication.isAuthenticated()
            && authentication.getPrincipal()
                instanceof BimWorkerRemoteNodePrincipal trusted) {
            return trusted.nodeId();
        }
        throw new BimWorkerRemoteIdentityException(
            "worker device identity is unavailable"
        );
    }

    private static void requireSameAttempt(String path, String body) {
        if (!Objects.equals(path, body)) {
            throw new IllegalArgumentException(
                "attempt path does not match request body"
            );
        }
    }
}
