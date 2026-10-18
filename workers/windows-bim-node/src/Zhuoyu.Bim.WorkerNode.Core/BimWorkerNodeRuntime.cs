using Wire = Zhuoyu.Bim.WorkerNode.Protocol.V1;

namespace Zhuoyu.Bim.WorkerNode.Core;

public sealed class BimWorkerNodeRuntime : IAsyncDisposable
{
    private readonly BimWorkerNodeRuntimeOptions options;
    private readonly IWorkerRuntimeRemote remote;
    private readonly FileAttemptSnapshotRepository snapshots;
    private readonly WorkerAttemptPipeline pipeline;
    private readonly WorkerRecoveryCoordinator recovery;
    private readonly TimeProvider timeProvider;
    private readonly object stateGate = new();
    private readonly SemaphoreSlim startupFlight = new(1, 1);
    private readonly SemaphoreSlim claimFlight = new(1, 1);
    private readonly TaskCompletionSource operationsCompleted = new(
        TaskCreationOptions.RunContinuationsAsynchronously);
    private int activeOperations;
    private bool registered;
    private bool recovered;
    private bool draining;
    private bool disposed;
    private Task? disposeTask;

    private BimWorkerNodeRuntime(
        BimWorkerNodeRuntimeOptions options,
        IWorkerAttemptHost host,
        IWorkerRuntimeRemote remote,
        FileAttemptSnapshotRepository snapshots,
        DurableWorkerState durableState,
        TimeProvider timeProvider)
    {
        this.options = ValidateOptions(options);
        this.remote = remote ?? throw new ArgumentNullException(nameof(remote));
        this.snapshots = snapshots
            ?? throw new ArgumentNullException(nameof(snapshots));
        ArgumentNullException.ThrowIfNull(durableState);
        this.timeProvider = timeProvider
            ?? throw new ArgumentNullException(nameof(timeProvider));
        pipeline = new WorkerAttemptPipeline(
            options.NodeId,
            options.AgentBuildDigest,
            options.WorkspaceRoot,
            options.PublicationPollInterval,
            remote,
            durableState,
            host,
            timeProvider);
        recovery = new WorkerRecoveryCoordinator(
            options.NodeId,
            snapshots,
            remote,
            host,
            pipeline,
            durableState,
            timeProvider);
    }

    public static BimWorkerNodeRuntime CreateForWindowsService(
        WindowsBimWorkerClientOptions clientOptions,
        BimWorkerNodeRuntimeOptions runtimeOptions,
        IWorkerAttemptHost host)
    {
        ArgumentNullException.ThrowIfNull(clientOptions);
        BimWorkerNodeRuntimeOptions safe = ValidateOptions(runtimeOptions);
        ArgumentNullException.ThrowIfNull(host);
        if (!OperatingSystem.IsWindows())
        {
            throw new PlatformNotSupportedException(
                "The production BIM worker runtime requires Windows.");
        }

        var trustedClient = new BimWorkerTrustedClient(
            clientOptions,
            safe.WorkspaceRoot,
            TimeProvider.System);
        var remote = new TrustedWorkerRuntimeRemote(trustedClient);
        try
        {
            var revisionAnchor = new RuntimeRevisionAnchor();
            WindowsDpapiScope dpapiScope = DurableWorkerState
                .DpapiScopeForWorkerIdentity(safe.ServiceSid);
            var snapshots = FileAttemptSnapshotRepository.CreateProduction(
                Path.Combine(safe.StateRoot, "attempts"),
                dpapiScope,
                safe.ServiceSid,
                revisionAnchor);
            var durableState = new DurableWorkerState(
                FileClaimExchangeJournal.CreateProduction(
                    Path.Combine(safe.StateRoot, "claims"),
                    dpapiScope,
                    safe.ServiceSid),
                snapshots,
                remote,
                new RuntimeTrustedClock(TimeProvider.System));
            return new BimWorkerNodeRuntime(
                safe,
                host,
                remote,
                snapshots,
                durableState,
                TimeProvider.System);
        }
        catch
        {
            remote.Dispose();
            throw;
        }
    }

