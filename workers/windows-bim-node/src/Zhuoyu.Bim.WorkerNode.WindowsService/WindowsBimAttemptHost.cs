using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Zhuoyu.Bim.WorkerNode.Core;
using Wire = Zhuoyu.Bim.WorkerNode.Protocol.V1;

namespace Zhuoyu.Bim.WorkerNode.WindowsService;

internal sealed record DurableIfcHostAttemptState(
    string SchemaVersion,
    AttemptWorkspaceIdentity Identity,
    IfcHostAttempt Attempt,
    bool Imported,
    IfcHostCleanupAuthorizationDigest? CleanupIntent,
    IfcHostDeletionReceiptIdentity? DeletionReceipt,
    DateTimeOffset? CleanupCompletedAt = null,
    WorkerCleanupOutcome? CleanupOutcome = null,
    string? DataHubAcknowledgementDigest = null,
    WindowsLocalDeletionCheckpoint? LocalDeletion = null);

internal enum WindowsLocalDeletionCheckpointState
{
    DELETE_PENDING,
    DELETED,
}

internal sealed record WindowsLocalDeletionCheckpoint(
    AttemptWorkspaceIdentity Identity,
    string QuarantineDirectoryPath,
    string QuarantineRootPath,
    WindowsLocalAttemptDirectoryIdentity QuarantineRootIdentity,
    WindowsLocalAttemptDirectoryIdentity DirectoryIdentity,
    string DeletionTombstoneDigest,
    string BindingDigest,
    WindowsLocalDeletionCheckpointState State);

internal interface IIfcHostAttemptStateStore
{
    IReadOnlyList<DurableIfcHostAttemptState> Enumerate();

    DurableIfcHostAttemptState Load(string attemptHandle);

    void Save(DurableIfcHostAttemptState state);

    void Delete(string attemptHandle);
}

internal sealed class WindowsBimAttemptHost : IWorkerAttemptHost
{
    private const string DurableStateSchemaVersion =
        "windows-ifc-host-state/3";

    private static readonly ReusableArtifactContract[] ReusableArtifacts =
    [
        new(WorkerArtifactSlot.FRAGMENTS_MODEL, "model.frag", "application/octet-stream", 768L * 1024 * 1024),
        new(WorkerArtifactSlot.PROPERTIES, "properties.json", "application/json", 128L * 1024 * 1024),
        new(WorkerArtifactSlot.RELATIONS, "relations.json", "application/json", 128L * 1024 * 1024),
        new(WorkerArtifactSlot.COMPONENT_INDEX, "component-index.json", "application/json", 128L * 1024 * 1024),
        new(WorkerArtifactSlot.MODEL_METADATA, "model-metadata.json", "application/json", 128L * 1024 * 1024),
        new(WorkerArtifactSlot.QUALITY_REPORT, "quality-report.json", "application/json", 128L * 1024 * 1024),
        new(WorkerArtifactSlot.THUMBNAIL_IMAGE, "thumbnail.png", "image/png", 32L * 1024 * 1024),
        new(WorkerArtifactSlot.PREVIEW_IMAGE, "preview.png", "image/png", 32L * 1024 * 1024),
        new(WorkerArtifactSlot.CANDIDATE_MANIFEST, "manifest.json", "application/json", 1024L * 1024),
    ];

    private readonly string workspaceRoot;
    private readonly string nodeId;
    private readonly WindowsAttemptWorkspace workspaces;
    private readonly IIfcHostAdapter ifcAdapter;
    private readonly IIfcHostAttemptStateStore states;
    private readonly WorkerSlotManager slots;
    private readonly TimeProvider timeProvider;
    private readonly IWindowsLocalAttemptDirectoryLeaseFactory directoryLeases;

    public WindowsBimAttemptHost(
        string workspaceRoot,
        string nodeId,
        WindowsAttemptWorkspace workspaces,
        IIfcHostAdapter ifcAdapter,
        IIfcHostAttemptStateStore states,
        WorkerSlotManager slots,
        TimeProvider timeProvider,
        IWindowsLocalAttemptDirectoryLeaseFactory? directoryLeases = null)
    {
        this.workspaceRoot = WorkerNodeOptions.RequireLocalAbsolutePath(
            workspaceRoot,
            nameof(workspaceRoot));
        this.nodeId = nodeId ?? throw new ArgumentNullException(nameof(nodeId));
        this.workspaces = workspaces
            ?? throw new ArgumentNullException(nameof(workspaces));
        this.ifcAdapter = ifcAdapter
            ?? throw new ArgumentNullException(nameof(ifcAdapter));
        this.states = states ?? throw new ArgumentNullException(nameof(states));
        this.slots = slots ?? throw new ArgumentNullException(nameof(slots));
        this.timeProvider = timeProvider
            ?? throw new ArgumentNullException(nameof(timeProvider));
        this.directoryLeases = directoryLeases
            ?? WindowsLocalAttemptDirectoryLeaseFactory.Create();
    }

    public Task<IReadOnlyList<WorkerWorkspaceObservation>> DiscoverWorkspacesAsync(
        CancellationToken cancellationToken)
    {
        cancellationToken.ThrowIfCancellationRequested();
        foreach (DurableIfcHostAttemptState state in states.Enumerate().ToArray())
        {
            RequireStoredState(state);
            _ = CompleteReceiptBoundLocalDeletion(state);
        }
        var active = workspaces.DiscoverActive().ToDictionary(
            value => value.Identity.AttemptHandle,
            StringComparer.Ordinal);
        var quarantined = workspaces.DiscoverQuarantined().ToDictionary(
            value => value.Identity.AttemptHandle,
            StringComparer.Ordinal);
        var result = new Dictionary<string, WorkerWorkspaceObservation>(
            StringComparer.Ordinal);
        foreach (DurableIfcHostAttemptState state in states.Enumerate())
        {
            RequireStoredState(state);
            string handle = state.Attempt.AttemptHandle;
            bool hasActive = active.TryGetValue(handle, out var activeWorkspace);
            bool hasQuarantined = quarantined.TryGetValue(
                handle,
                out var quarantinedWorkspace);
            if (hasActive && hasQuarantined)
            {
                throw new InvalidDataException(
                    "The same attempt exists in active and quarantine roots.");
            }
            AttemptWorkspaceIdentity? observedIdentity = hasActive
                ? activeWorkspace!.Identity
                : hasQuarantined
                    ? quarantinedWorkspace!.Identity
                    : null;
            if (observedIdentity is not null
                && observedIdentity != state.Identity)
            {
                throw new InvalidDataException(
                    "The durable host state does not match its exact workspace identity.");
            }
            if (observedIdentity is not null
                && state.LocalDeletion?.State
                    == WindowsLocalDeletionCheckpointState.DELETED)
            {
                throw new InvalidDataException(
                    "A locally deleted attempt unexpectedly regained a workspace.");
            }
            if (observedIdentity is null && state.DeletionReceipt is null)
            {
                throw new InvalidDataException(
                    "A durable host attempt without a deletion receipt has no workspace.");
            }
            WorkerWorkspaceLocation location = hasActive
                ? WorkerWorkspaceLocation.ACTIVE
                : WorkerWorkspaceLocation.QUARANTINED;
            result.Add(handle, new WorkerWorkspaceObservation(
                handle,
                RequireJobHandle(state.Attempt.JobHandle),
                location,
                StateDigest(state),
                timeProvider.GetUtcNow(),
                state.DataHubAcknowledgementDigest is not null));
            active.Remove(handle);
            quarantined.Remove(handle);
        }

        foreach (AttemptWorkspaceLease orphan in active.Values)
        {
            result.Add(
                orphan.Identity.AttemptHandle,
                Observation(orphan.Identity, WorkerWorkspaceLocation.ACTIVE));
        }
        foreach (QuarantinedAttemptWorkspace orphan in quarantined.Values)
        {
            result.Add(
                orphan.Identity.AttemptHandle,
                Observation(
                    orphan.Identity,
                    WorkerWorkspaceLocation.QUARANTINED));
        }
        return Task.FromResult<IReadOnlyList<WorkerWorkspaceObservation>>(
            result.Values.OrderBy(value => value.AttemptHandle, StringComparer.Ordinal)
                .ToArray());
    }

