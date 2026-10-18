using Microsoft.Extensions.Logging;
using Zhuoyu.Bim.WorkerNode.Core;

namespace Zhuoyu.Bim.WorkerNode.WindowsService;

internal sealed record WorkerServiceStatus(
    WorkerNodeCapabilityReport CapabilityReport,
    WorkerClaimCapacity ClaimCapacity,
    bool StartupAdmissible,
    bool ResourceHeadroomAvailable,
    IReadOnlyList<string> FailureCodes);

internal interface IWorkerNodeStatusSource
{
    Task<WorkerServiceStatus> ProbeStartupAsync(
        CancellationToken cancellationToken);

    Task<WorkerServiceStatus> SampleAsync(
        CancellationToken cancellationToken);
}

internal interface IWorkerServiceRuntimeFactory
{
    IWorkerServiceRuntime Create();
}

internal interface IWorkerServiceRuntime : IAsyncDisposable
{
    Task<WorkerRegistrationResult> RegisterAsync(
        WorkerNodeCapabilityReport report,
        CancellationToken cancellationToken);

    Task<IReadOnlyList<WorkerRecoveryResult>> RecoverAsync(
        CancellationToken cancellationToken);

    Task<WorkerHeartbeatResult> HeartbeatAsync(
        WorkerResourceCapacity resources,
        CancellationToken cancellationToken);

    Task<WorkerCycleResult> TryRunOneAsync(
        WorkerClaimCapacity capacity,
        CancellationToken cancellationToken);

    Task DrainAsync(
        WorkerDrainReason reason,
        CancellationToken cancellationToken);
}

internal interface IWorkerServiceDelay
{
    Task DelayAsync(TimeSpan delay, CancellationToken cancellationToken);
}

internal sealed class SystemWorkerServiceDelay : IWorkerServiceDelay
{
    public Task DelayAsync(
        TimeSpan delay,
        CancellationToken cancellationToken) =>
        Task.Delay(delay, TimeProvider.System, cancellationToken);
}

internal sealed class BimWorkerServiceLoop : IAsyncDisposable
{
    private readonly ServiceConfiguration configuration;
    private readonly IWorkerNodeStatusSource statusSource;
    private readonly IWorkerServiceRuntimeFactory runtimeFactory;
    private readonly IWorkerServiceDelay delay;
    private readonly TimeProvider timeProvider;
    private readonly ILogger<BimWorkerServiceLoop> logger;
    private readonly object drainSync = new();
    private readonly CancellationTokenSource lifetimeStop = new();
    private readonly TaskCompletionSource runCompleted = new(
        TaskCreationOptions.RunContinuationsAsynchronously);
    private IWorkerServiceRuntime? runtime;
    private TaskCompletionSource<IWorkerServiceRuntime?>? drainTargetReady;
    private Task? drainTask;
    private Task? requiredStartupDrainTask;
    private Task? disposeTask;
    private bool drainRetryOnReadiness;
    private WorkerDrainReason drainRetryReason;
    private int runStarted;
    private int draining;
    private int disposed;

    public BimWorkerServiceLoop(
        ServiceConfiguration configuration,
        IWorkerNodeStatusSource statusSource,
        IWorkerServiceRuntimeFactory runtimeFactory,
        IWorkerServiceDelay delay,
        TimeProvider timeProvider,
        ILogger<BimWorkerServiceLoop> logger)
    {
        this.configuration = configuration
            ?? throw new ArgumentNullException(nameof(configuration));
        this.statusSource = statusSource
            ?? throw new ArgumentNullException(nameof(statusSource));
        this.runtimeFactory = runtimeFactory
            ?? throw new ArgumentNullException(nameof(runtimeFactory));
        this.delay = delay ?? throw new ArgumentNullException(nameof(delay));
        this.timeProvider = timeProvider
            ?? throw new ArgumentNullException(nameof(timeProvider));
        this.logger = logger ?? throw new ArgumentNullException(nameof(logger));
    }

    public async Task RunAsync(CancellationToken stoppingToken)
    {
        lock (drainSync)
        {
            ObjectDisposedException.ThrowIf(
                Volatile.Read(ref disposed) != 0,
                this);
            if (runStarted != 0)
            {
                throw new InvalidOperationException(
                    "The worker service loop can only be started once.");
            }
            runStarted = 1;
        }
        using var linked = CancellationTokenSource.CreateLinkedTokenSource(
            stoppingToken,
            lifetimeStop.Token);
        try
        {
            await RunCoreAsync(linked.Token).ConfigureAwait(false);
        }
        finally
        {
            CompleteDrainTarget(null);
            runCompleted.TrySetResult();
        }
    }

