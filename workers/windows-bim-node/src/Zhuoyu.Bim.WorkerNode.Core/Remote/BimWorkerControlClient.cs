using Zhuoyu.Bim.WorkerNode.Protocol.V1;

namespace Zhuoyu.Bim.WorkerNode.Core;

public sealed partial class BimWorkerTrustedClient : IAttemptClaimClient
{
    public async Task<NodeRegistrationResponse> RegisterAsync(
        NodeRegistrationRequest request,
        CancellationToken cancellationToken)
    {
        ArgumentNullException.ThrowIfNull(request);
        NodeRegistrationResponse response = await PostJsonAsync<
            NodeRegistrationRequest,
            NodeRegistrationResponse>(
                BimWorkerRemoteRoutes.NodeRegistration,
                request,
                cancellationToken).ConfigureAwait(false);
        RequireResponseMetadata(response.Metadata, request.Metadata);
        if (!StringComparer.Ordinal.Equals(
                response.NodeId,
                request.Report.NodeId))
        {
            throw new BimWorkerTrustedClientException(
                "REGISTRATION_NODE_MISMATCH");
        }
        return response;
    }

    public async Task<AttemptClaimResponse> ClaimAsync(
        AttemptClaimRequest request,
        CancellationToken cancellationToken)
    {
        ArgumentNullException.ThrowIfNull(request);
        AttemptClaimResponse response = await PostJsonAsync<
            AttemptClaimRequest,
            AttemptClaimResponse>(
                BimWorkerRemoteRoutes.AttemptClaim,
                request,
                cancellationToken).ConfigureAwait(false);

        RequireResponseMetadata(response.Metadata, request.Metadata);
        if (response.Disposition == ClaimDisposition.CLAIMED)
        {
            ClaimedAttempt claimed = response.ClaimedAttempt!;
            if (!StringComparer.Ordinal.Equals(claimed.NodeId, request.NodeId))
            {
                throw new BimWorkerTrustedClientException(
                    "CLAIM_NODE_MISMATCH");
            }
            if (!request.Capabilities.Contains(claimed.Capability))
            {
                throw new BimWorkerTrustedClientException(
                    "CLAIM_CAPABILITY_MISMATCH");
            }
        }

        return response;
    }

    public async Task<NodeHeartbeatResponse> HeartbeatAsync(
        NodeHeartbeatRequest request,
        CancellationToken cancellationToken)
    {
        ArgumentNullException.ThrowIfNull(request);
        NodeHeartbeatResponse response = await PostJsonAsync<
            NodeHeartbeatRequest,
            NodeHeartbeatResponse>(
                BimWorkerRemoteRoutes.NodeHeartbeat,
                request,
                cancellationToken).ConfigureAwait(false);
        RequireResponseMetadata(response.Metadata, request.Metadata);
        if (!StringComparer.Ordinal.Equals(response.NodeId, request.NodeId))
        {
            throw new BimWorkerTrustedClientException(
                "HEARTBEAT_NODE_MISMATCH");
        }
        return response;
    }

    public async Task<NodeDrainResponse> DrainAsync(
        NodeDrainRequest request,
        CancellationToken cancellationToken)
    {
        ArgumentNullException.ThrowIfNull(request);
        NodeDrainResponse response = await PostJsonAsync<
            NodeDrainRequest,
            NodeDrainResponse>(
                BimWorkerRemoteRoutes.NodeDrain,
                request,
                cancellationToken).ConfigureAwait(false);
        RequireResponseMetadata(response.Metadata, request.Metadata);
        if (!StringComparer.Ordinal.Equals(response.NodeId, request.NodeId))
        {
            throw new BimWorkerTrustedClientException(
                "DRAIN_NODE_MISMATCH");
        }
        return response;
    }

    public async Task<AttemptLeaseRenewResponse> RenewAsync(
        AttemptLeaseRenewRequest request,
        CancellationToken cancellationToken)
    {
        ArgumentNullException.ThrowIfNull(request);
        AttemptLeaseRenewResponse response = await PostJsonAsync<
            AttemptLeaseRenewRequest,
            AttemptLeaseRenewResponse>(
                BimWorkerRemoteRoutes.AttemptLeaseRenew(
                    request.Binding.AttemptHandle),
                request,
                cancellationToken).ConfigureAwait(false);
        RequireResponseMetadata(response.Metadata, request.Metadata);
        RequireExactBinding(response.Binding, request.Binding);
        return response;
    }

    public async Task<AttemptFinalResponse> ReportFinalAsync(
        AttemptFinalReport request,
        CancellationToken cancellationToken)
    {
        ArgumentNullException.ThrowIfNull(request);
        AttemptFinalResponse response = await PostJsonAsync<
            AttemptFinalReport,
            AttemptFinalResponse>(
                BimWorkerRemoteRoutes.AttemptFinalStatus(
                    request.Binding.AttemptHandle),
                request,
                cancellationToken).ConfigureAwait(false);
        RequireResponseMetadata(response.Metadata, request.Metadata);
        if (!StringComparer.Ordinal.Equals(
                response.AttemptHandle,
                request.Binding.AttemptHandle))
        {
            throw new BimWorkerTrustedClientException(
                "FINAL_ATTEMPT_MISMATCH");
        }
        return response;
    }

