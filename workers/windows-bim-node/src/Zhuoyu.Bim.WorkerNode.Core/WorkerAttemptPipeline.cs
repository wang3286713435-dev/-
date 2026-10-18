using System.Security.Cryptography;
using System.Text;
using Wire = Zhuoyu.Bim.WorkerNode.Protocol.V1;

namespace Zhuoyu.Bim.WorkerNode.Core;

internal interface IWorkerRuntimeRemote : IAttemptClaimClient, IDisposable
{
    Task<Wire.NodeRegistrationResponse> RegisterAsync(
        Wire.NodeRegistrationRequest request,
        CancellationToken cancellationToken);

    Task<Wire.NodeHeartbeatResponse> HeartbeatAsync(
        Wire.NodeHeartbeatRequest request,
        CancellationToken cancellationToken);

    Task<Wire.NodeDrainResponse> DrainAsync(
        Wire.NodeDrainRequest request,
        CancellationToken cancellationToken);

    Task<Wire.AttemptLeaseRenewResponse> RenewAsync(
        Wire.AttemptLeaseRenewRequest request,
        CancellationToken cancellationToken);

    Task<Wire.AttemptFinalResponse> ReportFinalAsync(
        Wire.AttemptFinalReport request,
        CancellationToken cancellationToken);

    Task<Wire.AttemptTerminalCleanupAuthorizationResponse>
        AuthorizeTerminalCleanupAsync(
            Wire.AttemptTerminalCleanupAuthorizationRequest request,
            CancellationToken cancellationToken);

    Task<Wire.AttemptCancelAcknowledgementResponse> AcknowledgeCancelAsync(
        Wire.AttemptCancelAcknowledgement request,
        CancellationToken cancellationToken);

    Task<Wire.AttemptTerminalCleanupAcknowledgementResponse>
        AcknowledgeTerminalCleanupAsync(
            Wire.AttemptTerminalCleanupAcknowledgement request,
            CancellationToken cancellationToken);

    Task<Wire.AttemptRecoveryResponse> RecoverAsync(
        Wire.AttemptRecoveryRequest request,
        CancellationToken cancellationToken);

    Task<ExactSourceDownloadResult> DownloadExactSourceAsync(
        ExactSourceDownloadCommand command,
        CancellationToken cancellationToken);

    Task<ArtifactUploadResult> UploadArtifactPackageAsync(
        ArtifactUploadCommand command,
        CancellationToken cancellationToken);

    Task<Wire.PublicationStatusResponse> GetPublicationStatusAsync(
        WorkerAttemptContext attempt,
        string commandHandle,
        CancellationToken cancellationToken);

    Task<Wire.CleanupAuthorization> GetCleanupAuthorizationAsync(
        WorkerAttemptContext attempt,
        CancellationToken cancellationToken);

    Task<Wire.CleanupAcknowledgementResponse> AcknowledgeCleanupAsync(
        Wire.CleanupAcknowledgementRequest request,
        CancellationToken cancellationToken);
}

internal sealed class TrustedWorkerRuntimeRemote(
    BimWorkerTrustedClient client) : IWorkerRuntimeRemote
{
    private readonly BimWorkerTrustedClient client = client
        ?? throw new ArgumentNullException(nameof(client));

    public Task<Wire.NodeRegistrationResponse> RegisterAsync(
        Wire.NodeRegistrationRequest request,
        CancellationToken cancellationToken) =>
        client.RegisterAsync(request, cancellationToken);

    public Task<Wire.NodeHeartbeatResponse> HeartbeatAsync(
        Wire.NodeHeartbeatRequest request,
        CancellationToken cancellationToken) =>
        client.HeartbeatAsync(request, cancellationToken);

    public Task<Wire.NodeDrainResponse> DrainAsync(
        Wire.NodeDrainRequest request,
        CancellationToken cancellationToken) =>
        client.DrainAsync(request, cancellationToken);

    public Task<Wire.AttemptClaimResponse> ClaimAsync(
        Wire.AttemptClaimRequest request,
        CancellationToken cancellationToken) =>
        client.ClaimAsync(request, cancellationToken);

    public Task<Wire.AttemptLeaseRenewResponse> RenewAsync(
        Wire.AttemptLeaseRenewRequest request,
        CancellationToken cancellationToken) =>
        client.RenewAsync(request, cancellationToken);

    public Task<Wire.AttemptFinalResponse> ReportFinalAsync(
        Wire.AttemptFinalReport request,
        CancellationToken cancellationToken) =>
        client.ReportFinalAsync(request, cancellationToken);

    public Task<Wire.AttemptTerminalCleanupAuthorizationResponse>
        AuthorizeTerminalCleanupAsync(
            Wire.AttemptTerminalCleanupAuthorizationRequest request,
            CancellationToken cancellationToken) =>
        client.AuthorizeTerminalCleanupAsync(request, cancellationToken);

    public Task<Wire.AttemptCancelAcknowledgementResponse>
        AcknowledgeCancelAsync(
            Wire.AttemptCancelAcknowledgement request,
            CancellationToken cancellationToken) =>
        client.AcknowledgeCancelAsync(request, cancellationToken);

    public Task<Wire.AttemptTerminalCleanupAcknowledgementResponse>
        AcknowledgeTerminalCleanupAsync(
            Wire.AttemptTerminalCleanupAcknowledgement request,
            CancellationToken cancellationToken) =>
        client.AcknowledgeTerminalCleanupAsync(request, cancellationToken);

    public Task<Wire.AttemptRecoveryResponse> RecoverAsync(
        Wire.AttemptRecoveryRequest request,
        CancellationToken cancellationToken) =>
        client.RecoverAsync(request, cancellationToken);

    public Task<ExactSourceDownloadResult> DownloadExactSourceAsync(
        ExactSourceDownloadCommand command,
        CancellationToken cancellationToken) =>
        client.DownloadExactSourceAsync(command, cancellationToken);

    public Task<ArtifactUploadResult> UploadArtifactPackageAsync(
        ArtifactUploadCommand command,
        CancellationToken cancellationToken) =>
        client.UploadArtifactPackageAsync(command, cancellationToken);

    public Task<Wire.PublicationStatusResponse> GetPublicationStatusAsync(
        WorkerAttemptContext attempt,
        string commandHandle,
        CancellationToken cancellationToken) =>
        client.GetPublicationStatusAsync(
            attempt,
            commandHandle,
            cancellationToken);

    public Task<Wire.CleanupAuthorization> GetCleanupAuthorizationAsync(
        WorkerAttemptContext attempt,
        CancellationToken cancellationToken) =>
        client.GetCleanupAuthorizationAsync(attempt, cancellationToken);

    public Task<Wire.CleanupAcknowledgementResponse> AcknowledgeCleanupAsync(
        Wire.CleanupAcknowledgementRequest request,
        CancellationToken cancellationToken) =>
        client.AcknowledgeCleanupAsync(request, cancellationToken);

    public void Dispose() => client.Dispose();
}

internal sealed class WorkerAttemptPipeline
{
    private static readonly TimeSpan TerminalPublicationCompletionGrace =
        TimeSpan.FromSeconds(2);

    private readonly string nodeId;
    private readonly string agentBuildDigest;
    private readonly string workspaceRoot;
    private readonly TimeSpan publicationPollInterval;
    private readonly IWorkerRuntimeRemote remote;
    private readonly DurableWorkerState durableState;
    private readonly IWorkerAttemptHost host;
    private readonly TimeProvider timeProvider;
    private bool drainAfterAttempt;

    internal WorkerAttemptPipeline(
        string nodeId,
        string agentBuildDigest,
        string workspaceRoot,
        TimeSpan publicationPollInterval,
        IWorkerRuntimeRemote remote,
        DurableWorkerState durableState,
        IWorkerAttemptHost host,
        TimeProvider timeProvider)
    {
        this.nodeId = ContractValueValidation.RequireOpaqueHandle(
            nodeId,
            "bimnode_",
            nameof(nodeId));
        this.agentBuildDigest =
            ContractValueValidation.RequireLowercaseSha256(
                agentBuildDigest,
                nameof(agentBuildDigest));
        this.workspaceRoot = RequireWorkspaceRoot(workspaceRoot);
        if (publicationPollInterval <= TimeSpan.Zero
            || publicationPollInterval > TimeSpan.FromMinutes(1))
        {
            throw new ArgumentOutOfRangeException(
                nameof(publicationPollInterval));
        }
        this.publicationPollInterval = publicationPollInterval;
        this.remote = remote ?? throw new ArgumentNullException(nameof(remote));
        this.durableState = durableState
            ?? throw new ArgumentNullException(nameof(durableState));
        this.host = host ?? throw new ArgumentNullException(nameof(host));
        this.timeProvider = timeProvider
            ?? throw new ArgumentNullException(nameof(timeProvider));
    }

