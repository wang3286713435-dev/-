using System.Security.Cryptography;
using System.Text;
using Wire = Zhuoyu.Bim.WorkerNode.Protocol.V1;

namespace Zhuoyu.Bim.WorkerNode.Core;

internal sealed class WorkerRecoveryCoordinator
{
    private readonly string nodeId;
    private readonly FileAttemptSnapshotRepository snapshots;
    private readonly IWorkerRuntimeRemote remote;
    private readonly IWorkerAttemptHost host;
    private readonly WorkerAttemptPipeline pipeline;
    private readonly DurableWorkerState durableState;
    private readonly TimeProvider timeProvider;

    internal WorkerRecoveryCoordinator(
        string nodeId,
        FileAttemptSnapshotRepository snapshots,
        IWorkerRuntimeRemote remote,
        IWorkerAttemptHost host,
        WorkerAttemptPipeline pipeline,
        DurableWorkerState durableState,
        TimeProvider timeProvider)
    {
        this.nodeId = ContractValueValidation.RequireOpaqueHandle(
            nodeId,
            "bimnode_",
            nameof(nodeId));
        this.snapshots = snapshots
            ?? throw new ArgumentNullException(nameof(snapshots));
        this.remote = remote ?? throw new ArgumentNullException(nameof(remote));
        this.host = host ?? throw new ArgumentNullException(nameof(host));
        this.pipeline = pipeline
            ?? throw new ArgumentNullException(nameof(pipeline));
        this.durableState = durableState
            ?? throw new ArgumentNullException(nameof(durableState));
        this.timeProvider = timeProvider
            ?? throw new ArgumentNullException(nameof(timeProvider));
    }