    internal static BimWorkerNodeRuntime CreateForTesting(
        BimWorkerNodeRuntimeOptions runtimeOptions,
        IWorkerAttemptHost host,
        IWorkerRuntimeRemote remote,
        FileAttemptSnapshotRepository snapshots,
        DurableWorkerState durableState,
        TimeProvider timeProvider) =>
        new(
            runtimeOptions,
            host,
            remote,
            snapshots,
            durableState,
            timeProvider);

    public async Task<WorkerRegistrationResult> RegisterAsync(
        WorkerNodeCapabilityReport report,
        CancellationToken cancellationToken)
    {
        ArgumentNullException.ThrowIfNull(report);
        using RuntimeOperation operation = EnterOperation();
        await startupFlight.WaitAsync(cancellationToken).ConfigureAwait(false);
        try
        {
            lock (stateGate)
            {
                if (registered)
                {
                    throw new InvalidOperationException(
                        "The worker node is already registered.");
                }
                if (draining)
                {
                    throw new InvalidOperationException(
                        "A draining worker cannot register as active.");
                }
            }
            Wire.CapabilityReport wireReport = ToWire(report);
            Wire.NodeRegistrationResponse response = await remote.RegisterAsync(
                new Wire.NodeRegistrationRequest(
                    ProtocolWireValidation.NewMetadata(timeProvider),
                    wireReport),
                cancellationToken).ConfigureAwait(false);
            lock (stateGate)
            {
                registered = response.Decision
                    == Wire.RegistrationDecision.ACCEPTED;
                recovered = false;
                if (!registered) draining = true;
            }
            return new WorkerRegistrationResult(
                (WorkerRegistrationDecision)response.Decision,
                response.NextHeartbeatAt,
                response.ServerTime);
        }
        finally
        {
            startupFlight.Release();
        }
    }

    public async Task<WorkerHeartbeatResult> HeartbeatAsync(
        WorkerResourceCapacity resources,
        CancellationToken cancellationToken)
    {
        ArgumentNullException.ThrowIfNull(resources);
        using RuntimeOperation operation = EnterOperation();
        Wire.NodeRuntimeState runtimeState;
        lock (stateGate)
        {
            RequireRegisteredLocked();
            runtimeState = draining
                ? Wire.NodeRuntimeState.DRAINING
                : Wire.NodeRuntimeState.ACTIVE;
        }
        Wire.ActiveAttemptHeartbeat[] attempts = snapshots
            .EnumerateAttemptHandles()
            .Select(snapshots.Load)
            .Where(value => IsHeartbeatState(value.Snapshot.State))
            .Select(value => new Wire.ActiveAttemptHeartbeat(
                ToWire(value.Snapshot.Binding!),
                ToWirePhase(value.Snapshot.State),
                0,
                timeProvider.GetUtcNow()))
            .ToArray();
        Wire.NodeHeartbeatResponse response = await remote.HeartbeatAsync(
            new Wire.NodeHeartbeatRequest(
                ProtocolWireValidation.NewMetadata(timeProvider),
                options.NodeId,
                runtimeState,
                attempts,
                ToWire(resources)),
            cancellationToken).ConfigureAwait(false);
        if (response.Directive != Wire.HeartbeatDirective.CONTINUE)
        {
            lock (stateGate)
            {
                draining = true;
            }
        }
        return new WorkerHeartbeatResult(
            (WorkerHeartbeatDirective)response.Directive,
            response.NextHeartbeatAt,
            response.ServerTime);
    }

    public async Task<IReadOnlyList<WorkerRecoveryResult>> RecoverAsync(
        CancellationToken cancellationToken)
    {
        using RuntimeOperation operation = EnterOperation();
        await startupFlight.WaitAsync(cancellationToken).ConfigureAwait(false);
        try
        {
            lock (stateGate)
            {
                RequireRegisteredLocked();
                if (recovered)
                {
                    throw new InvalidOperationException(
                        "Startup recovery has already completed.");
                }
            }
            IReadOnlyList<WorkerRecoveryResult> results =
                await recovery.RecoverAsync(cancellationToken)
                    .ConfigureAwait(false);
            lock (stateGate)
            {
                recovered = true;
            }
            return results;
        }
        finally
        {
            startupFlight.Release();
        }
    }