    internal async Task<WorkerCycleResult> TryRunOneAsync(
        WorkerClaimCapacity capacity,
        CancellationToken cancellationToken)
    {
        ArgumentNullException.ThrowIfNull(capacity);
        drainAfterAttempt = false;
        Wire.NodeCapability[] capabilities = capacity.Capabilities
            .Select(ToWire)
            .Distinct()
            .Order()
            .ToArray();
        DurableClaimAdoption adoption = await durableState.ClaimAndAdoptAsync(
            nodeId,
            () => new Wire.AttemptClaimRequest(
                ProtocolWireValidation.NewMetadata(timeProvider),
                nodeId,
                agentBuildDigest,
                capabilities,
                capacity.AvailableRvtSlots,
                capacity.AvailableIfcSlots),
            cancellationToken).ConfigureAwait(false);

        Wire.AttemptClaimResponse response = adoption.Response;
        if (response.Disposition != Wire.ClaimDisposition.CLAIMED)
        {
            WorkerCycleDisposition disposition = response.Disposition switch
            {
                Wire.ClaimDisposition.NO_WORK => WorkerCycleDisposition.NO_WORK,
                Wire.ClaimDisposition.DRAINED => WorkerCycleDisposition.DRAINED,
                _ => throw new InvalidOperationException(
                    "The platform returned an unknown claim disposition."),
            };
            return new WorkerCycleResult(
                disposition,
                null,
                null,
                response.RetryAfter);
        }

        try
        {
            return await RunClaimedAsync(
                response.ClaimedAttempt!,
                response.Execution!,
                cancellationToken).ConfigureAwait(false);
        }
        catch (WorkerLeaseCanceledException canceled)
        {
            return new WorkerCycleResult(
                WorkerCycleDisposition.CANCELED,
                canceled.AttemptHandle,
                canceled.JobHandle,
                null,
                drainAfterAttempt);
        }
    }

    internal async Task<WorkerCycleResult> ResumeAsync(
        Wire.ClaimedAttempt refreshedAttempt,
        Wire.AttemptExecutionDescriptor execution,
        CancellationToken cancellationToken)
    {
        ArgumentNullException.ThrowIfNull(refreshedAttempt);
        ArgumentNullException.ThrowIfNull(execution);
        return await RunClaimedAsync(
            refreshedAttempt,
            execution,
            cancellationToken).ConfigureAwait(false);
    }

    internal async Task<WorkerRecoveryResult> CompleteRecoveredCleanupAsync(
        Wire.RecoveryCleanupAuthorization recoveredAuthorization,
        string jobHandle,
        CancellationToken cancellationToken)
    {
        ArgumentNullException.ThrowIfNull(recoveredAuthorization);
        VersionedAttemptSnapshot snapshot;
        try
        {
            snapshot = durableState.Load(
                recoveredAuthorization.Binding.AttemptHandle);
            RequireExactBinding(snapshot, recoveredAuthorization.Binding);
        }
        catch (Exception error)
        {
            MarkSafeFailureStage(
                error,
                "RECOVERY_SNAPSHOT_LOAD_FAILED");
            throw;
        }
        if (recoveredAuthorization.TerminalStatus
            != Wire.ServerAttemptStatus.SUCCEEDED)
        {
            await CompleteRecoveredTerminalCleanupAsync(
                recoveredAuthorization,
                snapshot,
                jobHandle,
                cancellationToken).ConfigureAwait(false);
            return new WorkerRecoveryResult(
                recoveredAuthorization.Binding.AttemptHandle,
                WorkerRecoveryAction.CLEANED);
        }
        Wire.CleanupAuthorization authorization;
        try
        {
            authorization = new Wire.CleanupAuthorization(
                recoveredAuthorization.AuthorizationHandle,
                recoveredAuthorization.CleanupCredential,
                recoveredAuthorization.Binding,
                recoveredAuthorization.PublicationHandle,
                recoveredAuthorization.BatchHandle,
                recoveredAuthorization.ArtifactSetDigest,
                recoveredAuthorization.IssuedAt,
                recoveredAuthorization.ExpiresAt);
        }
        catch (Exception error)
        {
            MarkSafeFailureStage(
                error,
                "RECOVERY_PUBLICATION_AUTHORIZATION_INVALID");
            throw;
        }
        if (!snapshot.Snapshot.PublicationReady
            && snapshot.Snapshot.State is AttemptState.FAILED
                or AttemptState.AWAITING_PUBLICATION)
        {
            try
            {
                snapshot = durableState.ReconcileCleanupAuthorized(
                    authorization);
            }
            catch (Exception error)
            {
                MarkSafeFailureStage(
                    error,
                    "RECOVERY_PLATFORM_READY_RESTORE_FAILED");
                throw;
            }
        }
        if (!snapshot.Snapshot.PublicationReady)
        {
            var error = new InvalidOperationException(
                "Recovered cleanup requires a persisted READY publication.");
            MarkSafeFailureStage(
                error,
                "RECOVERY_PLATFORM_READY_MISSING");
            throw error;
        }
        if (!snapshot.Snapshot.CleanupAuthorized
            || snapshot.Snapshot.State is AttemptState.CLEANUP_ALLOWED
                or AttemptState.CLEANING
                or AttemptState.AWAITING_CLEANUP_ACK)
        {
            try
            {
                snapshot = durableState.ReconcileCleanupAuthorized(
                    authorization);
            }
            catch (Exception error)
            {
                MarkSafeFailureStage(
                    error,
                    "RECOVERY_PUBLICATION_IDENTITY_MISMATCH");
                throw;
            }
        }
        await CompleteCleanupAsync(
            authorization.Binding,
            authorization,
            snapshot,
            jobHandle,
            cancellationToken).ConfigureAwait(false);
        return new WorkerRecoveryResult(
            authorization.Binding.AttemptHandle,
            WorkerRecoveryAction.CLEANED);
    }

    internal async Task<WorkerRecoveryResult>
        ReplayPersistedCleanupAcknowledgementAsync(
            VersionedAttemptSnapshot persisted,
            string jobHandle,
            CancellationToken cancellationToken)
    {
        ArgumentNullException.ThrowIfNull(persisted);
        AttemptSnapshot snapshot = persisted.Snapshot;
        if (snapshot.State != AttemptState.AWAITING_CLEANUP_ACK
            || snapshot.Binding is not AttemptBinding binding
            || snapshot.CleanupAuthorization is not CleanupAuthorization authorization
            || snapshot.CleanupAcknowledgementRequestId is null)
        {
            throw new InvalidOperationException(
                "Persisted cleanup acknowledgement replay requires the exact "
                + "awaiting acknowledgement evidence.");
        }

        var wireBinding = new Wire.WorkerBinding(
            binding.NodeId,
            binding.AttemptHandle,
            binding.LeaseEpoch,
            binding.FencingTokenDigest);
        var wireAuthorization = new Wire.CleanupAuthorization(
            authorization.AuthorizationId,
            authorization.Credential,
            wireBinding,
            authorization.PublicationId,
            authorization.BatchHandle,
            authorization.ArtifactSetDigest,
            authorization.IssuedAt,
            authorization.ExpiresAt);
        await CompleteCleanupAsync(
            wireBinding,
            wireAuthorization,
            persisted,
            jobHandle,
            cancellationToken).ConfigureAwait(false);
        return new WorkerRecoveryResult(
            binding.AttemptHandle,
            WorkerRecoveryAction.CLEANED);
    }