    public Task<WorkerPreparedWorkspace> PrepareWorkspaceAsync(
        WorkerAttemptDescription attempt,
        CancellationToken cancellationToken)
    {
        cancellationToken.ThrowIfCancellationRequested();
        RequireIfcAttempt(attempt, nodeId);
        AttemptWorkspaceIdentity identity = Identity(attempt);
        var hostAttempt = new IfcHostAttempt(
            attempt.AttemptHandle,
            attempt.ModelHandle,
            attempt.LeaseEpoch,
            attempt.FencingTokenDigest,
            attempt.SourceContentSha256,
            attempt.SourceSizeBytes,
            attempt.ConfigDigest,
            NodeId: nodeId,
            JobHandle: attempt.JobHandle);
        DurableIfcHostAttemptState? existing = states.Enumerate()
            .SingleOrDefault(value => StringComparer.Ordinal.Equals(
                value.Attempt.AttemptHandle,
                attempt.AttemptHandle));
        if (existing is not null)
        {
            RequireStoredState(existing);
            if (existing.Identity != identity)
            {
                throw new InvalidDataException(
                    "The durable host attempt does not match the exact platform claim.");
            }
            RequireExactAttempt(attempt, existing.Attempt);
        }
        QuarantinedAttemptWorkspace? quarantined = workspaces
            .DiscoverQuarantined()
            .SingleOrDefault(value => StringComparer.Ordinal.Equals(
                value.Identity.AttemptHandle,
                attempt.AttemptHandle));
        if (quarantined is not null && existing is null)
        {
            throw new InvalidDataException(
                "A quarantined workspace cannot be resumed without durable host state.");
        }
        if (quarantined is not null
            && (existing!.CleanupIntent is not null
                || existing.DeletionReceipt is not null
                || existing.LocalDeletion is not null))
        {
            throw new InvalidDataException(
                "A cleanup-bound quarantined workspace cannot be restored for execution.");
        }
        AttemptWorkspaceLease lease = quarantined is null
            ? workspaces.Create(identity)
            : workspaces.Restore(quarantined);
        states.Save(existing ?? new DurableIfcHostAttemptState(
            DurableStateSchemaVersion,
            identity,
            hostAttempt,
            Imported: false,
            CleanupIntent: null,
            DeletionReceipt: null));
        return Task.FromResult(new WorkerPreparedWorkspace(
            Path.GetRelativePath(
                workspaceRoot,
                Path.Combine(lease.DirectoryPath, "source.ifc")),
            Path.GetRelativePath(workspaceRoot, lease.DirectoryPath)));
    }

    public async Task<WorkerArtifactPackage> ExecuteAsync(
        WorkerAttemptDescription attempt,
        string exactSourcePath,
        string artifactOutputPath,
        IProgress<WorkerAttemptProgress> progress,
        CancellationToken cancellationToken)
    {
        RequireIfcAttempt(attempt, nodeId);
        ArgumentNullException.ThrowIfNull(progress);
        DurableIfcHostAttemptState state = states.Load(attempt.AttemptHandle);
        RequireStoredState(state);
        RequireExactAttempt(attempt, state.Attempt);
        AttemptWorkspaceLease lease = workspaces.Create(Identity(attempt));
        string attemptRoot = lease.DirectoryPath;
        RequireExactPath(
            Path.Combine(attemptRoot, "source.ifc"),
            exactSourcePath,
            nameof(exactSourcePath));
        RequireExactPath(
            attemptRoot,
            artifactOutputPath,
            nameof(artifactOutputPath));

        IfcHostAttempt? rehydratedAttempt = null;
        if (state.Imported && state.Attempt.MarkerDigest is null)
        {
            rehydratedAttempt = await ifcAdapter.RehydrateAndVerifyAsync(
                state.Attempt,
                cancellationToken).ConfigureAwait(false);
            state = state with { Attempt = rehydratedAttempt };
            RequireStoredState(state);
            states.Save(state);
        }

        WorkerArtifactPackage? recovered = await TryRecoverArtifactPackageAsync(
            state,
            artifactOutputPath,
            cancellationToken).ConfigureAwait(false);
        if (recovered is not null)
        {
            progress.Report(new WorkerAttemptProgress(
                10_000,
                "PACKAGE_RECOVERED"));
            return recovered;
        }

        using IDisposable conversion = await slots.AcquireAsync(
            WorkerSlotKind.IFC_CONVERSION,
            cancellationToken).ConfigureAwait(false);
        IfcHostAttempt bound;
        if (state.Imported)
        {
            bound = rehydratedAttempt
                ?? await ifcAdapter.RehydrateAndVerifyAsync(
                    state.Attempt,
                    cancellationToken).ConfigureAwait(false);
        }
        else
        {
            try
            {
                await using var source = new FileStream(
                    exactSourcePath,
                    FileMode.Open,
                    FileAccess.Read,
                    FileShare.Read,
                    1024 * 1024,
                    FileOptions.Asynchronous | FileOptions.SequentialScan);
                bound = await ifcAdapter.PrepareAndImportAsync(
                    state.Attempt,
                    exactSourcePath,
                    source,
                    cancellationToken).ConfigureAwait(false);
            }
            catch (Exception error)
            {
                MarkSafeFailureStage(error, "IFC_HOST_IMPORT_FAILED");
                throw;
            }
            state = state with
            {
                Attempt = bound,
                Imported = true,
            };
            RequireStoredState(state);
            states.Save(state);
        }

        progress.Report(new WorkerAttemptProgress(1_000, "IFC_IMPORTED"));
        IfcArtifactPackage package;
        try
        {
            package = await ifcAdapter.ConvertAndExportAsync(
                bound,
                (proof, token) => PersistContainerProofAsync(
                    attempt,
                    proof,
                    token),
                cancellationToken).ConfigureAwait(false);
        }
        catch (IfcHostOperationException error)
            when (StringComparer.Ordinal.Equals(
                error.Code,
                "CONVERSION_FAILED"))
        {
            throw new WorkerAttemptExecutionException(
                WorkerAttemptFailureDisposition.RETRYABLE,
                "CONVERSION_FAILED",
                "The IFC converter exited without a reusable artifact package.",
                error);
        }
        WorkerArtifactMember[] members = package.Members
            .Select(member => ConvertMember(member, artifactOutputPath))
            .OrderBy(member => member.Slot)
            .ToArray();
        WorkerArtifactSlot[] expected = Enum.GetValues<WorkerArtifactSlot>();
        if (!members.Select(member => member.Slot).SequenceEqual(expected))
        {
            throw new InvalidDataException(
                "The IFC adapter did not return the canonical eight payloads plus manifest.");
        }
        progress.Report(new WorkerAttemptProgress(10_000, "PACKAGE_EXPORTED"));
        return new WorkerArtifactPackage(package.InventoryDigest, members);
    }

    private static async Task<WorkerArtifactPackage?>
        TryRecoverArtifactPackageAsync(
            DurableIfcHostAttemptState state,
            string artifactOutputPath,
            CancellationToken cancellationToken)
    {
        string root = Path.TrimEndingDirectorySeparator(
            Path.GetFullPath(artifactOutputPath));
        string packageRoot = root;
        if (state.Attempt.MarkerDigest is { } markerDigest)
        {
            if (!IsSha256(markerDigest))
            {
                throw new InvalidDataException(
                    "The durable local IFC artifact package marker is invalid.");
            }
            packageRoot = Path.GetFullPath(Path.Combine(root, markerDigest));
            WorkspacePathGuard.RequireWithin(root, packageRoot);
            WorkspacePathGuard.RejectExistingLinks(packageRoot);
        }
        string[] paths = ReusableArtifacts
            .Select(contract => Path.Combine(packageRoot, contract.RelativePath))
            .ToArray();
        int present = paths.Count(File.Exists);
        bool hasPartial = Directory.Exists(packageRoot)
            && Directory.EnumerateFiles(
                    packageRoot,
                    "*.part",
                    SearchOption.TopDirectoryOnly)
                .Any();
        if (present == 0 && !hasPartial)
        {
            return null;
        }
        if (!state.Imported
            || present != ReusableArtifacts.Length
            || hasPartial)
        {
            throw new InvalidDataException(
                "The durable local IFC artifact package is incomplete.");
        }

        var members = new List<WorkerArtifactMember>(
            ReusableArtifacts.Length);
        foreach (ReusableArtifactContract contract in ReusableArtifacts)
        {
            cancellationToken.ThrowIfCancellationRequested();
            string path = Path.GetFullPath(
                Path.Combine(packageRoot, contract.RelativePath));
            WorkspacePathGuard.RequireWithin(root, path);
            WorkspacePathGuard.RejectExistingLinks(path);
            var info = new FileInfo(path);
            if (!info.Exists
                || info.Length < 1
                || info.Length > contract.MaximumBytes)
            {
                throw new InvalidDataException(
                    "A durable local IFC artifact is unavailable or exceeds its size limit.");
            }
            await using var input = new FileStream(
                path,
                FileMode.Open,
                FileAccess.Read,
                FileShare.Read,
                1024 * 1024,
                FileOptions.Asynchronous | FileOptions.SequentialScan);
            string digest = Convert.ToHexString(
                    await SHA256.HashDataAsync(input, cancellationToken)
                        .ConfigureAwait(false))
                .ToLowerInvariant();
            members.Add(new WorkerArtifactMember(
                contract.Slot,
                Path.GetRelativePath(root, path),
                info.Length,
                digest,
                contract.MimeType));
        }

        string inventoryInput = string.Concat(
            members
                .OrderBy(member => member.Slot.ToString(), StringComparer.Ordinal)
                .Select(member => "|" + member.Slot + ":" + member.ContentSha256));
        string inventoryDigest = Convert.ToHexString(
                SHA256.HashData(Encoding.UTF8.GetBytes(inventoryInput)))
            .ToLowerInvariant();
        return new WorkerArtifactPackage(
            inventoryDigest,
            members.AsReadOnly());
    }