    private async Task RunCoreAsync(CancellationToken stoppingToken)
    {
        if (!configuration.Enabled)
        {
            throw new WorkerServiceStartupException("WORKER_DISABLED");
        }
        WorkerServiceStatus startup = await statusSource.ProbeStartupAsync(
            stoppingToken).ConfigureAwait(false);
        if (!startup.StartupAdmissible
            || startup.CapabilityReport.Capabilities.Count == 0)
        {
            throw WorkerServiceStartupException.CapabilityRejected(
                startup.FailureCodes);
        }

        IWorkerServiceRuntime session = runtimeFactory.Create();
        bool disposedDuringStartup;
        bool alreadyStarted;
        bool drainRequestedDuringStartup;
        lock (drainSync)
        {
            disposedDuringStartup = Volatile.Read(ref disposed) != 0;
            drainRequestedDuringStartup = !disposedDuringStartup
                && Volatile.Read(ref draining) != 0;
            alreadyStarted = !disposedDuringStartup
                && !drainRequestedDuringStartup
                && runtime is not null;
            if (!disposedDuringStartup
                && !drainRequestedDuringStartup
                && !alreadyStarted)
            {
                runtime = session;
                drainTargetReady = new TaskCompletionSource<IWorkerServiceRuntime?>(
                    TaskCreationOptions.RunContinuationsAsynchronously);
            }
        }
        if (disposedDuringStartup
            || drainRequestedDuringStartup
            || alreadyStarted)
        {
            await session.DisposeAsync().ConfigureAwait(false);
            ObjectDisposedException.ThrowIf(disposedDuringStartup, this);
            if (drainRequestedDuringStartup)
            {
                return;
            }
            throw new InvalidOperationException(
                "The worker service loop can only be started once.");
        }

        WorkerRegistrationResult registration;
        bool registrationAccepted = false;
        try
        {
            registration = await session.RegisterAsync(
                startup.CapabilityReport,
                stoppingToken).ConfigureAwait(false);
            if (registration.Decision != WorkerRegistrationDecision.ACCEPTED
                || registration.NextHeartbeatAt is null)
            {
                throw new WorkerServiceStartupException("REGISTRATION_REJECTED");
            }
            registrationAccepted = true;

            _ = await session.RecoverAsync(stoppingToken).ConfigureAwait(false);
            CompleteDrainTarget(session);
        }
        catch
        {
            if (!registrationAccepted)
            {
                CompleteDrainTarget(null);
                throw;
            }

            CompleteDrainTarget(session);
            await EnsureDrainFlightAsync(
                WorkerDrainReason.HEALTH_CHECK_FAILED).ConfigureAwait(false);
            throw;
        }

        Task? pendingDrain = PendingDrainTask();
        if (pendingDrain is not null)
        {
            await pendingDrain.ConfigureAwait(false);
            return;
        }

        using var loops = CancellationTokenSource.CreateLinkedTokenSource(
            stoppingToken);
        Task heartbeat = HeartbeatLoopAsync(
            session,
            registration.NextHeartbeatAt.Value,
            loops.Token);
        Task claims = ClaimLoopAsync(session, startup, loops.Token);
        try
        {
            Task completed = await Task.WhenAny(claims, heartbeat)
                .ConfigureAwait(false);
            if (completed == heartbeat)
            {
                await loops.CancelAsync().ConfigureAwait(false);
                await IgnoreExpectedCancellationAsync(claims, loops.Token)
                    .ConfigureAwait(false);
                await heartbeat.ConfigureAwait(false);
                if (!stoppingToken.IsCancellationRequested)
                {
                    throw new InvalidOperationException(
                        "The worker heartbeat pump stopped unexpectedly.");
                }
                return;
            }

            await claims.ConfigureAwait(false);
        }
        finally
        {
            await loops.CancelAsync().ConfigureAwait(false);
            await IgnoreExpectedCancellationAsync(heartbeat, loops.Token)
                .ConfigureAwait(false);
        }
    }