    private async Task CompleteRecoveredTerminalCleanupAsync(
        Wire.RecoveryCleanupAuthorization authorization,
        VersionedAttemptSnapshot snapshot,
        string jobHandle,
        CancellationToken cancellationToken)
    {
        AttemptState expected = authorization.TerminalStatus switch
        {
            Wire.ServerAttemptStatus.RETRYABLE_FAILED
                or Wire.ServerAttemptStatus.FINAL_FAILED => AttemptState.FAILED,
            Wire.ServerAttemptStatus.CANCELED => AttemptState.CANCELLED,
            _ => throw new InvalidOperationException(
                "Recovery did not provide a safely cleanable terminal status."),
        };
        try
        {
            if (snapshot.Snapshot.State != expected)
            {
                // The platform terminal decision is fenced to the exact durable
                // binding. A process or network failure can leave the local
                // snapshot in an earlier active phase after the platform has
                // already made that same attempt terminal. Reconcile only through
                // the normal state machine so terminal, completed, or mismatched
                // snapshots still fail closed.
                snapshot = durableState.Advance(
                    authorization.Binding,
                    expected);
            }
        }
        catch (Exception error)
        {
            MarkSafeFailureStage(
                error,
                "RECOVERY_STATE_RECONCILE_FAILED");
            throw;
        }

        WorkerCleanupResult cleanup;
        try
        {
            cleanup = await host.CleanupAsync(
                CreateTerminalCleanupRequest(authorization, jobHandle),
                cancellationToken).ConfigureAwait(false);
        }
        catch (Exception error)
        {
            MarkSafeFailureStage(
                error,
                "RECOVERY_LOCAL_CLEANUP_FAILED");
            throw;
        }
        Wire.AttemptCleanupResult result = cleanup.Outcome switch
        {
            WorkerCleanupOutcome.DELETED => Wire.AttemptCleanupResult.DELETED,
            WorkerCleanupOutcome.ALREADY_ABSENT =>
                Wire.AttemptCleanupResult.ALREADY_ABSENT,
            _ => throw new InvalidOperationException(
                "The host returned an unknown cleanup result."),
        };
        var acknowledgement = new Wire.AttemptTerminalCleanupAcknowledgement(
            CreateTerminalCleanupMetadata(
                authorization,
                jobHandle,
                cleanup,
                result),
            authorization.Binding,
            authorization.AuthorizationHandle,
            authorization.CleanupCredential,
            result,
            null,
            null,
            cleanup.EvidenceDigest,
            cleanup.CompletedAt);
        Wire.AttemptTerminalCleanupAcknowledgementResponse response;
        try
        {
            response = await remote.AcknowledgeTerminalCleanupAsync(
                    acknowledgement,
                    cancellationToken)
                .ConfigureAwait(false);
        }
        catch (Exception error)
        {
            MarkSafeFailureStage(
                error,
                "RECOVERY_PLATFORM_ACK_FAILED");
            throw;
        }
        RequireExactBinding(authorization.Binding, response.Binding);
        if (!response.Accepted
            || !StringComparer.Ordinal.Equals(
                response.AuthorizationHandle,
                authorization.AuthorizationHandle)
            || response.Result != result)
        {
            throw new InvalidOperationException(
                "The platform did not acknowledge terminal cleanup.");
        }
        WorkerCleanupAcknowledgement hostAcknowledgement =
            CreateTerminalCleanupAcknowledgement(
                authorization,
                jobHandle,
                cleanup,
                response);
        try
        {
            await host.ConfirmCleanupAcknowledgedAsync(
                hostAcknowledgement,
                cancellationToken).ConfigureAwait(false);
            _ = durableState.ConfirmTerminalCleanupAcknowledged(
                authorization.Binding,
                new TerminalCleanupCompletion(
                    expected,
                    authorization.Binding.ToCoreBinding(),
                    jobHandle,
                    authorization.AuthorizationHandle,
                    TerminalCleanupAuthorizationDigest(authorization),
                    acknowledgement.Metadata.RequestId,
                    response.ReceiptHandle,
                    cleanup.Outcome,
                    cleanup.EvidenceDigest,
                    hostAcknowledgement.DataHubAcknowledgementDigest,
                    cleanup.CompletedAt,
                    response.ServerTime));
            await host.FinalizeCompletedAsync(
                authorization.Binding.AttemptHandle,
                cancellationToken).ConfigureAwait(false);
        }
        catch (Exception error)
        {
            MarkSafeFailureStage(
                error,
                "RECOVERY_LOCAL_FINALIZE_FAILED");
            throw;
        }
    }

    private static void MarkSafeFailureStage(
        Exception error,
        string safeFailureCode)
    {
        if (!error.Data.Contains("BimWorkerSafeFailureCode"))
        {
            error.Data["BimWorkerSafeFailureCode"] = safeFailureCode;
        }
    }

    private async Task<WorkerCycleResult> RunClaimedAsync(
        Wire.ClaimedAttempt claimed,
        Wire.AttemptExecutionDescriptor execution,
        CancellationToken cancellationToken)
    {
        RequireClaimMatchesRuntime(claimed);
        var binding = new Wire.WorkerBinding(
            claimed.NodeId,
            claimed.AttemptHandle,
            claimed.LeaseEpoch,
            claimed.FencingTokenDigest);
        var context = new WorkerAttemptContext(
            binding,
            claimed.AttemptCredential);
        WorkerAttemptDescription description = Describe(claimed, execution);
        VersionedAttemptSnapshot persisted = durableState.Load(
            claimed.AttemptHandle);

        if (persisted.Snapshot.State == AttemptState.COMPLETED)
        {
            return Completed(claimed);
        }

        string commandHandle = StableCommandHandle(claimed.AttemptHandle);
        bool reconcilePendingPublicationUpload =
            persisted.Snapshot.State == AttemptState.AWAITING_PUBLICATION
            && !persisted.Snapshot.PublicationReady;
        if (persisted.Snapshot.State != AttemptState.AWAITING_PUBLICATION
            && persisted.Snapshot.State is not AttemptState.CLEANUP_ALLOWED
            and not AttemptState.CLEANING
            and not AttemptState.AWAITING_CLEANUP_ACK)
        {
            try
            {
                persisted = await ExecuteAndUploadArtifactPackageAsync(
                    claimed,
                    description,
                    binding,
                    context,
                    commandHandle,
                    persisted,
                    cancellationToken).ConfigureAwait(false);
            }
            catch (WorkerAttemptExecutionException failure)
            {
                return await ReportFailedAttemptAndCleanupAsync(
                    claimed,
                    execution,
                    binding,
                    context,
                    failure,
                    cancellationToken).ConfigureAwait(false);
            }
        }

        if (reconcilePendingPublicationUpload)
        {
            // A crash can persist the local AWAITING_PUBLICATION phase before
            // the platform has durably received every multipart member. Re-run
            // the deterministic export and idempotent upload command before
            // polling READY. The server will skip already accepted members and
            // resume only the incomplete ones.
            persisted = await ExecuteAndUploadArtifactPackageAsync(
                claimed,
                description,
                binding,
                context,
                commandHandle,
                persisted,
                cancellationToken).ConfigureAwait(false);
        }

        if (persisted.Snapshot.State == AttemptState.AWAITING_PUBLICATION
            && !persisted.Snapshot.PublicationReady)
        {
            Wire.PublicationStatusResponse publication =
                await RunWithLeaseAsync(
                    context,
                    claimed.JobHandle,
                    Wire.LocalAttemptPhase.AWAITING_PUBLICATION,
                    () => 0,
                    phaseToken => WaitForReadyAsync(
                        context,
                        commandHandle,
                        phaseToken),
                    cancellationToken).ConfigureAwait(false);
            persisted = durableState.ConfirmPublicationReady(publication);
            Wire.CleanupAuthorization authorization =
                publication.CleanupAuthorization
                ?? await remote.GetCleanupAuthorizationAsync(
                    context,
                    cancellationToken).ConfigureAwait(false);
            persisted = durableState.ConfirmCleanupAuthorized(authorization);
        }
        else if (persisted.Snapshot.State == AttemptState.AWAITING_PUBLICATION
            && !persisted.Snapshot.CleanupAuthorized)
        {
            Wire.CleanupAuthorization authorization =
                await remote.GetCleanupAuthorizationAsync(
                    context,
                    cancellationToken).ConfigureAwait(false);
            persisted = durableState.ConfirmCleanupAuthorized(authorization);
        }

        CleanupAuthorization coreAuthorization =
            persisted.Snapshot.CleanupAuthorization
            ?? throw new InvalidOperationException(
                "The platform did not provide cleanup authorization.");
        var wireAuthorization = new Wire.CleanupAuthorization(
            coreAuthorization.AuthorizationId,
            coreAuthorization.Credential,
            binding,
            coreAuthorization.PublicationId,
            coreAuthorization.BatchHandle,
            coreAuthorization.ArtifactSetDigest,
            coreAuthorization.IssuedAt,
            coreAuthorization.ExpiresAt);
        await CompleteCleanupAsync(
            binding,
            wireAuthorization,
            persisted,
            claimed.JobHandle,
            cancellationToken).ConfigureAwait(false);
        return Completed(claimed);
    }