    private sealed record ReusableArtifactContract(
        WorkerArtifactSlot Slot,
        string RelativePath,
        string MimeType,
        long MaximumBytes);

    public async Task<WorkerCleanupResult> CleanupAsync(
        WorkerCleanupRequest request,
        CancellationToken cancellationToken)
    {
        ArgumentNullException.ThrowIfNull(request);
        DurableIfcHostAttemptState state;
        try
        {
            state = states.Load(request.AttemptHandle);
            RequireStoredState(state);
            state = CompleteReceiptBoundLocalDeletion(state);
            RequireExactCleanup(request, state.Attempt);
            RequireWorkspaceMatchesState(
                state,
                allowMissing: state.CleanupIntent is not null);
        }
        catch (Exception error)
        {
            MarkSafeFailureStage(error, "RECOVERY_HOST_STATE_INVALID");
            throw;
        }
        IfcHostCleanupAuthorizationDigest requestedIntent = CleanupIntent(request);
        try
        {
            if (state.CleanupIntent is null)
            {
                try
                {
                    DateTimeOffset now = timeProvider.GetUtcNow();
                    if (request.AuthorizationExpiresAt <= now
                        || request.AuthorizationIssuedAt > now.AddMinutes(1))
                    {
                        throw new InvalidOperationException(
                            "The cleanup authorization is expired or not yet valid.");
                    }
                    IfcHostAttempt bound;
                    try
                    {
                        bound = await ifcAdapter.BindForCleanupAsync(
                            state.Attempt,
                            requestedIntent,
                            cancellationToken).ConfigureAwait(false);
                    }
                    catch (Exception error)
                    {
                        MarkSafeFailureStage(
                            error,
                            "RECOVERY_HOST_REHYDRATE_FAILED");
                        throw;
                    }
                    state = state with
                    {
                        Attempt = bound,
                        CleanupIntent = requestedIntent,
                    };
                    try
                    {
                        RequireStoredState(state);
                    }
                    catch (Exception error)
                    {
                        MarkSafeFailureStage(
                            error,
                            "RECOVERY_HOST_BIND_STATE_INVALID");
                        throw;
                    }
                    try
                    {
                        states.Save(state);
                    }
                    catch (Exception error)
                    {
                        MarkSafeFailureStage(
                            error,
                            "RECOVERY_HOST_BIND_STATE_SAVE_FAILED");
                        throw;
                    }
                }
                catch (Exception error)
                {
                    MarkSafeFailureStage(
                        error,
                        "RECOVERY_HOST_INTENT_BIND_FAILED");
                    throw;
                }
            }
            else if (state.CleanupIntent != requestedIntent)
            {
                DateTimeOffset now = timeProvider.GetUtcNow();
                if (CanRotateCleanupIntent(
                        state,
                        state.CleanupIntent,
                        requestedIntent,
                        now))
                {
                    try
                    {
                        state = state with { CleanupIntent = requestedIntent };
                        RequireStoredState(state);
                        states.Save(state);
                    }
                    catch (Exception error)
                    {
                        MarkSafeFailureStage(
                            error,
                            "RECOVERY_HOST_INTENT_ROTATION_PERSIST_FAILED");
                        throw;
                    }
                }
                else if (!CanReuseCompletedCleanupForRenewedAuthorization(
                             state,
                             state.CleanupIntent,
                             requestedIntent,
                             now))
                {
                    var mismatch = new InvalidOperationException(
                        "Cleanup does not match the durable cleanup intent.");
                    MarkSafeFailureStage(
                        mismatch,
                        CleanupIntentMismatchCode(
                            state,
                            state.CleanupIntent,
                            requestedIntent,
                            now));
                    throw mismatch;
                }
            }
        }
        catch (Exception error)
        {
            MarkSafeFailureStage(error, "RECOVERY_HOST_INTENT_INVALID");
            throw;
        }

        IfcHostDeletionReceiptIdentity receiptIdentity;
        try
        {
            if (state.DeletionReceipt is null)
            {
                receiptIdentity = await ifcAdapter.QuarantineAndDeleteAsync(
                    state.Attempt,
                    state.CleanupIntent,
                    cancellationToken).ConfigureAwait(false);
                state = state with
                {
                    DeletionReceipt = receiptIdentity,
                    CleanupCompletedAt = timeProvider.GetUtcNow(),
                    CleanupOutcome = WorkerCleanupOutcome.DELETED,
                };
                states.Save(state);
            }
            else
            {
                receiptIdentity = state.DeletionReceipt;
            }
        }
        catch (Exception error)
        {
            MarkSafeFailureStage(error, "RECOVERY_HOST_DELETE_FAILED");
            throw;
        }

        try
        {
            IfcHostDeletionReceipt receipt = await ifcAdapter
                .QueryDeletionReceiptAsync(receiptIdentity, cancellationToken)
                .ConfigureAwait(false);
            if (receipt.State is not (
                    IfcHostDeletionReceiptState.DELETED
                        or IfcHostDeletionReceiptState.ACKNOWLEDGED))
            {
                throw new InvalidOperationException(
                    "The WSL deletion receipt is not durably complete.");
            }
            state = EnsureLocalDeletionCheckpoint(state);
            state = CompleteReceiptBoundLocalDeletion(state);
        }
        catch (Exception error)
        {
            MarkSafeFailureStage(error, "RECOVERY_HOST_RECEIPT_FAILED");
            throw;
        }
        return new WorkerCleanupResult(
            state.CleanupOutcome
                ?? throw new InvalidDataException(
                    "The durable host cleanup has no stable outcome."),
            receiptIdentity.DeletionTombstoneDigest,
            state.CleanupCompletedAt
                ?? throw new InvalidDataException(
                    "The durable host cleanup has no stable completion time."));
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

    private static bool CanRotateCleanupIntent(
        DurableIfcHostAttemptState state,
        IfcHostCleanupAuthorizationDigest current,
        IfcHostCleanupAuthorizationDigest requested,
        DateTimeOffset now)
    {
        if (state.DeletionReceipt is not null
            || state.LocalDeletion is not null
            || state.CleanupCompletedAt is not null
            || state.CleanupOutcome is not null
            || state.DataHubAcknowledgementDigest is not null
            || requested.IssuedAt < current.IssuedAt
            || requested.ExpiresAt <= current.ExpiresAt
            || requested.IssuedAt > now.AddMinutes(1)
            || requested.ExpiresAt <= now)
        {
            return false;
        }
        return HasSameCleanupScope(current, requested);
    }

    private static bool CanReuseCompletedCleanupForRenewedAuthorization(
        DurableIfcHostAttemptState state,
        IfcHostCleanupAuthorizationDigest current,
        IfcHostCleanupAuthorizationDigest requested,
        DateTimeOffset now) =>
        state.DeletionReceipt is not null
        && state.CleanupCompletedAt is not null
        && state.CleanupOutcome is not null
        && state.DataHubAcknowledgementDigest is null
        && requested.IssuedAt >= current.IssuedAt
        && requested.ExpiresAt > current.ExpiresAt
        && requested.IssuedAt <= now.AddMinutes(1)
        && requested.ExpiresAt > now
        && HasSameCleanupScope(current, requested);

    private static bool HasSameCleanupScope(
        IfcHostCleanupAuthorizationDigest current,
        IfcHostCleanupAuthorizationDigest requested) =>
        current.Binding == requested.Binding
        && StringComparer.Ordinal.Equals(current.JobHandle, requested.JobHandle)
        && current.TerminalStatus == requested.TerminalStatus
        && StringComparer.Ordinal.Equals(
            current.PublicationHandle,
            requested.PublicationHandle)
        && StringComparer.Ordinal.Equals(
            current.BatchHandle,
            requested.BatchHandle)
        && StringComparer.Ordinal.Equals(
            current.ArtifactSetDigest,
            requested.ArtifactSetDigest);

    private static bool CanAcceptRenewedPlatformAcknowledgement(
        DurableIfcHostAttemptState state,
        WorkerCleanupAcknowledgement acknowledgement) =>
        state.CleanupIntent is not null
        && state.DeletionReceipt is not null
        && state.CleanupCompletedAt is not null
        && state.CleanupOutcome is not null
        && state.DataHubAcknowledgementDigest is null
        && IsSha256(acknowledgement.AuthorizationDigest)
        && StringComparer.Ordinal.Equals(
            state.DeletionReceipt.CleanupAuthorizationDigest,
            state.CleanupIntent.AuthorizationDigest);

    private static string CleanupIntentMismatchCode(
        DurableIfcHostAttemptState state,
        IfcHostCleanupAuthorizationDigest current,
        IfcHostCleanupAuthorizationDigest requested,
        DateTimeOffset now)
    {
        if (!HasSameCleanupScope(current, requested))
        {
            return "RECOVERY_HOST_INTENT_SCOPE_MISMATCH";
        }
        if (requested.IssuedAt < current.IssuedAt
            || requested.ExpiresAt <= current.ExpiresAt)
        {
            return "RECOVERY_HOST_INTENT_NOT_NEWER";
        }
        if (requested.IssuedAt > now.AddMinutes(1)
            || requested.ExpiresAt <= now)
        {
            return "RECOVERY_HOST_INTENT_TIME_INVALID";
        }
        if (state.DataHubAcknowledgementDigest is not null)
        {
            return "RECOVERY_HOST_INTENT_ALREADY_ACKED";
        }
        if (state.DeletionReceipt is not null
            && (state.CleanupCompletedAt is null
                || state.CleanupOutcome is null))
        {
            return "RECOVERY_HOST_INTENT_RECEIPT_INCOMPLETE";
        }
        return "RECOVERY_HOST_INTENT_STATE_BLOCKED";
    }

    public async Task ConfirmCleanupAcknowledgedAsync(
        WorkerCleanupAcknowledgement acknowledgement,
        CancellationToken cancellationToken)
    {
        ArgumentNullException.ThrowIfNull(acknowledgement);
        DurableIfcHostAttemptState state = states.Load(
            acknowledgement.AttemptHandle);
        RequireStoredState(state);
        IfcHostDeletionReceiptIdentity receipt = state.DeletionReceipt
            ?? throw new InvalidOperationException(
                "The exact local deletion receipt was not persisted.");
        if (!StringComparer.Ordinal.Equals(
                receipt.NodeId,
                acknowledgement.NodeId)
            || !StringComparer.Ordinal.Equals(
                receipt.JobHandle,
                acknowledgement.JobHandle)
            || !StringComparer.Ordinal.Equals(
                receipt.AttemptHandle,
                acknowledgement.AttemptHandle)
            || receipt.LeaseEpoch != acknowledgement.LeaseEpoch
            || !StringComparer.Ordinal.Equals(
                receipt.FencingTokenDigest,
                acknowledgement.FencingTokenDigest)
            || (!StringComparer.Ordinal.Equals(
                    receipt.CleanupAuthorizationDigest,
                    acknowledgement.AuthorizationDigest)
                && !CanAcceptRenewedPlatformAcknowledgement(
                    state,
                    acknowledgement))
            || !StringComparer.Ordinal.Equals(
                receipt.DeletionTombstoneDigest,
                acknowledgement.LocalEvidenceDigest))
        {
            throw new InvalidOperationException(
                "The DataHub cleanup acknowledgement does not match the durable host receipt.");
        }
        if (state.DataHubAcknowledgementDigest is string persistedDigest)
        {
            if (!StringComparer.Ordinal.Equals(
                    persistedDigest,
                    acknowledgement.DataHubAcknowledgementDigest))
            {
                throw new InvalidOperationException(
                    "The repeated DataHub acknowledgement does not match durable host state.");
            }
            IfcHostDeletionReceipt replayed = await ifcAdapter
                .QueryDeletionReceiptAsync(receipt, cancellationToken)
                .ConfigureAwait(false);
            if (replayed.State != IfcHostDeletionReceiptState.ACKNOWLEDGED
                || !StringComparer.Ordinal.Equals(
                    replayed.DataHubAcknowledgementDigest,
                    persistedDigest))
            {
                throw new InvalidOperationException(
                    "The durable WSL deletion acknowledgement is incomplete.");
            }
            return;
        }
        IfcHostDeletionReceipt confirmed = await ifcAdapter
            .AcknowledgeDeletionReceiptAsync(
                receipt,
                acknowledgement.DataHubAcknowledgementDigest,
                cancellationToken).ConfigureAwait(false);
        if (confirmed.State != IfcHostDeletionReceiptState.ACKNOWLEDGED
            || !StringComparer.Ordinal.Equals(
                confirmed.DataHubAcknowledgementDigest,
                acknowledgement.DataHubAcknowledgementDigest))
        {
            throw new InvalidOperationException(
                "The WSL deletion receipt acknowledgement did not complete.");
        }
        states.Save(state with
        {
            DataHubAcknowledgementDigest = acknowledgement
                .DataHubAcknowledgementDigest,
        });
    }

    public async Task FinalizeCompletedAsync(
        string attemptHandle,
        CancellationToken cancellationToken)
    {
        DurableIfcHostAttemptState state = states.Load(attemptHandle);
        RequireStoredState(state);
        IfcHostDeletionReceiptIdentity receipt = state.DeletionReceipt
            ?? throw new InvalidOperationException(
                "A completed host attempt has no durable deletion receipt.");
        string acknowledgementDigest = state.DataHubAcknowledgementDigest
            ?? throw new InvalidOperationException(
                "A completed host attempt has no durable platform acknowledgement.");
        IfcHostDeletionReceipt confirmed = await ifcAdapter
            .QueryDeletionReceiptAsync(receipt, cancellationToken)
            .ConfigureAwait(false);
        if (confirmed.State != IfcHostDeletionReceiptState.ACKNOWLEDGED
            || !StringComparer.Ordinal.Equals(
                confirmed.DataHubAcknowledgementDigest,
                acknowledgementDigest))
        {
            throw new InvalidOperationException(
                "The durable WSL deletion acknowledgement is incomplete.");
        }
        bool hasActive = workspaces.DiscoverActive().Any(value =>
            StringComparer.Ordinal.Equals(
                value.Identity.AttemptHandle,
                attemptHandle));
        bool hasQuarantined = workspaces.DiscoverQuarantined().Any(value =>
            StringComparer.Ordinal.Equals(
                value.Identity.AttemptHandle,
                attemptHandle));
        if (hasActive || hasQuarantined)
        {
            throw new InvalidOperationException(
                "A completed host attempt still has a local workspace.");
        }
        states.Delete(attemptHandle);
    }

    public async Task StopAndQuarantineAsync(
        WorkerQuarantineRequest request,
        CancellationToken cancellationToken)
    {
        ArgumentNullException.ThrowIfNull(request);
        DurableIfcHostAttemptState? state = states.Enumerate().SingleOrDefault(
            value => StringComparer.Ordinal.Equals(
                value.Attempt.AttemptHandle,
                request.AttemptHandle));
        if (state is not null) RequireStoredState(state);
        if (state is not null && state.Imported)
        {
            IfcHostAttempt bound = await ifcAdapter.RehydrateAndVerifyAsync(
                state.Attempt,
                cancellationToken).ConfigureAwait(false);
            await ifcAdapter.CancelAndConfirmStoppedAsync(
                bound,
                cancellationToken).ConfigureAwait(false);
        }

        AttemptWorkspaceLease? active = workspaces.DiscoverActive()
            .SingleOrDefault(value => StringComparer.Ordinal.Equals(
                value.Identity.AttemptHandle,
                request.AttemptHandle));
        if (active is not null)
        {
            if (state is not null && active.Identity != state.Identity)
            {
                throw new InvalidDataException(
                    "The active workspace does not match the exact durable attempt identity.");
            }
            _ = workspaces.Quarantine(active);
        }
    }

    private WorkerWorkspaceObservation Observation(
        AttemptWorkspaceIdentity identity,
        WorkerWorkspaceLocation location) => new(
            identity.AttemptHandle,
            identity.JobHandle,
            location,
            IdentityDigest(identity),
            timeProvider.GetUtcNow());

    private void RequireWorkspaceMatchesState(
        DurableIfcHostAttemptState state,
        bool allowMissing)
    {
        AttemptWorkspaceLease? active = workspaces.DiscoverActive()
            .SingleOrDefault(value => StringComparer.Ordinal.Equals(
                value.Identity.AttemptHandle,
                state.Identity.AttemptHandle));
        QuarantinedAttemptWorkspace? quarantined = workspaces
            .DiscoverQuarantined()
            .SingleOrDefault(value => StringComparer.Ordinal.Equals(
                value.Identity.AttemptHandle,
                state.Identity.AttemptHandle));
        if (active is not null && quarantined is not null)
        {
            throw new InvalidDataException(
                "The same attempt exists in active and quarantine roots.");
        }
        AttemptWorkspaceIdentity? observed = active?.Identity
            ?? quarantined?.Identity;
        if (observed is null)
        {
            if (!allowMissing)
            {
                throw new InvalidDataException(
                    "The exact durable host attempt has no local workspace.");
            }
            return;
        }
        if (state.LocalDeletion?.State
            == WindowsLocalDeletionCheckpointState.DELETED)
        {
            throw new InvalidDataException(
                "A locally deleted attempt unexpectedly regained a workspace.");
        }
        if (observed != state.Identity)
        {
            throw new InvalidDataException(
                "The local workspace does not match the exact durable attempt identity.");
        }
    }

    private static void RequireIfcAttempt(
        WorkerAttemptDescription attempt,
        string expectedNodeId)
    {
        ArgumentNullException.ThrowIfNull(attempt);
        if (!StringComparer.Ordinal.Equals(attempt.NodeId, expectedNodeId))
        {
            throw new InvalidDataException(
                "The platform claim belongs to a different worker node.");
        }
        if (attempt.Capability != WorkerNodeCapability.IFC_OPEN_SOURCE
            || attempt.SourceFormat != WorkerSourceFormat.IFC)
        {
            throw new NotSupportedException(
                "This Windows worker release admits IFC_OPEN_SOURCE only; RVT is not enabled.");
        }
    }

    private static string StateDigest(DurableIfcHostAttemptState state) =>
        Sha256(string.Join(
            '\n',
            "windows-ifc-host-state-v6",
            state.SchemaVersion,
            state.Identity.NodeId,
            state.Identity.JobHandle,
            state.Identity.AttemptHandle,
            state.Identity.LeaseEpoch,
            state.Identity.FencingTokenDigest,
            state.Identity.SourceHandle,
            state.Identity.SourceBindingDigest,
            state.Identity.SourceSha256,
            state.Attempt.NodeId,
            state.Attempt.JobHandle,
            state.Attempt.AttemptHandle,
            state.Attempt.ModelHandle,
            state.Attempt.LeaseEpoch,
            state.Attempt.FencingTokenDigest,
            state.Attempt.SourceSha256,
            state.Attempt.SourceSizeBytes,
            state.Attempt.ConfigDigest,
            state.Attempt.ContainerSpecDigest ?? "-",
            state.Attempt.ContainerIdDigest ?? "-",
            state.Imported ? "IMPORTED" : "PREPARED",
            CleanupIntentDigest(state.CleanupIntent),
            state.DeletionReceipt?.DeletionTombstoneDigest ?? "-",
            state.CleanupCompletedAt?.ToUniversalTime().ToString("O") ?? "-",
            state.CleanupOutcome?.ToString() ?? "-",
            state.DataHubAcknowledgementDigest ?? "-",
            LocalDeletionCheckpointDigest(state.LocalDeletion)));

    private static string CleanupIntentDigest(
        IfcHostCleanupAuthorizationDigest? intent)
    {
        if (intent is null) return "-";
        Wire.WorkerBinding binding = intent.Binding;
        return Sha256(string.Join(
            '\n',
            "windows-ifc-cleanup-intent-v1",
            binding.NodeId,
            binding.AttemptHandle,
            binding.LeaseEpoch,
            binding.FencingTokenDigest,
            intent.JobHandle,
            intent.AuthorizationDigest,
            intent.TerminalStatus,
            intent.PublicationHandle ?? "-",
            intent.BatchHandle ?? "-",
            intent.ArtifactSetDigest ?? "-",
            intent.IssuedAt.ToUniversalTime().ToString("O"),
            intent.ExpiresAt.ToUniversalTime().ToString("O")));
    }

    private static string LocalDeletionCheckpointDigest(
        WindowsLocalDeletionCheckpoint? checkpoint)
    {
        if (checkpoint is null) return "-";
        return Sha256(string.Join(
            '\n',
            "windows-local-deletion-checkpoint-v3",
            checkpoint.Identity.NodeId,
            checkpoint.Identity.JobHandle,
            checkpoint.Identity.AttemptHandle,
            checkpoint.Identity.LeaseEpoch,
            checkpoint.Identity.FencingTokenDigest,
            checkpoint.Identity.SourceHandle,
            checkpoint.Identity.SourceBindingDigest,
            checkpoint.Identity.SourceSha256,
            Path.GetFullPath(checkpoint.QuarantineDirectoryPath),
            Path.GetFullPath(checkpoint.QuarantineRootPath),
            checkpoint.QuarantineRootIdentity.VolumeSerialNumber.ToString(
                "X8",
                CultureInfo.InvariantCulture),
            checkpoint.QuarantineRootIdentity.FileId.ToString(
                "X16",
                CultureInfo.InvariantCulture),
            checkpoint.DirectoryIdentity.VolumeSerialNumber.ToString(
                "X8",
                CultureInfo.InvariantCulture),
            checkpoint.DirectoryIdentity.FileId.ToString(
                "X16",
                CultureInfo.InvariantCulture),
            checkpoint.DeletionTombstoneDigest,
            checkpoint.BindingDigest,
            checkpoint.State));
    }

    private static string LocalDeletionBindingDigest(
        AttemptWorkspaceIdentity identity,
        IfcHostDeletionReceiptIdentity receipt,
        string quarantineDirectoryPath,
        string quarantineRootPath,
        WindowsLocalAttemptDirectoryIdentity quarantineRootIdentity,
        WindowsLocalAttemptDirectoryIdentity directoryIdentity) => Sha256(
        string.Join(
        '\n',
        "windows-local-deletion-binding-v3",
        identity.NodeId,
        identity.JobHandle,
        identity.AttemptHandle,
        identity.LeaseEpoch,
        identity.FencingTokenDigest,
        identity.SourceHandle,
        identity.SourceBindingDigest,
        identity.SourceSha256,
        Path.GetFullPath(quarantineDirectoryPath),
        Path.GetFullPath(quarantineRootPath),
        quarantineRootIdentity.VolumeSerialNumber.ToString(
            "X8",
            CultureInfo.InvariantCulture),
        quarantineRootIdentity.FileId.ToString(
            "X16",
            CultureInfo.InvariantCulture),
        directoryIdentity.VolumeSerialNumber.ToString(
            "X8",
            CultureInfo.InvariantCulture),
        directoryIdentity.FileId.ToString(
            "X16",
            CultureInfo.InvariantCulture),
        receipt.NodeId,
        receipt.JobHandle,
        receipt.AttemptHandle,
        receipt.LeaseEpoch,
        receipt.FencingTokenDigest,
        receipt.MarkerDigest,
        receipt.CleanupAuthorizationDigest,
        receipt.DeletionTombstoneDigest));

    private static string IdentityDigest(AttemptWorkspaceIdentity identity) =>
        Sha256(string.Join(
            '\n',
            "windows-attempt-workspace-v1",
            identity.NodeId,
            identity.AttemptHandle,
            identity.JobHandle,
            identity.LeaseEpoch,
            identity.FencingTokenDigest,
            identity.SourceHandle,
            identity.SourceBindingDigest,
            identity.SourceSha256));

    private static AttemptWorkspaceIdentity Identity(
        WorkerAttemptDescription attempt) => new(
            attempt.NodeId,
            attempt.AttemptHandle,
            attempt.JobHandle,
            attempt.LeaseEpoch,
            attempt.FencingTokenDigest,
            attempt.SourceHandle,
            attempt.SourceBindingDigest,
            attempt.SourceContentSha256);

    private static string Sha256(string value) => Convert.ToHexString(
        SHA256.HashData(Encoding.UTF8.GetBytes(value))).ToLowerInvariant();

    private static string RequireJobHandle(string? value) =>
        value is not null && value.StartsWith("bimjob_", StringComparison.Ordinal)
            ? value
            : throw new InvalidDataException(
                "The durable host attempt has no exact job identity.");

    private Task PersistContainerProofAsync(
        WorkerAttemptDescription expected,
        IfcHostContainerProof proof,
        CancellationToken cancellationToken)
    {
        cancellationToken.ThrowIfCancellationRequested();
        ArgumentNullException.ThrowIfNull(proof);
        DurableIfcHostAttemptState state = states.Load(expected.AttemptHandle);
        RequireStoredState(state);
        RequireExactAttempt(expected, state.Attempt);
        if (!IsSha256(proof.ContainerSpecDigest)
            || !IsSha256(proof.ContainerIdDigest))
        {
            throw new InvalidDataException(
                "The WSL IFC helper returned invalid container proof.");
        }
        IfcHostAttempt current = state.Attempt;
        if (current.ContainerSpecDigest is null)
        {
            states.Save(state with
            {
                Attempt = current with
                {
                    ContainerSpecDigest = proof.ContainerSpecDigest,
                    ContainerIdDigest = proof.ContainerIdDigest,
                },
            });
            return Task.CompletedTask;
        }
        if (!StringComparer.Ordinal.Equals(
                current.ContainerSpecDigest,
                proof.ContainerSpecDigest)
            || !StringComparer.Ordinal.Equals(
                current.ContainerIdDigest,
                proof.ContainerIdDigest))
        {
            throw new InvalidDataException(
                "The durable container proof cannot change after persistence.");
        }
        return Task.CompletedTask;
    }

    private static void RequireExactAttempt(
        WorkerAttemptDescription expected,
        IfcHostAttempt actual)
    {
        if (!StringComparer.Ordinal.Equals(expected.NodeId, actual.NodeId)
            || !StringComparer.Ordinal.Equals(
                expected.AttemptHandle,
                actual.AttemptHandle)
            || !StringComparer.Ordinal.Equals(
                expected.ModelHandle,
                actual.ModelHandle)
            || !StringComparer.Ordinal.Equals(expected.JobHandle, actual.JobHandle)
            || expected.LeaseEpoch != actual.LeaseEpoch
            || !StringComparer.Ordinal.Equals(
                expected.FencingTokenDigest,
                actual.FencingTokenDigest)
            || !StringComparer.Ordinal.Equals(
                expected.SourceContentSha256,
                actual.SourceSha256)
            || expected.SourceSizeBytes != actual.SourceSizeBytes
            || !StringComparer.Ordinal.Equals(
                expected.ConfigDigest,
                actual.ConfigDigest))
        {
            throw new InvalidDataException(
                "The durable IFC host attempt does not match the exact platform claim.");
        }
    }

    private void RequireStoredState(DurableIfcHostAttemptState state)
    {
        ArgumentNullException.ThrowIfNull(state);
        if (!StringComparer.Ordinal.Equals(
                state.SchemaVersion,
                DurableStateSchemaVersion))
        {
            throw new InvalidDataException(
                "The durable host attempt schema is not supported by this release; drain or clean old in-flight work before upgrading.");
        }
        AttemptWorkspaceIdentity identity = state.Identity
            ?? throw new InvalidDataException(
                "The durable host state has no exact workspace identity.");
        IfcHostAttempt attempt = state.Attempt
            ?? throw new InvalidDataException(
                "The durable host state has no exact IFC attempt identity.");
        if (!StringComparer.Ordinal.Equals(identity.NodeId, attempt.NodeId)
            || !StringComparer.Ordinal.Equals(
                identity.AttemptHandle,
                attempt.AttemptHandle)
            || !StringComparer.Ordinal.Equals(identity.JobHandle, attempt.JobHandle)
            || identity.LeaseEpoch != attempt.LeaseEpoch
            || !StringComparer.Ordinal.Equals(
                identity.FencingTokenDigest,
                attempt.FencingTokenDigest)
            || string.IsNullOrWhiteSpace(identity.SourceHandle)
            || string.IsNullOrWhiteSpace(identity.SourceBindingDigest)
            || !IsOpaqueModelHandle(attempt.ModelHandle)
            || !StringComparer.Ordinal.Equals(
                identity.SourceSha256,
                attempt.SourceSha256))
        {
            throw new InvalidDataException(
                "The durable host attempt and workspace identities do not match.");
        }
        bool hasContainerSpecDigest = attempt.ContainerSpecDigest is not null;
        bool hasContainerIdDigest = attempt.ContainerIdDigest is not null;
        if (hasContainerSpecDigest != hasContainerIdDigest
            || (hasContainerSpecDigest
                && (!IsSha256(attempt.ContainerSpecDigest)
                    || !IsSha256(attempt.ContainerIdDigest))))
        {
            throw new InvalidDataException(
                "The durable host attempt has incomplete or invalid container proof.");
        }
        IfcHostCleanupAuthorizationDigest? cleanupIntent = state.CleanupIntent;
        if (cleanupIntent is not null)
        {
            Wire.WorkerBinding binding = cleanupIntent.Binding
                ?? throw new InvalidDataException(
                    "The durable cleanup intent has no exact worker binding.");
            if (string.IsNullOrWhiteSpace(attempt.MarkerDigest)
                || string.IsNullOrWhiteSpace(attempt.ContainerName)
                || !StringComparer.Ordinal.Equals(binding.NodeId, attempt.NodeId)
                || !StringComparer.Ordinal.Equals(
                    binding.AttemptHandle,
                    attempt.AttemptHandle)
                || binding.LeaseEpoch != attempt.LeaseEpoch
                || !StringComparer.Ordinal.Equals(
                    binding.FencingTokenDigest,
                    attempt.FencingTokenDigest)
                || !StringComparer.Ordinal.Equals(
                    cleanupIntent.JobHandle,
                    attempt.JobHandle)
                || !IsSha256(cleanupIntent.AuthorizationDigest)
                || cleanupIntent.ExpiresAt <= cleanupIntent.IssuedAt)
            {
                throw new InvalidDataException(
                    "The durable cleanup intent does not match its exact host attempt.");
            }
            bool published = cleanupIntent.TerminalStatus
                == Wire.ServerAttemptStatus.SUCCEEDED;
            if (published != (cleanupIntent.PublicationHandle is not null)
                || published != (cleanupIntent.BatchHandle is not null)
                || published != (cleanupIntent.ArtifactSetDigest is not null)
                || (!published
                    && cleanupIntent.TerminalStatus is not (
                        Wire.ServerAttemptStatus.RETRYABLE_FAILED
                            or Wire.ServerAttemptStatus.FINAL_FAILED
                            or Wire.ServerAttemptStatus.CANCELED)))
            {
                throw new InvalidDataException(
                    "The durable cleanup intent has invalid terminal evidence.");
            }
        }
        bool hasDeletionReceipt = state.DeletionReceipt is not null;
        bool hasCleanupTime = state.CleanupCompletedAt is not null;
        bool hasCleanupOutcome = state.CleanupOutcome is not null;
        if (hasDeletionReceipt != hasCleanupTime
            || hasDeletionReceipt != hasCleanupOutcome)
        {
            throw new InvalidDataException(
                "The durable cleanup receipt, outcome and completion time are inconsistent.");
        }
        if (hasDeletionReceipt && cleanupIntent is null)
        {
            throw new InvalidDataException(
                "The durable deletion receipt has no preceding cleanup intent.");
        }
        if (state.DataHubAcknowledgementDigest is not null
            && state.DeletionReceipt is null)
        {
            throw new InvalidDataException(
                "An acknowledged host cleanup has no durable deletion receipt.");
        }
        if (state.DeletionReceipt is IfcHostDeletionReceiptIdentity receipt
            && (!StringComparer.Ordinal.Equals(receipt.NodeId, attempt.NodeId)
                || !StringComparer.Ordinal.Equals(
                    receipt.AttemptHandle,
                    attempt.AttemptHandle)
                || !StringComparer.Ordinal.Equals(
                    receipt.JobHandle,
                    attempt.JobHandle)
                || receipt.LeaseEpoch != attempt.LeaseEpoch
                || !StringComparer.Ordinal.Equals(
                    receipt.FencingTokenDigest,
                    attempt.FencingTokenDigest)
                || !StringComparer.Ordinal.Equals(
                    receipt.MarkerDigest,
                    attempt.MarkerDigest)
                || !StringComparer.Ordinal.Equals(
                    receipt.CleanupAuthorizationDigest,
                    cleanupIntent?.AuthorizationDigest)))
        {
            throw new InvalidDataException(
                "The durable deletion receipt does not match its exact host attempt.");
        }
        WindowsLocalDeletionCheckpoint? localDeletion = state.LocalDeletion;
        if (localDeletion is not null)
        {
            IfcHostDeletionReceiptIdentity durableReceipt = state.DeletionReceipt
                ?? throw new InvalidDataException(
                    "The local deletion checkpoint has no durable WSL receipt.");
            if (localDeletion.Identity != identity
                || !Enum.IsDefined(localDeletion.State)
                || !StringComparer.Ordinal.Equals(
                    localDeletion.DeletionTombstoneDigest,
                    durableReceipt.DeletionTombstoneDigest)
                || !IsSha256(localDeletion.BindingDigest)
                || !StringComparer.Ordinal.Equals(
                    localDeletion.BindingDigest,
                    LocalDeletionBindingDigest(
                        identity,
                        durableReceipt,
                        localDeletion.QuarantineDirectoryPath,
                        localDeletion.QuarantineRootPath,
                        localDeletion.QuarantineRootIdentity,
                        localDeletion.DirectoryIdentity)))
            {
                throw new InvalidDataException(
                    "The local deletion checkpoint does not match its exact receipt and attempt identity.");
            }
            ValidateLocalDeletionCheckpointPath(localDeletion);
        }
        if (state.DataHubAcknowledgementDigest is not null
            && localDeletion?.State
                != WindowsLocalDeletionCheckpointState.DELETED)
        {
            throw new InvalidDataException(
                "An acknowledged cleanup has no completed local deletion checkpoint.");
        }
    }

    private static bool IsOpaqueModelHandle(string? value) =>
        value is not null
        && value.StartsWith("bimmodel_", StringComparison.Ordinal)
        && value.Length == "bimmodel_".Length + 64
        && value["bimmodel_".Length..].All(character =>
            character is >= '0' and <= '9' or >= 'a' and <= 'f');

    private static void RequireExactCleanup(
        WorkerCleanupRequest request,
        IfcHostAttempt attempt)
    {
        if (!StringComparer.Ordinal.Equals(request.NodeId, attempt.NodeId)
            || !StringComparer.Ordinal.Equals(
                request.JobHandle,
                attempt.JobHandle)
            || !StringComparer.Ordinal.Equals(
                request.AttemptHandle,
                attempt.AttemptHandle)
            || request.LeaseEpoch != attempt.LeaseEpoch
            || !StringComparer.Ordinal.Equals(
                request.FencingTokenDigest,
                attempt.FencingTokenDigest))
        {
            throw new InvalidOperationException(
                "Cleanup does not match the exact durable IFC host attempt.");
        }
    }

    private static IfcHostCleanupAuthorizationDigest CleanupIntent(
        WorkerCleanupRequest request) => new(
        new Wire.WorkerBinding(
            request.NodeId,
            request.AttemptHandle,
            request.LeaseEpoch,
            request.FencingTokenDigest),
        request.JobHandle,
        request.AuthorizationDigest,
        ToServerTerminalStatus(request),
        request.PublicationHandle,
        request.BatchHandle,
        request.ArtifactSetDigest,
        request.AuthorizationIssuedAt,
        request.AuthorizationExpiresAt);

    private static bool IsSha256(string? value) =>
        value is { Length: 64 }
        && value.All(character =>
            character is >= '0' and <= '9'
                or >= 'a' and <= 'f');

    private static Wire.ServerAttemptStatus ToServerTerminalStatus(
        WorkerCleanupRequest request) => request.AuthorizationKind switch
        {
            WorkerCleanupAuthorizationKind.PUBLISHED_ARTIFACT =>
                Wire.ServerAttemptStatus.SUCCEEDED,
            WorkerCleanupAuthorizationKind.TERMINAL_ATTEMPT =>
                request.TerminalStatus switch
                {
                    WorkerTerminalAttemptStatus.RETRYABLE_FAILED =>
                        Wire.ServerAttemptStatus.RETRYABLE_FAILED,
                    WorkerTerminalAttemptStatus.FINAL_FAILED =>
                        Wire.ServerAttemptStatus.FINAL_FAILED,
                    WorkerTerminalAttemptStatus.CANCELED =>
                        Wire.ServerAttemptStatus.CANCELED,
                    _ => throw new InvalidOperationException(
                        "Terminal cleanup requires one exact terminal status."),
                },
            _ => throw new InvalidOperationException(
                "The cleanup authorization kind is unknown."),
        };

    private static WorkerArtifactMember ConvertMember(
        IfcArtifactPackageMember member,
        string artifactRoot)
    {
        if (!Enum.TryParse(member.UploadSlot, ignoreCase: false, out WorkerArtifactSlot slot)
            || !Enum.IsDefined(slot))
        {
            throw new InvalidDataException(
                "The IFC adapter returned an unknown artifact slot.");
        }
        string root = Path.TrimEndingDirectorySeparator(
            Path.GetFullPath(artifactRoot));
        string path = Path.GetFullPath(member.LocalPath);
        WorkspacePathGuard.RequireWithin(root, path);
        WorkspacePathGuard.RejectExistingLinks(path);
        var info = new FileInfo(path);
        if (!info.Exists || info.Length != member.SizeBytes)
        {
            throw new InvalidDataException(
                "The IFC adapter artifact no longer matches its inventory.");
        }
        string relative = Path.GetRelativePath(root, path);
        if (Path.IsPathFullyQualified(relative)
            || relative.StartsWith("..", StringComparison.Ordinal))
        {
            throw new InvalidDataException(
                "The IFC adapter artifact escaped the trusted attempt workspace.");
        }
        return new WorkerArtifactMember(
            slot,
            relative,
            member.SizeBytes,
            member.Sha256,
            member.MimeType);
    }

    private DurableIfcHostAttemptState EnsureLocalDeletionCheckpoint(
        DurableIfcHostAttemptState state)
    {
        RequireStoredState(state);
        if (state.LocalDeletion is not null) return state;
        IfcHostDeletionReceiptIdentity receipt = state.DeletionReceipt
            ?? throw new InvalidOperationException(
                "Local deletion requires the exact durable WSL receipt.");
        AttemptWorkspaceLease? active = workspaces.DiscoverActive()
            .SingleOrDefault(value => StringComparer.Ordinal.Equals(
                value.Identity.AttemptHandle,
                state.Identity.AttemptHandle));
        QuarantinedAttemptWorkspace? existingQuarantine = workspaces
            .DiscoverQuarantined()
            .SingleOrDefault(value => StringComparer.Ordinal.Equals(
                value.Identity.AttemptHandle,
                state.Identity.AttemptHandle));
        if (active is not null && existingQuarantine is not null)
        {
            throw new InvalidDataException(
                "The same attempt exists in active and quarantine roots.");
        }
        if (active is not null && active.Identity != state.Identity)
        {
            throw new InvalidDataException(
                "The active workspace does not match the exact durable attempt identity.");
        }
        if (existingQuarantine is not null
            && existingQuarantine.Identity != state.Identity)
        {
            throw new InvalidDataException(
                "The quarantined workspace does not match the exact durable attempt identity.");
        }
        QuarantinedAttemptWorkspace? quarantined = active is null
            ? existingQuarantine
            : workspaces.Quarantine(active);
        if (quarantined is null)
        {
            throw new InvalidDataException(
                "A receipt-bound local deletion has no exact workspace to stage.");
        }
        if (quarantined.Identity != state.Identity)
        {
            throw new InvalidDataException(
                "The quarantined workspace identity changed before deletion.");
        }
        string directoryPath = Path.GetFullPath(quarantined.DirectoryPath);
        string quarantineRootPath = Path.GetFullPath(
            workspaces.QuarantineRootPath);
        using IWindowsLocalAttemptDirectoryLease directoryLease =
            directoryLeases.Acquire(quarantineRootPath, directoryPath);
        WindowsLocalAttemptDirectoryLeaseIdentity leaseIdentity =
            directoryLease.ReadIdentity();
        var checkpoint = new WindowsLocalDeletionCheckpoint(
            state.Identity,
            directoryPath,
            quarantineRootPath,
            leaseIdentity.QuarantineRootIdentity,
            leaseIdentity.DirectoryIdentity,
            receipt.DeletionTombstoneDigest,
            LocalDeletionBindingDigest(
                state.Identity,
                receipt,
                directoryPath,
                quarantineRootPath,
                leaseIdentity.QuarantineRootIdentity,
                leaseIdentity.DirectoryIdentity),
            WindowsLocalDeletionCheckpointState.DELETE_PENDING);
        DurableIfcHostAttemptState staged = state with
        {
            LocalDeletion = checkpoint,
        };
        RequireStoredState(staged);
        states.Save(staged);
        return staged;
    }

    private DurableIfcHostAttemptState CompleteReceiptBoundLocalDeletion(
        DurableIfcHostAttemptState state)
    {
        RequireStoredState(state);
        WindowsLocalDeletionCheckpoint? checkpoint = state.LocalDeletion;
        if (checkpoint is null) return state;
        ValidateLocalDeletionCheckpointPath(checkpoint);
        string directoryPath = checkpoint.QuarantineDirectoryPath;
        FileAttributes? pathAttributes = ReadExistingPathAttributes(directoryPath);
        bool directoryExists = pathAttributes is FileAttributes attributes
            && (attributes & FileAttributes.Directory) != 0;
        bool fileExists = pathAttributes is not null && !directoryExists;
        if (checkpoint.State == WindowsLocalDeletionCheckpointState.DELETED)
        {
            if (directoryExists || fileExists)
            {
                throw new InvalidDataException(
                    "A completed local deletion path unexpectedly exists again.");
            }
            return state;
        }
        if (fileExists)
        {
            throw new InvalidDataException(
                "The receipt-bound quarantine path is no longer a directory.");
        }
        if (directoryExists)
        {
            using IWindowsLocalAttemptDirectoryLease directoryLease =
                directoryLeases.Acquire(
                    checkpoint.QuarantineRootPath,
                    directoryPath);
            RequireExactLocalDirectoryIdentity(
                checkpoint,
                directoryLease.ReadIdentity());
            AttemptWorkspaceLease? active = workspaces.DiscoverActive()
                .SingleOrDefault(value => StringComparer.Ordinal.Equals(
                    value.Identity.AttemptHandle,
                    checkpoint.Identity.AttemptHandle));
            if (active is not null)
            {
                throw new InvalidDataException(
                    "A receipt-bound deletion cannot coexist with an active workspace.");
            }
            string markerPath = Path.Combine(
                directoryPath,
                ".attempt-identity.json");
            if (Directory.Exists(markerPath))
            {
                throw new InvalidDataException(
                    "The quarantine identity marker was replaced by a directory.");
            }
            if (File.Exists(markerPath))
            {
                QuarantinedAttemptWorkspace? observed = workspaces
                    .DiscoverQuarantined()
                    .SingleOrDefault(value => StringComparer.Ordinal.Equals(
                        value.Identity.AttemptHandle,
                        checkpoint.Identity.AttemptHandle));
                if (observed is null
                    || observed.Identity != checkpoint.Identity
                    || !StringComparer.OrdinalIgnoreCase.Equals(
                        Path.GetFullPath(observed.DirectoryPath),
                        directoryPath))
                {
                    throw new InvalidDataException(
                        "The quarantined workspace does not match its receipt-bound identity.");
                }
            }
            else
            {
                WorkspacePathGuard.RejectExistingLinks(directoryPath);
                WorkspacePathGuard.RejectLinksRecursively(directoryPath);
            }

            RequireExactLocalDirectoryIdentity(
                checkpoint,
                directoryLease.ReadIdentity());
            directoryLease.DeleteRecursively();
            if (ReadExistingPathAttributes(directoryPath) is not null)
            {
                throw new IOException(
                    "The receipt-bound local deletion did not remove its exact directory.");
            }

            return SaveCompletedLocalDeletion(state, checkpoint);
        }

        using IWindowsLocalAttemptRootLease rootLease =
            directoryLeases.AcquireRoot(checkpoint.QuarantineRootPath);
        if (rootLease.ReadIdentity() != checkpoint.QuarantineRootIdentity)
        {
            throw new InvalidDataException(
                "The receipt-bound quarantine root identity changed before deletion recovery.");
        }
        if (rootLease.ChildExists(directoryPath))
        {
            throw new InvalidDataException(
                "The receipt-bound quarantine child reappeared during deletion recovery.");
        }
        return SaveCompletedLocalDeletion(state, checkpoint);
    }

    private DurableIfcHostAttemptState SaveCompletedLocalDeletion(
        DurableIfcHostAttemptState state,
        WindowsLocalDeletionCheckpoint checkpoint)
    {
        DurableIfcHostAttemptState completed = state with
        {
            LocalDeletion = checkpoint with
            {
                State = WindowsLocalDeletionCheckpointState.DELETED,
            },
        };
        RequireStoredState(completed);
        states.Save(completed);
        return completed;
    }

    private void ValidateLocalDeletionCheckpointPath(
        WindowsLocalDeletionCheckpoint checkpoint)
    {
        if (!Path.IsPathFullyQualified(checkpoint.QuarantineDirectoryPath))
        {
            throw new InvalidDataException(
                "The receipt-bound quarantine path is not fully qualified.");
        }
        string directoryPath = Path.GetFullPath(
            checkpoint.QuarantineDirectoryPath);
        if (!Path.IsPathFullyQualified(checkpoint.QuarantineRootPath))
        {
            throw new InvalidDataException(
                "The receipt-bound quarantine root is not fully qualified.");
        }
        string configuredRoot = Path.GetFullPath(workspaces.QuarantineRootPath);
        string checkpointRoot = Path.GetFullPath(checkpoint.QuarantineRootPath);
        if (!StringComparer.OrdinalIgnoreCase.Equals(
                configuredRoot,
                checkpointRoot))
        {
            throw new InvalidDataException(
                "The receipt-bound quarantine root no longer matches configuration.");
        }
        WorkspacePathGuard.RequireWithin(configuredRoot, directoryPath);
        string expectedPath = Path.Combine(
            configuredRoot,
            checkpoint.Identity.AttemptHandle);
        if (!StringComparer.OrdinalIgnoreCase.Equals(
                Path.GetFullPath(expectedPath),
                directoryPath))
        {
            throw new InvalidDataException(
                "The receipt-bound quarantine path does not match its attempt identity.");
        }
        WorkspacePathGuard.RejectExistingLinks(configuredRoot);
        WorkspacePathGuard.RejectExistingLinks(directoryPath);
    }

    private void RequireExactLocalDirectoryIdentity(
        WindowsLocalDeletionCheckpoint checkpoint,
        WindowsLocalAttemptDirectoryLeaseIdentity observed)
    {
        if (observed.QuarantineRootIdentity
                != checkpoint.QuarantineRootIdentity
            || observed.DirectoryIdentity != checkpoint.DirectoryIdentity)
        {
            throw new InvalidDataException(
                "The receipt-bound quarantine root or directory identity changed before deletion.");
        }
    }

    private static FileAttributes? ReadExistingPathAttributes(string path)
    {
        try
        {
            return File.GetAttributes(path);
        }
        catch (FileNotFoundException)
        {
            return null;
        }
        catch (DirectoryNotFoundException)
        {
            return null;
        }
    }

    private static void RequireExactPath(
        string expected,
        string actual,
        string parameterName)
    {
        if (!StringComparer.OrdinalIgnoreCase.Equals(
                Path.GetFullPath(expected),
                Path.GetFullPath(actual)))
        {
            throw new InvalidDataException(
                $"{parameterName} does not match the exact trusted attempt workspace.");
        }
    }
}

internal sealed class DpapiIfcHostAttemptStateStore : IIfcHostAttemptStateStore
{
    private const int MaximumStateBytes = 32 * 1024;
    private static readonly JsonSerializerOptions Json = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        PropertyNameCaseInsensitive = false,
        UnmappedMemberHandling = System.Text.Json.Serialization.JsonUnmappedMemberHandling.Disallow,
        MaxDepth = 8,
    };
    private readonly string root;
    private readonly byte[] entropy;
    private readonly DataProtectionScope dpapiScope;
    private readonly IHostAttemptStateFileSecurity fileSecurity;
    private readonly HostAttemptStateAtomicFileWriter atomicWriter;