    public async Task RequestDrainAsync(
        WorkerDrainReason reason,
        CancellationToken cancellationToken)
    {
        ObjectDisposedException.ThrowIf(
            Volatile.Read(ref disposed) != 0,
            this);
        Task sharedDrain;
        lock (drainSync)
        {
            ObjectDisposedException.ThrowIf(
                Volatile.Read(ref disposed) != 0,
                this);
            sharedDrain = EnsureDrainFlightLocked(reason);
        }

        await sharedDrain.WaitAsync(cancellationToken).ConfigureAwait(false);
    }

    private Task EnsureDrainFlightAsync(WorkerDrainReason reason)
    {
        lock (drainSync)
        {
            return EnsureDrainFlightLocked(reason);
        }
    }

    private Task EnsureDrainFlightLocked(WorkerDrainReason reason)
    {
        if (drainTask is null)
        {
            drainRetryOnReadiness = false;
            drainTask = RunDrainFlightAsync(reason);
        }
        Volatile.Write(ref draining, 1);
        return drainTask;
    }

    private void CompleteDrainTarget(IWorkerServiceRuntime? session)
    {
        lock (drainSync)
        {
            drainTargetReady?.TrySetResult(session);
            if (session is null)
            {
                drainRetryOnReadiness = false;
                return;
            }
            if (Volatile.Read(ref draining) != 0
                && drainRetryOnReadiness
                && drainTask is null)
            {
                drainRetryOnReadiness = false;
                drainTask = RunDrainFlightAsync(drainRetryReason);
                requiredStartupDrainTask = drainTask;
            }
        }
    }

    private Task? PendingDrainTask()
    {
        lock (drainSync)
        {
            return Volatile.Read(ref draining) != 0
                ? drainTask ?? requiredStartupDrainTask
                : null;
        }
    }

    private async Task RunDrainFlightAsync(WorkerDrainReason reason)
    {
        // Force the async operation to start after drainTask has been published
        // under drainSync, even when a test double completes synchronously.
        await Task.Yield();
        Task<IWorkerServiceRuntime?>? readiness = null;
        bool targetResolved = false;
        try
        {
            using var timeout = new CancellationTokenSource(
                configuration.GracefulDrainTimeout);
            lock (drainSync)
            {
                if (runtime is null)
                {
                    return;
                }
                readiness = drainTargetReady?.Task
                    ?? throw new InvalidOperationException(
                        "The worker runtime has no startup readiness fence.");
            }
            IWorkerServiceRuntime? session = await readiness.WaitAsync(
                timeout.Token).ConfigureAwait(false);
            targetResolved = true;
            if (session is not null)
            {
                await session.DrainAsync(reason, timeout.Token)
                    .ConfigureAwait(false);
            }
        }
        catch
        {
            lock (drainSync)
            {
                drainTask = null;
                if (!targetResolved
                    && readiness is not null
                    && Volatile.Read(ref draining) != 0)
                {
                    if (readiness.IsCompletedSuccessfully)
                    {
                        if (readiness.Result is not null)
                        {
                            drainTask = RunDrainFlightAsync(reason);
                            requiredStartupDrainTask = drainTask;
                        }
                    }
                    else
                    {
                        drainRetryOnReadiness = true;
                        drainRetryReason = reason;
                    }
                }
            }
            throw;
        }
    }

    public ValueTask DisposeAsync()
    {
        Task sharedDispose;
        lock (drainSync)
        {
            if (disposeTask is null)
            {
                Volatile.Write(ref disposed, 1);
                Volatile.Write(ref draining, 1);
                Task? activeRun = runStarted == 0
                    ? null
                    : runCompleted.Task;
                disposeTask = RunDisposeAsync(drainTask, activeRun);
            }
            sharedDispose = disposeTask;
        }
        return new ValueTask(sharedDispose);
    }