    private async Task<WorkerCycleResult> ReportFailedAttemptAndCleanupAsync(
        Wire.ClaimedAttempt claimed,
        Wire.AttemptExecutionDescriptor execution,
        Wire.WorkerBinding binding,
        WorkerAttemptContext context,
        WorkerAttemptExecutionException failure,
        CancellationToken cancellationToken)
    {
        Wire.ServerAttemptStatus terminalStatus = failure.Disposition switch
        {
            WorkerAttemptFailureDisposition.RETRYABLE =>
                Wire.ServerAttemptStatus.RETRYABLE_FAILED,
            WorkerAttemptFailureDisposition.FINAL =>
                Wire.ServerAttemptStatus.FINAL_FAILED,
            _ => throw new InvalidOperationException(
                "The worker returned an unknown failure disposition."),
        };
        DateTimeOffset finishedAt = timeProvider.GetUtcNow();
        var report = new Wire.AttemptFinalReport(
            ProtocolWireValidation.NewMetadata(timeProvider),
            binding,
            context.AttemptCredential,
            terminalStatus,
            failure.FailureCode,
            failure.FailureSummary,
            FailureEvidenceDigest(claimed, execution, failure),
            finishedAt);
        Wire.AttemptFinalResponse final;
        try
        {
            final = await remote.ReportFinalAsync(report, cancellationToken)
                .ConfigureAwait(false);
        }
        catch (Exception error)
        {
            MarkSafeFailureStage(error, "ATTEMPT_FINAL_REPORT_FAILED");
            throw;
        }
        if (!final.Accepted || final.ServerStatus != terminalStatus)
        {
            var rejected = new InvalidOperationException(
                "The platform did not accept the classified attempt failure.");
            MarkSafeFailureStage(rejected, "ATTEMPT_FINAL_REPORT_REJECTED");
            throw rejected;
        }

        VersionedAttemptSnapshot persisted = durableState.Advance(
            binding,
            AttemptState.FAILED);
        var authorizationRequest =
            new Wire.AttemptTerminalCleanupAuthorizationRequest(
                ProtocolWireValidation.NewMetadata(timeProvider),
                binding,
                context.AttemptCredential);
        Wire.AttemptTerminalCleanupAuthorizationResponse authorized;
        try
        {
            authorized = await remote.AuthorizeTerminalCleanupAsync(
                    authorizationRequest,
                    cancellationToken)
                .ConfigureAwait(false);
        }
        catch (Exception error)
        {
            MarkSafeFailureStage(
                error,
                "ATTEMPT_TERMINAL_CLEANUP_AUTHORIZE_FAILED");
            throw;
        }
        if (authorized.TerminalStatus != terminalStatus)
        {
            var mismatch = new InvalidOperationException(
                "Terminal cleanup authorization did not match the failure report.");
            MarkSafeFailureStage(
                mismatch,
                "ATTEMPT_TERMINAL_CLEANUP_STATUS_MISMATCH");
            throw mismatch;
        }
        var recoveryAuthorization = new Wire.RecoveryCleanupAuthorization(
            authorized.Binding,
            authorized.AuthorizationHandle,
            authorized.CleanupCredential,
            authorized.TerminalStatus,
            null,
            null,
            null,
            authorized.IssuedAt,
            authorized.ExpiresAt);
        await CompleteRecoveredTerminalCleanupAsync(
            recoveryAuthorization,
            persisted,
            claimed.JobHandle,
            cancellationToken).ConfigureAwait(false);
        return new WorkerCycleResult(
            WorkerCycleDisposition.FAILED,
            claimed.AttemptHandle,
            claimed.JobHandle,
            null,
            drainAfterAttempt);
    }

    private static string FailureEvidenceDigest(
        Wire.ClaimedAttempt claimed,
        Wire.AttemptExecutionDescriptor execution,
        WorkerAttemptExecutionException failure)
    {
        string canonical = string.Join(
            '\n',
            "worker-attempt-failure-evidence-v1",
            claimed.NodeId,
            claimed.AttemptHandle,
            claimed.JobHandle,
            claimed.LeaseEpoch.ToString(
                System.Globalization.CultureInfo.InvariantCulture),
            claimed.FencingTokenDigest,
            claimed.Source.SourceHandle,
            claimed.Source.SourceBindingDigest,
            execution.ConfigDigest,
            execution.PackagePlan.PlanDigest,
            failure.Disposition.ToString(),
            failure.FailureCode);
        return Convert.ToHexString(
                SHA256.HashData(Encoding.UTF8.GetBytes(canonical)))
            .ToLowerInvariant();
    }

    private async Task<VersionedAttemptSnapshot>
        ExecuteAndUploadArtifactPackageAsync(
            Wire.ClaimedAttempt claimed,
            WorkerAttemptDescription description,
            Wire.WorkerBinding binding,
            WorkerAttemptContext context,
            string commandHandle,
            VersionedAttemptSnapshot persisted,
            CancellationToken cancellationToken)
    {
        WorkerPreparedWorkspace workspace = await host.PrepareWorkspaceAsync(
            description,
            cancellationToken).ConfigureAwait(false);
        string sourceRelative = RequireRelativePath(
            workspace.SourceRelativePath,
            nameof(workspace.SourceRelativePath));
        string artifactRelative = RequireRelativePath(
            workspace.ArtifactRelativeDirectory,
            nameof(workspace.ArtifactRelativeDirectory));

        if (persisted.Snapshot.State == AttemptState.CLAIMED)
        {
            persisted = durableState.Advance(
                binding,
                AttemptState.DOWNLOADING);
        }

        ExactSourceDownloadResult source = await RunWithLeaseAsync(
            context,
            claimed.JobHandle,
            Wire.LocalAttemptPhase.DOWNLOADING,
            () => 0,
            phaseToken => remote.DownloadExactSourceAsync(
                new ExactSourceDownloadCommand(
                    context,
                    claimed.Source,
                    sourceRelative),
                phaseToken),
            cancellationToken).ConfigureAwait(false);

        if (persisted.Snapshot.State == AttemptState.DOWNLOADING)
        {
            persisted = durableState.Advance(
                binding,
                AttemptState.CONVERTING);
        }

        string artifactOutput = ResolveWorkspacePath(artifactRelative);
        Directory.CreateDirectory(artifactOutput);
        var progress = new InlineWorkerProgress();
        WorkerArtifactPackage package = await RunWithLeaseAsync(
            context,
            claimed.JobHandle,
            Wire.LocalAttemptPhase.CONVERTING,
            () => progress.BasisPoints,
            phaseToken => host.ExecuteAsync(
                description,
                source.FullPath,
                artifactOutput,
                progress,
                phaseToken),
            cancellationToken).ConfigureAwait(false);

        if (persisted.Snapshot.State == AttemptState.CONVERTING)
        {
            persisted = durableState.Advance(
                binding,
                AttemptState.UPLOADING);
        }

        ArtifactUploadCommand upload = CreateUploadCommand(
            context,
            commandHandle,
            package,
            artifactRelative);
        ArtifactUploadResult uploaded = await RunWithLeaseAsync(
            context,
            claimed.JobHandle,
            Wire.LocalAttemptPhase.UPLOADING,
            () => 0,
            phaseToken => remote.UploadArtifactPackageAsync(
                upload,
                phaseToken),
            cancellationToken).ConfigureAwait(false);
        if (uploaded.State is not (
                Wire.FinalizeState.UPLOAD_COMPLETE
                or Wire.FinalizeState.OUTCOME_UNKNOWN)
            || !ProtocolWireValidation.FixedDigestEquals(
                uploaded.InventoryDigest,
                package.InventoryDigest))
        {
            throw new InvalidOperationException(
                "The artifact package was not durably finalized.");
        }

        if (persisted.Snapshot.State == AttemptState.UPLOADING)
        {
            persisted = durableState.Advance(
                binding,
                AttemptState.AWAITING_PUBLICATION);
        }
        return persisted;
    }