    public async Task<WorkerCycleResult> TryRunOneAsync(
        WorkerClaimCapacity capacity,
        CancellationToken cancellationToken)
    {
        ArgumentNullException.ThrowIfNull(capacity);
        using RuntimeOperation operation = EnterOperation();
        await claimFlight.WaitAsync(cancellationToken).ConfigureAwait(false);
        try
        {
            lock (stateGate)
            {
                RequireRegisteredLocked();
                if (!recovered)
                {
                    throw new InvalidOperationException(
                        "Startup recovery must complete before the worker claims work.");
                }
                if (draining)
                {
                    throw new InvalidOperationException(
                        "A draining worker cannot claim work.");
                }
            }
            WorkerCycleResult result = await pipeline.TryRunOneAsync(
                capacity,
                cancellationToken).ConfigureAwait(false);
            if (result.Disposition == WorkerCycleDisposition.DRAINED
                || result.DrainAfterAttempt)
            {
                lock (stateGate)
                {
                    draining = true;
                }
            }
            return result;
        }
        finally
        {
            claimFlight.Release();
        }
    }

    public async Task DrainAsync(
        WorkerDrainReason reason,
        CancellationToken cancellationToken)
    {
        if (!Enum.IsDefined(reason))
        {
            throw new ArgumentOutOfRangeException(nameof(reason));
        }
        using RuntimeOperation operation = EnterOperation();
        lock (stateGate)
        {
            RequireRegisteredLocked();
            draining = true;
        }
        Wire.NodeDrainResponse response = await remote.DrainAsync(
            new Wire.NodeDrainRequest(
                ProtocolWireValidation.NewMetadata(timeProvider),
                options.NodeId,
                Wire.DrainMode.GRACEFUL,
                (Wire.DrainReason)reason),
            cancellationToken).ConfigureAwait(false);
        if (!response.Accepted)
        {
            throw new InvalidOperationException(
                "The platform did not acknowledge the node drain request.");
        }
    }

    public ValueTask DisposeAsync()
    {
        lock (stateGate)
        {
            if (disposeTask is not null) return new ValueTask(disposeTask);
            disposed = true;
            draining = true;
            if (activeOperations == 0)
            {
                operationsCompleted.TrySetResult();
            }
            disposeTask = DisposeWhenIdleAsync();
            return new ValueTask(disposeTask);
        }
    }

    private async Task DisposeWhenIdleAsync()
    {
        await operationsCompleted.Task.ConfigureAwait(false);
        remote.Dispose();
        startupFlight.Dispose();
        claimFlight.Dispose();
    }

    private static BimWorkerNodeRuntimeOptions ValidateOptions(
        BimWorkerNodeRuntimeOptions options)
    {
        ArgumentNullException.ThrowIfNull(options);
        RequireLocalRoot(options.StateRoot, nameof(options.StateRoot));
        RequireLocalRoot(options.WorkspaceRoot, nameof(options.WorkspaceRoot));
        if (string.IsNullOrWhiteSpace(options.ServiceSid)
            || options.ServiceSid.Length > 184
            || options.ServiceSid.Any(char.IsControl))
        {
            throw new ArgumentException(
                "A valid Windows service SID is required.",
                nameof(options.ServiceSid));
        }
        ContractValueValidation.RequireOpaqueHandle(
            options.NodeId,
            "bimnode_",
            nameof(options.NodeId));
        ContractValueValidation.RequireLowercaseSha256(
            options.AgentBuildDigest,
            nameof(options.AgentBuildDigest));
        if (options.PublicationPollInterval <= TimeSpan.Zero
            || options.PublicationPollInterval > TimeSpan.FromMinutes(1))
        {
            throw new ArgumentOutOfRangeException(
                nameof(options.PublicationPollInterval));
        }
        return options with
        {
            StateRoot = Path.TrimEndingDirectorySeparator(
                Path.GetFullPath(options.StateRoot)),
            WorkspaceRoot = Path.TrimEndingDirectorySeparator(
                Path.GetFullPath(options.WorkspaceRoot)),
        };
    }