    private async Task RunDisposeAsync(
        Task? pendingDrain,
        Task? activeRun)
    {
        // Publish disposeTask before a synchronous runtime disposal can finish.
        await Task.Yield();
        try
        {
            await lifetimeStop.CancelAsync().ConfigureAwait(false);
            if (pendingDrain is not null)
            {
                try
                {
                    await pendingDrain.ConfigureAwait(false);
                }
                catch (Exception error) when (IsSafeOperationalFailure(error)
                    || error is OperationCanceledException
                    || error is InvalidOperationException)
                {
                    logger.LogWarning(
                        "Worker drain did not complete before runtime disposal ({FailureType}).",
                        error.GetType().Name);
                }
            }
        }
        finally
        {
            if (activeRun is not null)
            {
                await activeRun.ConfigureAwait(false);
            }
            IWorkerServiceRuntime? session = Interlocked.Exchange(
                ref runtime,
                null);
            if (session is not null)
            {
                await session.DisposeAsync().ConfigureAwait(false);
            }
            lifetimeStop.Dispose();
        }
    }

    private async Task ClaimLoopAsync(
        IWorkerServiceRuntime session,
        WorkerServiceStatus initial,
        CancellationToken cancellationToken)
    {
        WorkerServiceStatus status = initial;
        TimeSpan backoff = configuration.FailureBackoffMinimum;
        while (!cancellationToken.IsCancellationRequested
            && Volatile.Read(ref draining) == 0)
        {
            if (!status.ResourceHeadroomAvailable)
            {
                await RequestDrainAsync(
                    WorkerDrainReason.LOW_MEMORY,
                    cancellationToken).ConfigureAwait(false);
                return;
            }

            try
            {
                WorkerCycleResult result = await session.TryRunOneAsync(
                    status.ClaimCapacity,
                    cancellationToken).ConfigureAwait(false);
                backoff = configuration.FailureBackoffMinimum;
                if (result.Disposition == WorkerCycleDisposition.DRAINED
                    || result.DrainAfterAttempt)
                {
                    await RequestDrainAsync(
                        WorkerDrainReason.OPERATOR_REQUEST,
                        cancellationToken).ConfigureAwait(false);
                    return;
                }

                if (result.Disposition == WorkerCycleDisposition.NO_WORK)
                {
                    await DelayUntilOrFallbackAsync(
                        result.RetryAfter,
                        configuration.EmptyClaimDelay,
                        cancellationToken).ConfigureAwait(false);
                }
                status = await statusSource.SampleAsync(cancellationToken)
                    .ConfigureAwait(false);
            }
            catch (OperationCanceledException)
                when (cancellationToken.IsCancellationRequested)
            {
                return;
            }
            catch (Exception error) when (IsSafeOperationalFailure(error)
                && Volatile.Read(ref draining) == 0)
            {
                if (TryGetSafeFailureCode(error) is string safeFailureCode)
                {
                    logger.LogWarning(
                        "Worker cycle failed safely ({FailureType}, {FailureCode}); retrying after bounded backoff.",
                        error.GetType().Name,
                        safeFailureCode);
                }
                else
                {
                    logger.LogWarning(
                        "Worker cycle failed safely ({FailureType}); retrying after bounded backoff.",
                        error.GetType().Name);
                }
                await delay.DelayAsync(backoff, cancellationToken)
                    .ConfigureAwait(false);
                backoff = TimeSpan.FromTicks(Math.Min(
                    configuration.FailureBackoffMaximum.Ticks,
                    checked(backoff.Ticks * 2)));
                status = await statusSource.SampleAsync(cancellationToken)
                    .ConfigureAwait(false);
            }
        }
    }

    private static string? TryGetSafeFailureCode(Exception error)
    {
        if (error.Data["BimWorkerSafeFailureCode"] is not string candidate
            || candidate.Length is < 1 or > 64)
        {
            return null;
        }
        foreach (char value in candidate)
        {
            if (value != '_'
                && (value < 'A' || value > 'Z')
                && (value < '0' || value > '9'))
            {
                return null;
            }
        }
        return candidate;
    }