    private async Task CompleteCleanupAsync(
        Wire.WorkerBinding binding,
        Wire.CleanupAuthorization authorization,
        VersionedAttemptSnapshot persisted,
        string jobHandle,
        CancellationToken cancellationToken)
    {
        string safeFailureStage = "PUBLICATION_CLEANUP_BEGIN_FAILED";
        try
        {
            if (persisted.Snapshot.State == AttemptState.CLEANUP_ALLOWED)
            {
                persisted = durableState.BeginLocalCleanup(binding);
            }

            if (persisted.Snapshot.State == AttemptState.CLEANING)
            {
                safeFailureStage = "PUBLICATION_HOST_CLEANUP_FAILED";
                WorkerCleanupResult cleanup = await host.CleanupAsync(
                    new WorkerCleanupRequest(
                        binding.AttemptHandle,
                        ContractValueValidation.RequireOpaqueHandle(
                            jobHandle,
                            "bimjob_",
                            nameof(jobHandle)),
                        binding.NodeId,
                        binding.LeaseEpoch,
                        binding.FencingTokenDigest,
                        WorkerCleanupAuthorizationKind.PUBLISHED_ARTIFACT,
                        authorization.AuthorizationHandle,
                        null,
                        authorization.PublicationHandle,
                        authorization.BatchHandle,
                        authorization.ArtifactSetDigest,
                        CleanupAuthorizationDigest(authorization),
                        authorization.IssuedAt,
                        authorization.ExpiresAt),
                    cancellationToken).ConfigureAwait(false);
                LocalCleanupOutcome outcome = cleanup.Outcome switch
                {
                    WorkerCleanupOutcome.DELETED => LocalCleanupOutcome.DELETED,
                    WorkerCleanupOutcome.ALREADY_ABSENT =>
                        LocalCleanupOutcome.ALREADY_ABSENT,
                    _ => throw new InvalidOperationException(
                        "The host returned an unknown cleanup result."),
                };
                safeFailureStage = "PUBLICATION_CLEANUP_RESULT_PERSIST_FAILED";
                persisted = durableState.RecordLocalCleanupResult(
                    binding,
                    outcome,
                    cleanup.EvidenceDigest);
            }

            safeFailureStage = "PUBLICATION_CLEANUP_BOUNDARY_INVALID";
            if (persisted.Snapshot.State != AttemptState.AWAITING_CLEANUP_ACK)
            {
                if (persisted.Snapshot.State == AttemptState.COMPLETED) return;
                throw new InvalidOperationException(
                    "Cleanup did not reach the acknowledgement boundary.");
            }

            LocalCleanupResult local = persisted.Snapshot.CleanupResult!;
            Wire.Metadata metadata;
            if (persisted.Snapshot.CleanupAcknowledgementRequestId is string requestId)
            {
                metadata = new Wire.Metadata(
                    Wire.BimWorkerProtocolV1.Version,
                    requestId,
                    timeProvider.GetUtcNow());
            }
            else
            {
                metadata = ProtocolWireValidation.NewMetadata(timeProvider);
                safeFailureStage = "PUBLICATION_CLEANUP_ACK_REQUEST_PERSIST_FAILED";
                persisted = durableState.RegisterCleanupAcknowledgementRequest(
                    binding,
                    metadata.RequestId);
            }
            Wire.CleanupResult result = local.Outcome switch
            {
                LocalCleanupOutcome.DELETED => Wire.CleanupResult.DELETED,
                LocalCleanupOutcome.ALREADY_ABSENT =>
                    Wire.CleanupResult.ALREADY_ABSENT,
                _ => throw new InvalidOperationException(
                    "The persisted cleanup result is invalid."),
            };
            var request = new Wire.CleanupAcknowledgementRequest(
                metadata,
                binding,
                authorization.AuthorizationHandle,
                authorization.CleanupCredential,
                authorization.PublicationHandle,
                authorization.BatchHandle,
                authorization.ArtifactSetDigest,
                result,
                null,
                null,
                local.EvidenceDigest,
                local.CompletedAt);
            safeFailureStage = "PUBLICATION_CLEANUP_ACK_REMOTE_FAILED";
            Wire.CleanupAcknowledgementResponse response =
                await remote.AcknowledgeCleanupAsync(
                    request,
                    cancellationToken).ConfigureAwait(false);
            safeFailureStage = "PUBLICATION_CLEANUP_ACK_VERIFY_FAILED";
            _ = CleanupAcknowledgementVerifier.Verify(
                persisted.Snapshot,
                binding.ToCoreBinding(),
                request.ToCoreEvidence(),
                response.ToCoreEvidence());
            safeFailureStage = "PUBLICATION_HOST_ACK_CONFIRM_FAILED";
            await host.ConfirmCleanupAcknowledgedAsync(
                CreatePublishedCleanupAcknowledgement(
                    request,
                    response,
                    jobHandle,
                    CleanupAuthorizationDigest(authorization)),
                cancellationToken).ConfigureAwait(false);
            safeFailureStage = "PUBLICATION_CLEANUP_ACK_PERSIST_FAILED";
            _ = durableState.ConfirmCleanupAcknowledged(request, response);
            safeFailureStage = "PUBLICATION_HOST_FINALIZE_FAILED";
            await host.FinalizeCompletedAsync(
                binding.AttemptHandle,
                cancellationToken).ConfigureAwait(false);
        }
        catch (Exception error)
        {
            MarkSafeFailureStage(error, safeFailureStage);
            throw;
        }
    }

    private async Task<Wire.PublicationStatusResponse> WaitForReadyAsync(
        WorkerAttemptContext context,
        string commandHandle,
        CancellationToken cancellationToken)
    {
        while (true)
        {
            Wire.PublicationStatusResponse status =
                await remote.GetPublicationStatusAsync(
                    context,
                    commandHandle,
                    cancellationToken).ConfigureAwait(false);
            if (status.State == Wire.PublicationState.READY_PUBLISHED)
            {
                return status;
            }
            if (status.State is Wire.PublicationState.FAILED
                or Wire.PublicationState.CANCELED
                or Wire.PublicationState.SUPERSEDED)
            {
                throw new InvalidOperationException(
                    "The platform rejected publication of the artifact package.");
            }
            await Task.Delay(
                publicationPollInterval,
                timeProvider,
                cancellationToken).ConfigureAwait(false);
        }
    }