    public DpapiIfcHostAttemptStateStore(
        string stateRoot,
        string nodeId,
        string serviceSid)
    {
        if (!OperatingSystem.IsWindows())
        {
            throw new PlatformNotSupportedException(
                "The production host state store requires Windows DPAPI.");
        }
        root = Path.Combine(
            WorkerNodeOptions.RequireLocalAbsolutePath(stateRoot, nameof(stateRoot)),
            "host-attempts");
        dpapiScope = DpapiScopeForWorkerIdentity(serviceSid);
        fileSecurity = new WindowsNtfsHostAttemptStateFileSecurity(serviceSid);
        fileSecurity.PreparePath(
            root,
            root,
            HostAttemptStatePathKind.Root);
        fileSecurity.ValidatePath(
            root,
            root,
            HostAttemptStatePathKind.Root);
        atomicWriter = new HostAttemptStateAtomicFileWriter(root, fileSecurity);
        entropy = SHA256.HashData(Encoding.UTF8.GetBytes(
            "zhuoyu-bim-host-attempt-state-v1\n" + nodeId));
    }

    public IReadOnlyList<DurableIfcHostAttemptState> Enumerate()
    {
        fileSecurity.ValidatePath(
            root,
            root,
            HostAttemptStatePathKind.Root);
        return Directory
            .EnumerateFiles(root, "bimattempt_*.state", SearchOption.TopDirectoryOnly)
            .Order(StringComparer.Ordinal)
            .Select(Read)
            .ToArray();
    }