    internal async Task<IReadOnlyList<WorkerRecoveryResult>> RecoverAsync(
        CancellationToken cancellationToken)
    {
        IReadOnlyList<WorkerWorkspaceObservation> discovered =
            await host.DiscoverWorkspacesAsync(cancellationToken)
                .ConfigureAwait(false);
        Dictionary<string, WorkerWorkspaceObservation> workspaces =
            IndexWorkspaces(discovered);
        string[] handles = snapshots.EnumerateAttemptHandles()
            .Order(StringComparer.Ordinal)
            .ToArray();
        var persisted = handles.ToDictionary(
            handle => handle,
            snapshots.Load,
            StringComparer.Ordinal);
        var results = new List<WorkerRecoveryResult>();

        foreach (WorkerWorkspaceObservation orphan in workspaces.Values
                     .Where(observation => !persisted.ContainsKey(
                         observation.AttemptHandle))
                     .OrderBy(observation => observation.AttemptHandle,
                         StringComparer.Ordinal))
        {
            await host.StopAndQuarantineAsync(
                new WorkerQuarantineRequest(
                    orphan.AttemptHandle,
                    "LOCAL_WORKSPACE_WITHOUT_DURABLE_SNAPSHOT"),
                cancellationToken).ConfigureAwait(false);
            results.Add(new WorkerRecoveryResult(
                orphan.AttemptHandle,
                WorkerRecoveryAction.QUARANTINED));
        }

        var candidates = new List<Wire.RecoveryCandidate>();
        foreach ((string attemptHandle, VersionedAttemptSnapshot versioned)
                 in persisted.OrderBy(entry => entry.Key, StringComparer.Ordinal))
        {
            AttemptSnapshot snapshot = versioned.Snapshot;
            AttemptBinding binding = snapshot.Binding
                ?? throw new InvalidDataException(
                    "Persisted attempt recovery requires an immutable binding.");
            if (!StringComparer.Ordinal.Equals(binding.NodeId, nodeId))
            {
                await host.StopAndQuarantineAsync(
                    new WorkerQuarantineRequest(
                        attemptHandle,
                        "PERSISTED_ATTEMPT_BELONGS_TO_ANOTHER_NODE"),
                    cancellationToken).ConfigureAwait(false);
                results.Add(new WorkerRecoveryResult(
                    attemptHandle,
                    WorkerRecoveryAction.QUARANTINED));
                continue;
            }
            if (snapshot.State == AttemptState.COMPLETED)
            {
                if (workspaces.ContainsKey(attemptHandle))
                {
                    await host.FinalizeCompletedAsync(
                        attemptHandle,
                        cancellationToken).ConfigureAwait(false);
                }
                results.Add(new WorkerRecoveryResult(
                    attemptHandle,
                    WorkerRecoveryAction.COMPLETED));
                continue;
            }
            workspaces.TryGetValue(attemptHandle, out var observation);
            if (snapshot.State == AttemptState.AWAITING_CLEANUP_ACK
                && snapshot.CleanupAcknowledgementRequestId is not null)
            {
                try
                {
                    results.Add(
                        await pipeline.ReplayPersistedCleanupAcknowledgementAsync(
                            versioned,
                            RequireRecoveryJobHandle(attemptHandle, workspaces),
                            cancellationToken).ConfigureAwait(false));
                    continue;
                }
                catch (BimWorkerTrustedClientException error) when (
                    error.Code is "CLEANUP_AUTHORIZATION_INVALID"
                        or "CLEANUP_AUTHORIZATION_EXPIRED")
                {
                    // The exact acknowledgement was not accepted yet and the
                    // persisted credential can no longer be used. Fall through
                    // to the platform recovery exchange, which may issue a new
                    // cleanup authorization without repeating local deletion.
                }
            }
            candidates.Add(new Wire.RecoveryCandidate(
                new Wire.WorkerBinding(
                    binding.NodeId,
                    binding.AttemptHandle,
                    binding.LeaseEpoch,
                    binding.FencingTokenDigest),
                ToWirePhase(snapshot.State),
                observation?.LocalStateDigest
                    ?? SnapshotDigest(versioned),
                observation?.ObservedAt ?? timeProvider.GetUtcNow()));
        }

        if (candidates.Count == 0)
        {
            return Array.AsReadOnly(results
                .OrderBy(result => result.AttemptHandle, StringComparer.Ordinal)
                .ToArray());
        }

        var request = new Wire.AttemptRecoveryRequest(
            ProtocolWireValidation.NewMetadata(timeProvider),
            nodeId,
            candidates);
        Wire.AttemptRecoveryResponse response = await remote.RecoverAsync(
            request,
            cancellationToken).ConfigureAwait(false);
        RequireExactRecoveryDecisions(candidates, response);
        foreach (Wire.RecoveryDecision decision in response.Decisions)
        {
            switch (decision.Action)
            {
                case Wire.RecoveryAction.RESUME:
                    await pipeline.ResumeAsync(
                        decision.RefreshedAttempt!,
                        decision.Execution!,
                        cancellationToken).ConfigureAwait(false);
                    results.Add(new WorkerRecoveryResult(
                        decision.AttemptHandle,
                        WorkerRecoveryAction.RESUMED));
                    break;
                case Wire.RecoveryAction.STOP_AND_QUARANTINE:
                    if (decision.CleanupAuthorization is not null)
                    {
                        results.Add(
                            await pipeline.CompleteRecoveredCleanupAsync(
                                decision.CleanupAuthorization,
                                RequireRecoveryJobHandle(
                                    decision.AttemptHandle,
                                    workspaces),
                                cancellationToken).ConfigureAwait(false));
                    }
                    else
                    {
                        await host.StopAndQuarantineAsync(
                            new WorkerQuarantineRequest(
                                decision.AttemptHandle,
                                "PLATFORM_RECOVERY_REQUIRES_QUARANTINE"),
                            cancellationToken).ConfigureAwait(false);
                        RetireHeartbeatActiveSnapshot(
                            persisted[decision.AttemptHandle]);
                        results.Add(new WorkerRecoveryResult(
                            decision.AttemptHandle,
                            WorkerRecoveryAction.QUARANTINED));
                    }
                    break;
                case Wire.RecoveryAction.REQUEST_CLEANUP_AUTHORIZATION:
                    results.Add(await pipeline.CompleteRecoveredCleanupAsync(
                        decision.CleanupAuthorization!,
                        RequireRecoveryJobHandle(
                            decision.AttemptHandle,
                            workspaces),
                        cancellationToken).ConfigureAwait(false));
                    break;
                default:
                    throw SafeFailure(
                        "The platform returned an unknown recovery action.",
                        "RECOVERY_ACTION_UNKNOWN");
            }
        }

        return Array.AsReadOnly(results
            .OrderBy(result => result.AttemptHandle, StringComparer.Ordinal)
            .ToArray());
    }

    private void RetireHeartbeatActiveSnapshot(
        VersionedAttemptSnapshot versioned)
    {
        AttemptSnapshot snapshot = versioned.Snapshot;
        if (snapshot.State is not (
                AttemptState.CLAIMED
                or AttemptState.DOWNLOADING
                or AttemptState.CONVERTING
                or AttemptState.UPLOADING
                or AttemptState.AWAITING_PUBLICATION
                or AttemptState.CLEANUP_ALLOWED))
        {
            return;
        }

        AttemptBinding binding = snapshot.Binding
            ?? throw new InvalidDataException(
                "Persisted attempt recovery requires an immutable binding.");
        durableState.Advance(
            new Wire.WorkerBinding(
                binding.NodeId,
                binding.AttemptHandle,
                binding.LeaseEpoch,
                binding.FencingTokenDigest),
            AttemptState.FAILED);
    }