    private async Task HeartbeatLoopAsync(
        IWorkerServiceRuntime session,
        DateTimeOffset nextHeartbeatAt,
        CancellationToken cancellationToken)
    {
        // Always detach the heartbeat pump from startup, even when a test or a
        // custom delay implementation completes synchronously. This also makes
        // the production ordering explicit: recovery finishes before either
        // pump can make its first server call.
        await Task.Yield();
        TimeSpan backoff = configuration.FailureBackoffMinimum;
        DateTimeOffset due = nextHeartbeatAt;
        while (!cancellationToken.IsCancellationRequested)
        {
            // A custom delay/status/runtime can all complete synchronously. Yield
            // once per turn so that a completed claim/drain flight can resume and
            // cancel this pump instead of being starved by a tight heartbeat loop.
            await Task.Yield();
            await DelayUntilOrFallbackAsync(
                due,
                configuration.FailureBackoffMinimum,
                cancellationToken).ConfigureAwait(false);
            try
            {
                WorkerServiceStatus status = await statusSource.SampleAsync(
                    cancellationToken).ConfigureAwait(false);
                if (!status.ResourceHeadroomAvailable
                    && Volatile.Read(ref draining) == 0)
                {
                    await RequestDrainAsync(
                        WorkerDrainReason.LOW_MEMORY,
                        cancellationToken).ConfigureAwait(false);
                }

                WorkerHeartbeatResult result = await session.HeartbeatAsync(
                    status.CapabilityReport.Resources,
                    cancellationToken).ConfigureAwait(false);
                due = result.NextHeartbeatAt;
                backoff = configuration.FailureBackoffMinimum;
                if (result.Directive != WorkerHeartbeatDirective.CONTINUE)
                {
                    await RequestDrainAsync(
                        DrainReasonFor(result.Directive),
                        cancellationToken).ConfigureAwait(false);
                }
            }
            catch (OperationCanceledException)
                when (cancellationToken.IsCancellationRequested)
            {
                return;
            }
            catch (Exception error) when (IsSafeOperationalFailure(error)
                && Volatile.Read(ref draining) == 0)
            {
                logger.LogWarning(
                    "Worker heartbeat failed safely ({FailureType}); retrying after bounded backoff.",
                    error.GetType().Name);
                await delay.DelayAsync(backoff, cancellationToken)
                    .ConfigureAwait(false);
                due = timeProvider.GetUtcNow();
                backoff = TimeSpan.FromTicks(Math.Min(
                    configuration.FailureBackoffMaximum.Ticks,
                    checked(backoff.Ticks * 2)));
            }
        }
    }

    private Task DelayUntilOrFallbackAsync(
        DateTimeOffset? due,
        TimeSpan fallback,
        CancellationToken cancellationToken)
    {
        TimeSpan duration = due is null
            ? fallback
            : due.Value - timeProvider.GetUtcNow();
        if (duration <= TimeSpan.Zero) duration = TimeSpan.FromMilliseconds(1);
        return delay.DelayAsync(duration, cancellationToken);
    }

    private static bool IsSafeOperationalFailure(Exception error) => error is
        IOException
        or TimeoutException
        or BimWorkerTrustedClientException
        or InvalidDataException;

    private static WorkerDrainReason DrainReasonFor(
        WorkerHeartbeatDirective directive) => directive switch
        {
            WorkerHeartbeatDirective.DRAIN =>
                WorkerDrainReason.OPERATOR_REQUEST,
            WorkerHeartbeatDirective.ROTATE_CERTIFICATE =>
                WorkerDrainReason.CERTIFICATE_ROTATION,
            WorkerHeartbeatDirective.UPGRADE_AGENT =>
                WorkerDrainReason.SOFTWARE_UPDATE,
            _ => throw new InvalidDataException(
                "The platform returned an unsupported heartbeat directive."),
        };

    private static async Task IgnoreExpectedCancellationAsync(
        Task task,
        CancellationToken cancellationToken)
    {
        try
        {
            await task.ConfigureAwait(false);
        }
        catch (OperationCanceledException)
            when (cancellationToken.IsCancellationRequested)
        {
        }
    }
}

internal sealed class WorkerServiceStartupException(string code) : Exception(
    "The Windows BIM worker failed closed during startup (" + code + ").")
{
    public string Code { get; } = code;

    public static WorkerServiceStartupException CapabilityRejected(
        IReadOnlyList<string> failureCodes)
    {
        foreach (string candidate in failureCodes)
        {
            if (IsSafeCode(candidate))
            {
                return new WorkerServiceStartupException(candidate);
            }
        }

        return new WorkerServiceStartupException("CAPABILITY_PROBE_REJECTED");
    }

    private static bool IsSafeCode(string candidate)
    {
        if (candidate.Length is < 1 or > 64)
        {
            return false;
        }

        foreach (char value in candidate)
        {
            if (value != '_'
                && (value < 'A' || value > 'Z')
                && (value < '0' || value > '9'))
            {
                return false;
            }
        }

        return true;
    }
}