    private Wire.CapabilityReport ToWire(WorkerNodeCapabilityReport report)
    {
        Wire.NodeCapability[] capabilities = report.Capabilities
            .Select(value => (Wire.NodeCapability)value)
            .Distinct()
            .Order()
            .ToArray();
        Wire.ToolIdentity[] tools = report.Tools
            .Select(tool => new Wire.ToolIdentity(
                (Wire.ToolKind)tool.Tool,
                tool.Version,
                tool.BuildDigest))
            .OrderBy(tool => tool.Tool)
            .ToArray();
        return new Wire.CapabilityReport(
            options.NodeId,
            report.AgentVersion,
            options.AgentBuildDigest,
            report.OperatingSystem,
            report.OperatingSystemBuild,
            capabilities,
            tools,
            ToWire(report.Resources),
            report.ObservedAt);
    }

    private static Wire.ResourceCapacity ToWire(
        WorkerResourceCapacity value) => new(
            value.CpuCores,
            value.LogicalProcessors,
            value.TotalMemoryBytes,
            value.FreeMemoryBytes,
            value.TotalWorkDiskBytes,
            value.FreeWorkDiskBytes,
            value.MaxRvtSlots,
            value.MaxIfcSlots,
            value.MaxDownloadSlots,
            value.MaxUploadSlots);

    private static Wire.WorkerBinding ToWire(AttemptBinding value) => new(
        value.NodeId,
        value.AttemptHandle,
        value.LeaseEpoch,
        value.FencingTokenDigest);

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
                or AttemptState.AWAITING_CLEANUP_ACK =>
                Wire.LocalAttemptPhase.CLEANING,
            _ => throw new InvalidOperationException(
                "The local attempt is not heartbeat-active."),
        };

    private static bool IsHeartbeatState(AttemptState state) => state is
        AttemptState.CLAIMED
        or AttemptState.DOWNLOADING
        or AttemptState.CONVERTING
        or AttemptState.UPLOADING
        or AttemptState.AWAITING_PUBLICATION
        or AttemptState.CLEANUP_ALLOWED
        or AttemptState.CLEANING
        or AttemptState.AWAITING_CLEANUP_ACK;

    private RuntimeOperation EnterOperation()
    {
        lock (stateGate)
        {
            ObjectDisposedException.ThrowIf(disposed, this);
            activeOperations++;
            return new RuntimeOperation(this);
        }
    }

    private void ExitOperation()
    {
        lock (stateGate)
        {
            if (activeOperations <= 0)
            {
                throw new InvalidOperationException(
                    "Runtime operation accounting underflowed.");
            }
            activeOperations--;
            if (disposed && activeOperations == 0)
            {
                operationsCompleted.TrySetResult();
            }
        }
    }

    private void RequireRegisteredLocked()
    {
        if (!registered)
        {
            throw new InvalidOperationException(
                "The node must be registered before this operation.");
        }
    }

    private static string RequireLocalRoot(string value, string parameter)
    {
        if (string.IsNullOrWhiteSpace(value)
            || !Path.IsPathFullyQualified(value)
            || value.StartsWith(@"\\", StringComparison.Ordinal)
            || value.StartsWith("//", StringComparison.Ordinal))
        {
            throw new ArgumentException(
                "Runtime roots must be absolute paths on a local volume.",
                parameter);
        }
        return value;
    }

    private sealed class RuntimeTrustedClock(TimeProvider timeProvider)
        : ITrustedClock
    {
        public DateTimeOffset UtcNow => timeProvider.GetUtcNow();
    }

    private sealed class RuntimeRevisionAnchor : ITrustedAttemptRevisionAnchor
    {
        public long ReadMinimumAcceptedRevision(string attemptHandle) => 0;
    }

    private sealed class RuntimeOperation(BimWorkerNodeRuntime owner)
        : IDisposable
    {
        private BimWorkerNodeRuntime? owner = owner;

        public void Dispose()
        {
            Interlocked.Exchange(ref owner, null)?.ExitOperation();
        }
    }
}