    private static Dictionary<string, WorkerWorkspaceObservation>
        IndexWorkspaces(IReadOnlyList<WorkerWorkspaceObservation>? observations)
    {
        WorkerWorkspaceObservation[] safe = observations?.ToArray()
            ?? throw SafeFailure(
                "The worker host returned no workspace inventory.",
                "RECOVERY_HOST_INVENTORY_MISSING");
        var result = new Dictionary<string, WorkerWorkspaceObservation>(
            StringComparer.Ordinal);
        foreach (WorkerWorkspaceObservation observation in safe)
        {
            ArgumentNullException.ThrowIfNull(observation);
            string handle = ContractValueValidation.RequireOpaqueHandle(
                observation.AttemptHandle,
                "bimattempt_",
                nameof(observation.AttemptHandle));
            _ = ContractValueValidation.RequireOpaqueHandle(
                observation.JobHandle,
                "bimjob_",
                nameof(observation.JobHandle));
            ContractValueValidation.RequireLowercaseSha256(
                observation.LocalStateDigest,
                nameof(observation.LocalStateDigest));
            if (!Enum.IsDefined(observation.Location)
                || !result.TryAdd(handle, observation))
            {
                throw new InvalidDataException(
                    "Workspace inventory is ambiguous or contains a duplicate attempt.");
            }
        }
        return result;
    }

    private static string RequireRecoveryJobHandle(
        string attemptHandle,
        IReadOnlyDictionary<string, WorkerWorkspaceObservation> workspaces)
    {
        if (!workspaces.TryGetValue(attemptHandle, out var observation))
        {
            throw SafeFailure(
                "Authorized recovery cleanup requires exact host workspace identity.",
                "RECOVERY_HOST_IDENTITY_MISSING");
        }
        return ContractValueValidation.RequireOpaqueHandle(
            observation.JobHandle,
            "bimjob_",
            nameof(observation.JobHandle));
    }

    private static Wire.LocalAttemptPhase ToWirePhase(AttemptState state) =>
        state switch
        {
            AttemptState.CLAIMED => Wire.LocalAttemptPhase.CLAIMED,
            AttemptState.DOWNLOADING => Wire.LocalAttemptPhase.DOWNLOADING,
            AttemptState.CONVERTING => Wire.LocalAttemptPhase.CONVERTING,
            AttemptState.UPLOADING => Wire.LocalAttemptPhase.UPLOADING,
            AttemptState.AWAITING_PUBLICATION =>
                Wire.LocalAttemptPhase.AWAITING_PUBLICATION,
            AttemptState.CLEANUP_ALLOWED
                or AttemptState.CLEANING
                or AttemptState.AWAITING_CLEANUP_ACK
                or AttemptState.FAILED
                or AttemptState.CANCELLED =>
                Wire.LocalAttemptPhase.CLEANING,
            _ => throw SafeFailure(
                "The persisted attempt state cannot be recovered safely.",
                "RECOVERY_STATE_UNSUPPORTED"),
        };

    private static string SnapshotDigest(VersionedAttemptSnapshot versioned)
    {
        AttemptBinding binding = versioned.Snapshot.Binding!;
        string canonical = string.Join(
            '\n',
            "worker-recovery-state-v1",
            binding.NodeId,
            binding.AttemptHandle,
            binding.LeaseEpoch.ToString(
                System.Globalization.CultureInfo.InvariantCulture),
            binding.FencingTokenDigest,
            versioned.Revision.ToString(
                System.Globalization.CultureInfo.InvariantCulture),
            versioned.Snapshot.State.ToString());
        return Convert.ToHexString(
                SHA256.HashData(Encoding.UTF8.GetBytes(canonical)))
            .ToLowerInvariant();
    }

    private void RequireExactRecoveryDecisions(
        IReadOnlyList<Wire.RecoveryCandidate> candidates,
        Wire.AttemptRecoveryResponse response)
    {
        if (!StringComparer.Ordinal.Equals(nodeId, response.NodeId))
        {
            throw SafeFailure(
                "Recovery response belongs to another node.",
                "RECOVERY_RESPONSE_NODE_MISMATCH");
        }
        string[] expected = candidates
            .Select(candidate => candidate.Binding.AttemptHandle)
            .Order(StringComparer.Ordinal)
            .ToArray();
        string[] actual = response.Decisions
            .Select(decision => decision.AttemptHandle)
            .Order(StringComparer.Ordinal)
            .ToArray();
        if (!expected.SequenceEqual(actual, StringComparer.Ordinal))
        {
            throw SafeFailure(
                "Recovery response must decide every durable candidate exactly once.",
                "RECOVERY_DECISION_SET_MISMATCH");
        }
    }

    private static InvalidOperationException SafeFailure(
        string message,
        string safeFailureCode)
    {
        var error = new InvalidOperationException(message);
        error.Data["BimWorkerSafeFailureCode"] = safeFailureCode;
        return error;
    }
}