    private async Task<T> RunWithLeaseAsync<T>(
        WorkerAttemptContext context,
        string jobHandle,
        Wire.LocalAttemptPhase phase,
        Func<int> progressBasisPoints,
        Func<CancellationToken, Task<T>> operation,
        CancellationToken cancellationToken)
    {
        LeaseMonitorResult initial;
        try
        {
            initial = await RenewLeaseOnceAsync(
                context,
                phase,
                progressBasisPoints,
                cancellationToken).ConfigureAwait(false);
        }
        catch (Exception) when (!cancellationToken.IsCancellationRequested)
        {
            await host.StopAndQuarantineAsync(
                new WorkerQuarantineRequest(
                    context.Binding.AttemptHandle,
                    "LEASE_RENEWAL_FAILED"),
                CancellationToken.None).ConfigureAwait(false);
            throw;
        }
        if (initial.CancellationReason is Wire.CancellationReason initialReason)
        {
            await QuarantineAndAcknowledgeCancellationAsync(
                context,
                jobHandle,
                phase,
                initialReason,
                cancellationToken).ConfigureAwait(false);
            throw new WorkerLeaseCanceledException(
                context.Binding.AttemptHandle,
                jobHandle);
        }

        using var workCancellation = CancellationTokenSource
            .CreateLinkedTokenSource(cancellationToken);
        using var monitorCancellation = CancellationTokenSource
            .CreateLinkedTokenSource(cancellationToken);
        Task<LeaseMonitorResult> monitor = MonitorLeaseAsync(
            context,
            phase,
            progressBasisPoints,
            initial.LeaseExpiresAt,
            workCancellation,
            monitorCancellation.Token);
        Task<T> work;
        try
        {
            work = operation(workCancellation.Token);
        }
        catch
        {
            monitorCancellation.Cancel();
            await StopMonitorAsync(monitor, monitorCancellation.Token)
                .ConfigureAwait(false);
            throw;
        }

        bool workCompletedFirst = await WorkCompletedFirstAsync(work, monitor)
            .ConfigureAwait(false);
        if (!workCompletedFirst)
        {
            LeaseMonitorResult decision;
            try
            {
                decision = await monitor.ConfigureAwait(false);
            }
            catch (Exception) when (!cancellationToken.IsCancellationRequested)
            {
                if (phase == Wire.LocalAttemptPhase.AWAITING_PUBLICATION)
                {
                    Task completed = await Task.WhenAny(
                            work,
                            Task.Delay(
                                TerminalPublicationCompletionGrace,
                                cancellationToken))
                        .ConfigureAwait(false);
                    if (completed == work && work.IsCompletedSuccessfully)
                    {
                        // READY terminalizes the server attempt. Its response
                        // can arrive just after the already in-flight renewal
                        // is rejected, so prefer the durable READY response.
                        return await work.ConfigureAwait(false);
                    }
                }
                workCancellation.Cancel();
                await host.StopAndQuarantineAsync(
                    new WorkerQuarantineRequest(
                        context.Binding.AttemptHandle,
                        "LEASE_MONITOR_FAILED"),
                    CancellationToken.None).ConfigureAwait(false);
                await ObserveStoppedWorkAsync(work, workCancellation.Token)
                    .ConfigureAwait(false);
                throw;
            }

            Wire.CancellationReason reason = decision.CancellationReason
                ?? throw new InvalidOperationException(
                    "Lease monitoring stopped without a cancellation decision.");
            workCancellation.Cancel();
            await host.StopAndQuarantineAsync(
                new WorkerQuarantineRequest(
                    context.Binding.AttemptHandle,
                    "LEASE_CANCEL_" + reason),
                cancellationToken).ConfigureAwait(false);
            await ObserveStoppedWorkAsync(work, workCancellation.Token)
                .ConfigureAwait(false);
            await AcknowledgeCancellationAsync(
                context,
                phase,
                reason,
                cancellationToken).ConfigureAwait(false);
            throw new WorkerLeaseCanceledException(
                context.Binding.AttemptHandle,
                jobHandle);
        }

        T result;
        try
        {
            result = await work.ConfigureAwait(false);
        }
        catch (WorkerLeaseCanceledException)
        {
            throw;
        }
        catch
        {
            monitorCancellation.Cancel();
            LeaseMonitorResult? decision = null;
            try
            {
                decision = await StopMonitorAsync(
                    monitor,
                    monitorCancellation.Token).ConfigureAwait(false);
            }
            catch (Exception) when (!cancellationToken.IsCancellationRequested)
            {
                // The phase operation already failed first. Preserve that
                // actionable error instead of replacing it with a trailing
                // monitor failure caused by cancellation.
            }
            if (decision?.CancellationReason is Wire.CancellationReason reason)
            {
                await QuarantineAndAcknowledgeCancellationAsync(
                    context,
                    jobHandle,
                    phase,
                    reason,
                    cancellationToken).ConfigureAwait(false);
                throw new WorkerLeaseCanceledException(
                    context.Binding.AttemptHandle,
                    jobHandle);
            }
            throw;
        }

        monitorCancellation.Cancel();
        LeaseMonitorResult? trailing;
        try
        {
            trailing = phase == Wire.LocalAttemptPhase.AWAITING_PUBLICATION
                ? await StopTerminalPublicationMonitorAsync(
                    monitor,
                    monitorCancellation.Token).ConfigureAwait(false)
                : await StopMonitorAsync(
                    monitor,
                    monitorCancellation.Token).ConfigureAwait(false);
        }
        catch (Exception) when (
            phase == Wire.LocalAttemptPhase.AWAITING_PUBLICATION
            && !cancellationToken.IsCancellationRequested)
        {
            // READY is the platform's terminal success boundary. Once that
            // response wins the completion race, the attempt is terminal and
            // an already in-flight lease renewal may be rejected legitimately.
            // Cleanup must continue with the authorization carried by READY.
            return result;
        }
        if (trailing?.CancellationReason is Wire.CancellationReason trailingReason)
        {
            await QuarantineAndAcknowledgeCancellationAsync(
                context,
                jobHandle,
                phase,
                trailingReason,
                cancellationToken).ConfigureAwait(false);
            throw new WorkerLeaseCanceledException(
                context.Binding.AttemptHandle,
                jobHandle);
        }
        return result;
    }

    private static async Task<LeaseMonitorResult?>
        StopTerminalPublicationMonitorAsync(
            Task<LeaseMonitorResult> monitor,
            CancellationToken monitorCancellation)
    {
        Task completed = await Task.WhenAny(
                monitor,
                Task.Delay(TerminalPublicationCompletionGrace))
            .ConfigureAwait(false);
        if (completed == monitor)
        {
            return await StopMonitorAsync(
                monitor,
                monitorCancellation).ConfigureAwait(false);
        }

        // READY already made the attempt terminal. Do not let an HTTP retry
        // policy keep cleanup behind a lease-renewal request that can no longer
        // succeed. Observe any eventual fault without blocking the pipeline.
        _ = monitor.ContinueWith(
            completedMonitor => _ = completedMonitor.Exception,
            CancellationToken.None,
            TaskContinuationOptions.OnlyOnFaulted
                | TaskContinuationOptions.ExecuteSynchronously,
            TaskScheduler.Default);
        return null;
    }

    private static Task<bool> WorkCompletedFirstAsync<T>(
        Task<T> work,
        Task<LeaseMonitorResult> monitor)
    {
        var first = new TaskCompletionSource<bool>(
            TaskCreationOptions.RunContinuationsAsynchronously);
        _ = monitor.ContinueWith(
            _ => first.TrySetResult(false),
            CancellationToken.None,
            TaskContinuationOptions.ExecuteSynchronously,
            TaskScheduler.Default);
        _ = work.ContinueWith(
            _ => first.TrySetResult(true),
            CancellationToken.None,
            TaskContinuationOptions.ExecuteSynchronously,
            TaskScheduler.Default);
        return first.Task;
    }

    private async Task<LeaseMonitorResult> MonitorLeaseAsync(
        WorkerAttemptContext context,
        Wire.LocalAttemptPhase phase,
        Func<int> progressBasisPoints,
        DateTimeOffset leaseExpiresAt,
        CancellationTokenSource workCancellation,
        CancellationToken cancellationToken)
    {
        while (true)
        {
            TimeSpan untilExpiry = leaseExpiresAt - timeProvider.GetUtcNow();
            if (untilExpiry <= TimeSpan.Zero)
            {
                throw new InvalidOperationException(
                    "The attempt lease expired before it could be renewed.");
            }
            long intervalTicks = Math.Max(
                1,
                Math.Min(
                    TimeSpan.FromSeconds(20).Ticks,
                    untilExpiry.Ticks / 3));
            await Task.Delay(
                TimeSpan.FromTicks(intervalTicks),
                timeProvider,
                cancellationToken).ConfigureAwait(false);
            LeaseMonitorResult response = await RenewLeaseOnceAsync(
                context,
                phase,
                progressBasisPoints,
                cancellationToken).ConfigureAwait(false);
            if (response.CancellationReason is not null)
            {
                workCancellation.Cancel();
                return response;
            }
            leaseExpiresAt = response.LeaseExpiresAt;
        }
    }

    private async Task<LeaseMonitorResult> RenewLeaseOnceAsync(
        WorkerAttemptContext context,
        Wire.LocalAttemptPhase phase,
        Func<int> progressBasisPoints,
        CancellationToken cancellationToken)
    {
        Wire.AttemptLeaseRenewResponse response = await remote.RenewAsync(
            new Wire.AttemptLeaseRenewRequest(
                ProtocolWireValidation.NewMetadata(timeProvider),
                context.Binding,
                context.AttemptCredential,
                phase,
                Math.Clamp(progressBasisPoints(), 0, 10_000),
                timeProvider.GetUtcNow()),
            cancellationToken).ConfigureAwait(false);
        RequireExactBinding(context.Binding, response.Binding);
        if (response.LeaseExpiresAt <= timeProvider.GetUtcNow())
        {
            throw new InvalidOperationException(
                "The platform returned an expired attempt lease.");
        }
        if (response.Directive == Wire.LeaseDirective.DRAIN_AFTER_ATTEMPT)
        {
            drainAfterAttempt = true;
        }
        return new LeaseMonitorResult(
            response.CancellationReason,
            response.LeaseExpiresAt);
    }

    private static async Task<LeaseMonitorResult?> StopMonitorAsync(
        Task<LeaseMonitorResult> monitor,
        CancellationToken monitorCancellation)
    {
        try
        {
            return await monitor.ConfigureAwait(false);
        }
        catch (OperationCanceledException) when (
            monitorCancellation.IsCancellationRequested)
        {
            return null;
        }
    }