    public async Task<AttemptCancelAcknowledgementResponse>
        AcknowledgeCancelAsync(
            AttemptCancelAcknowledgement request,
            CancellationToken cancellationToken)
    {
        ArgumentNullException.ThrowIfNull(request);
        AttemptCancelAcknowledgementResponse response = await PostJsonAsync<
            AttemptCancelAcknowledgement,
            AttemptCancelAcknowledgementResponse>(
                BimWorkerRemoteRoutes.AttemptCancelAcknowledgements(
                    request.Binding.AttemptHandle),
                request,
                cancellationToken).ConfigureAwait(false);
        RequireResponseMetadata(response.Metadata, request.Metadata);
        RequireExactBinding(response.Binding, request.Binding);
        return response;
    }

    public async Task<AttemptTerminalCleanupAuthorizationResponse>
        AuthorizeTerminalCleanupAsync(
            AttemptTerminalCleanupAuthorizationRequest request,
            CancellationToken cancellationToken)
    {
        ArgumentNullException.ThrowIfNull(request);
        AttemptTerminalCleanupAuthorizationResponse response =
            await PostJsonAsync<
                AttemptTerminalCleanupAuthorizationRequest,
                AttemptTerminalCleanupAuthorizationResponse>(
                    BimWorkerRemoteRoutes.AttemptTerminalCleanupAuthorization(
                        request.Binding.AttemptHandle),
                    request,
                    cancellationToken).ConfigureAwait(false);
        RequireResponseMetadata(response.Metadata, request.Metadata);
        RequireExactBinding(response.Binding, request.Binding);
        return response;
    }

    public async Task<AttemptTerminalCleanupAcknowledgementResponse>
        AcknowledgeTerminalCleanupAsync(
            AttemptTerminalCleanupAcknowledgement request,
            CancellationToken cancellationToken)
    {
        ArgumentNullException.ThrowIfNull(request);
        AttemptTerminalCleanupAcknowledgementResponse response =
            await PostJsonAsync<
                AttemptTerminalCleanupAcknowledgement,
                AttemptTerminalCleanupAcknowledgementResponse>(
                    BimWorkerRemoteRoutes.AttemptTerminalCleanupAcknowledgements(
                        request.Binding.AttemptHandle),
                    request,
                    cancellationToken).ConfigureAwait(false);
        RequireResponseMetadata(response.Metadata, request.Metadata);
        RequireExactBinding(response.Binding, request.Binding);
        if (!StringComparer.Ordinal.Equals(
                response.AuthorizationHandle,
                request.AuthorizationHandle)
            || response.Result != request.Result)
        {
            throw new BimWorkerTrustedClientException(
                "TERMINAL_CLEANUP_ACK_MISMATCH");
        }
        return response;
    }

    public async Task<AttemptRecoveryResponse> RecoverAsync(
        AttemptRecoveryRequest request,
        CancellationToken cancellationToken)
    {
        ArgumentNullException.ThrowIfNull(request);
        AttemptRecoveryResponse response = await PostJsonAsync<
            AttemptRecoveryRequest,
            AttemptRecoveryResponse>(
                BimWorkerRemoteRoutes.AttemptRecovery,
                request,
                cancellationToken).ConfigureAwait(false);
        RequireResponseMetadata(response.Metadata, request.Metadata);
        if (!StringComparer.Ordinal.Equals(response.NodeId, request.NodeId))
        {
            throw new BimWorkerTrustedClientException(
                "RECOVERY_NODE_MISMATCH");
        }
        string[] requestedAttempts = request.Candidates
            .Select(candidate => candidate.Binding.AttemptHandle)
            .ToArray();
        string[] decidedAttempts = response.Decisions
            .Select(decision => decision.AttemptHandle)
            .ToArray();
        if (!requestedAttempts.SequenceEqual(
                decidedAttempts,
                StringComparer.Ordinal))
        {
            throw new BimWorkerTrustedClientException(
                "RECOVERY_ATTEMPT_MISMATCH");
        }
        for (int index = 0; index < response.Decisions.Count; index++)
        {
            RecoveryCandidate candidate = request.Candidates[index];
            RecoveryDecision decision = response.Decisions[index];
            WorkerBinding? returnedBinding = decision.CleanupAuthorization?.Binding;
            if (decision.RefreshedAttempt is not null)
            {
                returnedBinding = new WorkerBinding(
                    decision.RefreshedAttempt.NodeId,
                    decision.RefreshedAttempt.AttemptHandle,
                    decision.RefreshedAttempt.LeaseEpoch,
                    decision.RefreshedAttempt.FencingTokenDigest);
            }
            if (returnedBinding is not null
                && returnedBinding != candidate.Binding)
            {
                throw new BimWorkerTrustedClientException(
                    "RECOVERY_BINDING_MISMATCH");
            }
        }
        return response;
    }
}