    public DurableIfcHostAttemptState Load(string attemptHandle) =>
        Read(PathFor(attemptHandle));

    public void Save(DurableIfcHostAttemptState state)
    {
        ArgumentNullException.ThrowIfNull(state);
        byte[] plaintext = JsonSerializer.SerializeToUtf8Bytes(state, Json);
        if (plaintext.Length > MaximumStateBytes)
        {
            throw new InvalidDataException("The host attempt state is too large.");
        }
        byte[] protectedBytes = ProtectedData.Protect(
            plaintext,
            entropy,
            dpapiScope);
        try
        {
            atomicWriter.Write(
                PathFor(state.Attempt.AttemptHandle),
                protectedBytes);
        }
        finally
        {
            CryptographicOperations.ZeroMemory(plaintext);
            CryptographicOperations.ZeroMemory(protectedBytes);
        }
    }

    public void Delete(string attemptHandle)
    {
        string path = PathFor(attemptHandle);
        fileSecurity.ValidatePath(
            root,
            path,
            HostAttemptStatePathKind.State);
        if (File.Exists(path)) File.Delete(path);
    }

    private DurableIfcHostAttemptState Read(string path)
    {
        WorkspacePathGuard.RequireWithin(root, path);
        string attemptHandle = Path.GetFileNameWithoutExtension(path);
        if (!StringComparer.OrdinalIgnoreCase.Equals(
                Path.GetFullPath(path),
                Path.GetFullPath(PathFor(attemptHandle))))
        {
            throw new InvalidDataException(
                "The protected host attempt state filename is invalid.");
        }
        fileSecurity.ValidatePath(
            root,
            path,
            HostAttemptStatePathKind.State);
        byte[] protectedBytes = File.ReadAllBytes(path);
        if (protectedBytes.Length is < 1 or > MaximumStateBytes * 2)
        {
            throw new InvalidDataException("The protected host attempt state is invalid.");
        }
        byte[] plaintext = ProtectedData.Unprotect(
            protectedBytes,
            entropy,
            dpapiScope);
        try
        {
            return JsonSerializer.Deserialize<DurableIfcHostAttemptState>(
                    plaintext,
                    Json)
                ?? throw new InvalidDataException(
                    "The protected host attempt state is empty.");
        }
        catch (JsonException error)
        {
            throw new InvalidDataException(
                "The protected host attempt state is invalid.",
                error);
        }
        finally
        {
            CryptographicOperations.ZeroMemory(protectedBytes);
            CryptographicOperations.ZeroMemory(plaintext);
        }
    }

    internal static DataProtectionScope DpapiScopeForWorkerIdentity(
        string workerIdentitySid) =>
        workerIdentitySid.StartsWith("S-1-5-21-", StringComparison.Ordinal)
            ? DataProtectionScope.LocalMachine
            : DataProtectionScope.CurrentUser;

    private string PathFor(string attemptHandle)
    {
        if (!attemptHandle.StartsWith("bimattempt_", StringComparison.Ordinal)
            || attemptHandle.Length != "bimattempt_".Length + 64
            || attemptHandle["bimattempt_".Length..].Any(character =>
                character is not (>= '0' and <= '9' or >= 'a' and <= 'f')))
        {
            throw new ArgumentException(
                "The host state key must be one opaque attempt handle.",
                nameof(attemptHandle));
        }
        string path = Path.Combine(root, attemptHandle + ".state");
        WorkspacePathGuard.RequireWithin(root, path);
        return path;
    }
}