    private static async Task ObserveStoppedWorkAsync<T>(
        Task<T> work,
        CancellationToken workCancellation)
    {
        try
        {
            _ = await work.ConfigureAwait(false);
        }
        catch (OperationCanceledException) when (
            workCancellation.IsCancellationRequested)
        {
            // The host or transfer honored the lease cancellation.
        }
    }

    private async Task QuarantineAndAcknowledgeCancellationAsync(
        WorkerAttemptContext context,
        string jobHandle,
        Wire.LocalAttemptPhase phase,
        Wire.CancellationReason reason,
        CancellationToken cancellationToken)
    {
        await host.StopAndQuarantineAsync(
            new WorkerQuarantineRequest(
                context.Binding.AttemptHandle,
                "LEASE_CANCEL_" + reason),
            cancellationToken).ConfigureAwait(false);
        await AcknowledgeCancellationAsync(
            context,
            phase,
            reason,
            cancellationToken).ConfigureAwait(false);
    }

    private async Task AcknowledgeCancellationAsync(
        WorkerAttemptContext context,
        Wire.LocalAttemptPhase phase,
        Wire.CancellationReason reason,
        CancellationToken cancellationToken)
    {
        durableState.Advance(context.Binding, AttemptState.CANCELLED);
        Wire.AttemptCancelAcknowledgementResponse response =
            await remote.AcknowledgeCancelAsync(
                new Wire.AttemptCancelAcknowledgement(
                    ProtocolWireValidation.NewMetadata(timeProvider),
                    context.Binding,
                    context.AttemptCredential,
                    reason,
                    phase,
                    timeProvider.GetUtcNow()),
                cancellationToken).ConfigureAwait(false);
        if (!response.Accepted)
        {
            throw new InvalidOperationException(
                "The platform did not acknowledge attempt cancellation.");
        }
    }

    private static string CleanupAuthorizationDigest(
        Wire.CleanupAuthorization authorization)
    {
        string canonical = string.Join(
            '\n',
            "worker-cleanup-authorization-v1",
            authorization.CleanupCredential,
            authorization.AuthorizationHandle,
            authorization.Binding.NodeId,
            authorization.Binding.AttemptHandle,
            authorization.Binding.LeaseEpoch.ToString(
                System.Globalization.CultureInfo.InvariantCulture),
            authorization.Binding.FencingTokenDigest,
            authorization.PublicationHandle,
            authorization.BatchHandle,
            authorization.ArtifactSetDigest,
            authorization.ExpiresAt.ToUniversalTime().ToString("O"));
        return Convert.ToHexString(
                SHA256.HashData(Encoding.UTF8.GetBytes(canonical)))
            .ToLowerInvariant();
    }

    private static WorkerCleanupRequest CreateTerminalCleanupRequest(
        Wire.RecoveryCleanupAuthorization authorization,
        string jobHandle)
    {
        WorkerTerminalAttemptStatus status = authorization.TerminalStatus switch
        {
            Wire.ServerAttemptStatus.RETRYABLE_FAILED =>
                WorkerTerminalAttemptStatus.RETRYABLE_FAILED,
            Wire.ServerAttemptStatus.FINAL_FAILED =>
                WorkerTerminalAttemptStatus.FINAL_FAILED,
            Wire.ServerAttemptStatus.CANCELED =>
                WorkerTerminalAttemptStatus.CANCELED,
            _ => throw new InvalidOperationException(
                "Recovery did not provide a terminal cleanup status."),
        };
        Wire.WorkerBinding binding = authorization.Binding;
        return new WorkerCleanupRequest(
            binding.AttemptHandle,
            ContractValueValidation.RequireOpaqueHandle(
                jobHandle,
                "bimjob_",
                nameof(jobHandle)),
            binding.NodeId,
            binding.LeaseEpoch,
            binding.FencingTokenDigest,
            WorkerCleanupAuthorizationKind.TERMINAL_ATTEMPT,
            authorization.AuthorizationHandle,
            status,
            null,
            null,
            null,
            TerminalCleanupAuthorizationDigest(authorization),
            authorization.IssuedAt,
            authorization.ExpiresAt);
    }

    private static WorkerCleanupAcknowledgement
        CreateTerminalCleanupAcknowledgement(
            Wire.RecoveryCleanupAuthorization authorization,
            string jobHandle,
            WorkerCleanupResult cleanup,
            Wire.AttemptTerminalCleanupAcknowledgementResponse response)
    {
        string authorizationDigest =
            TerminalCleanupAuthorizationDigest(authorization);
        return new WorkerCleanupAcknowledgement(
            authorization.Binding.AttemptHandle,
            ContractValueValidation.RequireOpaqueHandle(
                jobHandle,
                "bimjob_",
                nameof(jobHandle)),
            authorization.Binding.NodeId,
            authorization.Binding.LeaseEpoch,
            authorization.Binding.FencingTokenDigest,
            WorkerCleanupAuthorizationKind.TERMINAL_ATTEMPT,
            authorization.AuthorizationHandle,
            authorizationDigest,
            cleanup.EvidenceDigest,
            DataHubAcknowledgementDigest(
                authorization.Binding,
                jobHandle,
                authorization.AuthorizationHandle,
                authorizationDigest,
                cleanup.EvidenceDigest,
                response.ReceiptHandle,
                response.Result.ToString()),
            response.ServerTime);
    }

    private static WorkerCleanupAcknowledgement
        CreatePublishedCleanupAcknowledgement(
            Wire.CleanupAcknowledgementRequest request,
            Wire.CleanupAcknowledgementResponse response,
            string jobHandle,
            string authorizationDigest) => new(
                request.Binding.AttemptHandle,
                ContractValueValidation.RequireOpaqueHandle(
                    jobHandle,
                    "bimjob_",
                    nameof(jobHandle)),
                request.Binding.NodeId,
                request.Binding.LeaseEpoch,
                request.Binding.FencingTokenDigest,
                WorkerCleanupAuthorizationKind.PUBLISHED_ARTIFACT,
                request.AuthorizationHandle,
                authorizationDigest,
                request.CleanupEvidenceDigest,
                DataHubAcknowledgementDigest(
                    request.Binding,
                    jobHandle,
                    request.AuthorizationHandle,
                    authorizationDigest,
                    request.CleanupEvidenceDigest,
                    response.ReceiptHandle,
                    response.Result.ToString()),
                response.ServerTime);

    internal static string DataHubAcknowledgementDigest(
        Wire.WorkerBinding binding,
        string jobHandle,
        string authorizationHandle,
        string authorizationDigest,
        string localEvidenceDigest,
        string receiptHandle,
        string result)
    {
        string canonical = string.Join(
            '\n',
            "worker-datahub-cleanup-acknowledgement-v2",
            binding.NodeId,
            jobHandle,
            binding.AttemptHandle,
            binding.LeaseEpoch.ToString(
                System.Globalization.CultureInfo.InvariantCulture),
            binding.FencingTokenDigest,
            authorizationHandle,
            authorizationDigest,
            localEvidenceDigest,
            receiptHandle,
            result);
        return Convert.ToHexString(
                SHA256.HashData(Encoding.UTF8.GetBytes(canonical)))
            .ToLowerInvariant();
    }

    private static Wire.Metadata CreateTerminalCleanupMetadata(
        Wire.RecoveryCleanupAuthorization authorization,
        string jobHandle,
        WorkerCleanupResult cleanup,
        Wire.AttemptCleanupResult result)
    {
        string canonical = string.Join(
            '\n',
            "worker-terminal-cleanup-ack-request-v1",
            authorization.Binding.NodeId,
            jobHandle,
            authorization.Binding.AttemptHandle,
            authorization.Binding.LeaseEpoch.ToString(
                System.Globalization.CultureInfo.InvariantCulture),
            authorization.Binding.FencingTokenDigest,
            authorization.AuthorizationHandle,
            TerminalCleanupAuthorizationDigest(authorization),
            result.ToString(),
            cleanup.EvidenceDigest,
            cleanup.CompletedAt.ToUniversalTime().ToString("O"));
        string requestId = "bimrequest_" + Convert.ToHexString(
                SHA256.HashData(Encoding.UTF8.GetBytes(canonical)))
            .ToLowerInvariant();
        return new Wire.Metadata(
            Wire.BimWorkerProtocolV1.Version,
            requestId,
            cleanup.CompletedAt);
    }

    private static string TerminalCleanupAuthorizationDigest(
        Wire.RecoveryCleanupAuthorization authorization)
    {
        string canonical = string.Join(
            '\n',
            "worker-terminal-cleanup-authorization-v1",
            authorization.CleanupCredential,
            authorization.AuthorizationHandle,
            authorization.Binding.NodeId,
            authorization.Binding.AttemptHandle,
            authorization.Binding.LeaseEpoch.ToString(
                System.Globalization.CultureInfo.InvariantCulture),
            authorization.Binding.FencingTokenDigest,
            authorization.TerminalStatus.ToString(),
            authorization.ExpiresAt.ToUniversalTime().ToString("O"));
        return Convert.ToHexString(
                SHA256.HashData(Encoding.UTF8.GetBytes(canonical)))
            .ToLowerInvariant();
    }

    private static void RequireExactBinding(
        VersionedAttemptSnapshot snapshot,
        Wire.WorkerBinding binding)
    {
        AttemptBinding persisted = snapshot.Snapshot.Binding
            ?? throw new InvalidDataException(
                "Persisted recovery state has no attempt binding.");
        if (!StringComparer.Ordinal.Equals(persisted.NodeId, binding.NodeId)
            || !StringComparer.Ordinal.Equals(
                persisted.AttemptHandle,
                binding.AttemptHandle)
            || persisted.LeaseEpoch != binding.LeaseEpoch
            || !StringComparer.Ordinal.Equals(
                persisted.FencingTokenDigest,
                binding.FencingTokenDigest))
        {
            throw new InvalidOperationException(
                "Recovery cleanup authorization does not match durable binding.");
        }
    }

    private static void RequireExactBinding(
        Wire.WorkerBinding expected,
        Wire.WorkerBinding actual)
    {
        if (!StringComparer.Ordinal.Equals(expected.NodeId, actual.NodeId)
            || !StringComparer.Ordinal.Equals(
                expected.AttemptHandle,
                actual.AttemptHandle)
            || expected.LeaseEpoch != actual.LeaseEpoch
            || !StringComparer.Ordinal.Equals(
                expected.FencingTokenDigest,
                actual.FencingTokenDigest))
        {
            throw new InvalidOperationException(
                "Lease renewal response does not match the active binding.");
        }
    }

    private ArtifactUploadCommand CreateUploadCommand(
        WorkerAttemptContext context,
        string commandHandle,
        WorkerArtifactPackage package,
        string artifactRelativeDirectory)
    {
        ArgumentNullException.ThrowIfNull(package);
        WorkerArtifactMember[] supplied = package.Members?.ToArray()
            ?? throw new ArgumentNullException(nameof(package.Members));
        WorkerArtifactSlot[] expected = Enum.GetValues<WorkerArtifactSlot>();
        if (!supplied.Select(member => member.Slot).SequenceEqual(expected))
        {
            throw new InvalidOperationException(
                "The host artifact package must contain the canonical eight payloads plus manifest.");
        }
        Wire.UploadMember[] members = supplied.Select(member =>
            new Wire.UploadMember(
                (Wire.UploadSlot)member.Slot,
                member.SizeBytes,
                member.ContentSha256,
                member.MimeType)).ToArray();
        string artifactRoot = RequireRelativePath(
            artifactRelativeDirectory,
            nameof(artifactRelativeDirectory));
        ArtifactUploadFile[] files = supplied.Select(member =>
        {
            string memberRelative = RequireRelativePath(
                member.RelativePath,
                nameof(member.RelativePath));
            string combined = RequireRelativePath(
                Path.Combine(artifactRoot, memberRelative)
                    .Replace('\\', '/'),
                nameof(member.RelativePath));
            _ = ResolveWorkspacePath(combined);
            return new ArtifactUploadFile(
                (Wire.UploadSlot)member.Slot,
                combined);
        }).ToArray();
        return new ArtifactUploadCommand(
            context,
            commandHandle,
            ContractValueValidation.RequireLowercaseSha256(
                package.InventoryDigest,
                nameof(package.InventoryDigest)),
            members,
            files);
    }

    private void RequireClaimMatchesRuntime(Wire.ClaimedAttempt claimed)
    {
        if (!StringComparer.Ordinal.Equals(nodeId, claimed.NodeId))
        {
            throw new InvalidOperationException(
                "The claimed attempt does not belong to this node.");
        }
    }

    private static WorkerAttemptDescription Describe(
        Wire.ClaimedAttempt claimed,
        Wire.AttemptExecutionDescriptor execution) => new(
            claimed.NodeId,
            claimed.AttemptHandle,
            claimed.JobHandle,
            claimed.LeaseEpoch,
            claimed.FencingTokenDigest,
            claimed.Source.SourceHandle,
            claimed.Source.SourceBindingDigest,
            (WorkerNodeCapability)claimed.Capability,
            claimed.Source.ProjectHandle,
            claimed.Source.ModelHandle,
            claimed.Source.FileHandle,
            claimed.Source.RevisionHandle,
            (WorkerSourceFormat)claimed.Source.Format,
            claimed.Source.SizeBytes,
            claimed.Source.ContentSha256,
            (WorkerBimProfile)execution.DesiredProfile,
            execution.ProviderId,
            execution.ConfigDigest,
            execution.PackagePlan.PlanDigest,
            execution.PackagePlan.PackageSchemaVersion);

    private WorkerCycleResult Completed(Wire.ClaimedAttempt claimed) =>
        new(
            WorkerCycleDisposition.COMPLETED,
            claimed.AttemptHandle,
            claimed.JobHandle,
            null,
            drainAfterAttempt);

    private static Wire.NodeCapability ToWire(
        WorkerNodeCapability capability) => capability switch
        {
            WorkerNodeCapability.IFC_OPEN_SOURCE =>
                Wire.NodeCapability.IFC_OPEN_SOURCE,
            WorkerNodeCapability.REVIT_BRIDGE =>
                Wire.NodeCapability.REVIT_BRIDGE,
            _ => throw new ArgumentOutOfRangeException(
                nameof(capability), capability, null),
        };

    private static string StableCommandHandle(string attemptHandle)
    {
        byte[] bytes = SHA256.HashData(Encoding.UTF8.GetBytes(
            "bim-worker-command-v1\n" + attemptHandle));
        return "bimcmd_" + Convert.ToHexString(bytes).ToLowerInvariant();
    }

    private string ResolveWorkspacePath(string relative)
    {
        string full = Path.GetFullPath(Path.Combine(workspaceRoot, relative));
        string prefix = Path.TrimEndingDirectorySeparator(workspaceRoot)
            + Path.DirectorySeparatorChar;
        if (!full.StartsWith(prefix, StringComparison.Ordinal))
        {
            throw new ArgumentException(
                "Workspace path escapes the configured root.",
                nameof(relative));
        }
        return full;
    }

    private static string RequireRelativePath(string? value, string parameter)
    {
        if (string.IsNullOrWhiteSpace(value)
            || Path.IsPathFullyQualified(value)
            || value.StartsWith("..", StringComparison.Ordinal)
            || value.Split(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar)
                .Any(part => part is "" or "." or ".."))
        {
            throw new ArgumentException(
                "Workspace paths must be canonical relative paths.",
                parameter);
        }
        return value;
    }

    private static string RequireWorkspaceRoot(string value)
    {
        if (string.IsNullOrWhiteSpace(value)
            || !Path.IsPathFullyQualified(value)
            || value.StartsWith(@"\\", StringComparison.Ordinal)
            || value.StartsWith("//", StringComparison.Ordinal))
        {
            throw new ArgumentException(
                "Workspace root must be an absolute local path.",
                nameof(value));
        }
        return Path.TrimEndingDirectorySeparator(Path.GetFullPath(value));
    }

    private sealed class InlineWorkerProgress : IProgress<WorkerAttemptProgress>
    {
        private int basisPoints;

        internal int BasisPoints => Volatile.Read(ref basisPoints);

        public void Report(WorkerAttemptProgress value)
        {
            ArgumentNullException.ThrowIfNull(value);
            if (value.BasisPoints is < 0 or > 10_000)
            {
                throw new ArgumentOutOfRangeException(nameof(value));
            }
            Volatile.Write(ref basisPoints, value.BasisPoints);
        }
    }

    private sealed record LeaseMonitorResult(
        Wire.CancellationReason? CancellationReason,
        DateTimeOffset LeaseExpiresAt);

    private sealed class WorkerLeaseCanceledException(
        string attemptHandle,
        string jobHandle) : Exception
    {
        internal string AttemptHandle { get; } = attemptHandle;

        internal string JobHandle { get; } = jobHandle;
    }
}
