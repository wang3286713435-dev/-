using Microsoft.Extensions.Logging;
using Microsoft.Extensions.Logging.Abstractions;
using Xunit;
using Zhuoyu.Bim.WorkerNode.Core;
using Zhuoyu.Bim.WorkerNode.WindowsService;

namespace Zhuoyu.Bim.WorkerNode.WindowsService.Tests;

public sealed class BimWorkerServiceLoopTests
{
    [Fact]
    public async Task ClaimFailureLogsOnlyItsValidatedSafeStageCode()
    {
        var events = new List<string>();
        using var stopping = new CancellationTokenSource();
        int calls = 0;
        var failure = new InvalidDataException(
            "secret-token-bucket-object-key");
        failure.Data["BimWorkerSafeFailureCode"] = "IFC_HOST_IMPORT_FAILED";
        var runtime = new RecordingRuntime(events)
        {
            ClaimAsync = _ =>
            {
                if (Interlocked.Increment(ref calls) == 1)
                {
                    return Task.FromException<WorkerCycleResult>(failure);
                }
                stopping.Cancel();
                return Task.FromResult(NoWork());
            },
        };
        var logger = new RecordingLogger<BimWorkerServiceLoop>();
        var loop = new BimWorkerServiceLoop(
            TestConfiguration(),
            new RecordingStatusSource(events),
            new RecordingRuntimeFactory(events, runtime),
            new ImmediateDelay(),
            TimeProvider.System,
            logger);

        await loop.RunAsync(stopping.Token);

        string rendered = string.Join('\n', logger.Messages);
        Assert.Contains("InvalidDataException", rendered, StringComparison.Ordinal);
        Assert.Contains("IFC_HOST_IMPORT_FAILED", rendered, StringComparison.Ordinal);
        Assert.DoesNotContain("secret-token", rendered, StringComparison.Ordinal);
        Assert.DoesNotContain("bucket-object-key", rendered, StringComparison.Ordinal);
        Assert.Empty(logger.Exceptions);
    }

    [Fact]
    public async Task DisabledWorkerFailsClosedBeforeCapabilityProbe()
    {
        var events = new List<string>();
        var loop = new BimWorkerServiceLoop(
            TestConfiguration() with { Enabled = false },
            new RecordingStatusSource(events),
            new RecordingRuntimeFactory(events, new RecordingRuntime(events)),
            new ImmediateDelay(),
            TimeProvider.System,
            NullLogger<BimWorkerServiceLoop>.Instance);

        WorkerServiceStartupException error = await Assert.ThrowsAsync<
            WorkerServiceStartupException>(() =>
            loop.RunAsync(CancellationToken.None));

        Assert.Equal("WORKER_DISABLED", error.Code);
        Assert.Empty(events);
    }

    [Fact]
    public async Task CapabilityRejectionUsesTheFirstValidatedLocalFailureCode()
    {
        WorkerServiceStatus rejected = ReadyStatus() with
        {
            StartupAdmissible = false,
            FailureCodes = ["IFC_HELPER_UNTRUSTED"],
        };
        var loop = new BimWorkerServiceLoop(
            TestConfiguration(),
            new FixedStatusSource(rejected),
            new RecordingRuntimeFactory([], new RecordingRuntime([])),
            new ImmediateDelay(),
            TimeProvider.System,
            NullLogger<BimWorkerServiceLoop>.Instance);

        WorkerServiceStartupException error = await Assert.ThrowsAsync<
            WorkerServiceStartupException>(() =>
            loop.RunAsync(CancellationToken.None));

        Assert.Equal("IFC_HELPER_UNTRUSTED", error.Code);
    }

    [Fact]
    public async Task StartsInProbeRegisterRecoverClaimOrder()
    {
        var events = new List<string>();
        using var stopping = new CancellationTokenSource();
        var runtime = new RecordingRuntime(events)
        {
            OnClaim = () => stopping.Cancel(),
        };
        var loop = new BimWorkerServiceLoop(
            TestConfiguration(),
            new RecordingStatusSource(events),
            new RecordingRuntimeFactory(events, runtime),
            new ImmediateDelay(),
            TimeProvider.System,
            NullLogger<BimWorkerServiceLoop>.Instance);

        await loop.RunAsync(stopping.Token);

        Assert.Equal(
            ["probe", "create-runtime", "register", "recover", "claim"],
            events.Take(5));
    }

    [Fact]
    public async Task HeartbeatContinuesWhileTheSingleClaimFlightIsRunning()
    {
        var events = new List<string>();
        using var stopping = new CancellationTokenSource(TimeSpan.FromSeconds(5));
        var heartbeatSeen = new TaskCompletionSource(
            TaskCreationOptions.RunContinuationsAsynchronously);
        var runtime = new RecordingRuntime(events)
        {
            OnHeartbeat = () => heartbeatSeen.TrySetResult(),
            ClaimAsync = async cancellationToken =>
            {
                await heartbeatSeen.Task.WaitAsync(cancellationToken);
                stopping.Cancel();
                return NoWork();
            },
        };
        var loop = new BimWorkerServiceLoop(
            TestConfiguration(),
            new RecordingStatusSource(events),
            new RecordingRuntimeFactory(events, runtime),
            new ImmediateDelay(),
            TimeProvider.System,
            NullLogger<BimWorkerServiceLoop>.Instance);

        await loop.RunAsync(stopping.Token);

        Assert.True(runtime.HeartbeatCalls > 0);
        Assert.Equal(1, runtime.MaximumConcurrentClaims);
    }

    [Fact]
    public async Task LowResourcesDrainWithoutClaimingWork()
    {
        var events = new List<string>();
        WorkerServiceStatus low = ReadyStatus() with
        {
            ResourceHeadroomAvailable = false,
        };
        var runtime = new RecordingRuntime(events);
        var loop = new BimWorkerServiceLoop(
            TestConfiguration(),
            new FixedStatusSource(low),
            new RecordingRuntimeFactory(events, runtime),
            new ImmediateDelay(),
            TimeProvider.System,
            NullLogger<BimWorkerServiceLoop>.Instance);

        await loop.RunAsync(CancellationToken.None);

        Assert.Equal(0, runtime.ClaimCalls);
        Assert.Equal(1, runtime.DrainCalls);
    }

    [Theory]
    [InlineData(WorkerCycleDisposition.DRAINED, false)]
    [InlineData(WorkerCycleDisposition.COMPLETED, true)]
    public async Task ClaimDrainDecisionRequiresAPlatformDrainAcknowledgement(
        WorkerCycleDisposition disposition,
        bool drainAfterAttempt)
    {
        var events = new List<string>();
        var runtime = new RecordingRuntime(events)
        {
            ClaimAsync = _ => Task.FromResult(new WorkerCycleResult(
                disposition,
                null,
                null,
                null,
                drainAfterAttempt)),
        };
        var loop = new BimWorkerServiceLoop(
            TestConfiguration(),
            new RecordingStatusSource(events),
            new RecordingRuntimeFactory(events, runtime),
            new CancellationAwareImmediateDelay(),
            TimeProvider.System,
            NullLogger<BimWorkerServiceLoop>.Instance);

        await loop.RunAsync(CancellationToken.None);

        Assert.Equal(1, runtime.DrainCalls);
        Assert.Equal(WorkerDrainReason.OPERATOR_REQUEST, runtime.LastDrainReason);
        Assert.Equal(1, runtime.ClaimCalls);
    }

    [Fact]
    public async Task HeartbeatDrainDirectiveRequiresAPlatformDrainAcknowledgement()
    {
        var events = new List<string>();
        var directiveIssued = new TaskCompletionSource(
            TaskCreationOptions.RunContinuationsAsynchronously);
        var runtime = new RecordingRuntime(events)
        {
            HeartbeatOperation = _ =>
            {
                directiveIssued.TrySetResult();
                return Task.FromResult(Heartbeat(
                    WorkerHeartbeatDirective.DRAIN));
            },
            ClaimAsync = async cancellationToken =>
            {
                await directiveIssued.Task.WaitAsync(cancellationToken);
                return NoWork();
            },
        };
        var loop = new BimWorkerServiceLoop(
            TestConfiguration(),
            new RecordingStatusSource(events),
            new RecordingRuntimeFactory(events, runtime),
            new CancellationAwareImmediateDelay(),
            TimeProvider.System,
            NullLogger<BimWorkerServiceLoop>.Instance);

        await loop.RunAsync(CancellationToken.None);

        Assert.Equal(1, runtime.DrainCalls);
        Assert.Equal(WorkerDrainReason.OPERATOR_REQUEST, runtime.LastDrainReason);
    }

    [Fact]
    public async Task HeartbeatLowResourceDrainFailureIsFatal()
    {
        var events = new List<string>();
        WorkerServiceStatus low = ReadyStatus() with
        {
            ResourceHeadroomAvailable = false,
        };
        var drainStarted = new TaskCompletionSource(
            TaskCreationOptions.RunContinuationsAsynchronously);
        var claimStarted = new TaskCompletionSource(
            TaskCreationOptions.RunContinuationsAsynchronously);
        var runtime = new RecordingRuntime(events)
        {
            ClaimAsync = async cancellationToken =>
            {
                claimStarted.TrySetResult();
                await drainStarted.Task.WaitAsync(cancellationToken);
                return NoWork();
            },
            DrainOperation = _ =>
            {
                drainStarted.TrySetResult();
                throw new IOException("drain acknowledgement failed");
            },
        };
        var loop = new BimWorkerServiceLoop(
            TestConfiguration(),
            new AfterSignalStatusSource(claimStarted, ReadyStatus(), low),
            new RecordingRuntimeFactory(events, runtime),
            new CancellationAwareImmediateDelay(),
            TimeProvider.System,
            NullLogger<BimWorkerServiceLoop>.Instance);

        await Assert.ThrowsAsync<IOException>(() =>
            loop.RunAsync(CancellationToken.None));

        Assert.Equal(1, runtime.DrainCalls);
        Assert.Equal(1, runtime.ClaimCalls);
    }

    [Fact]
    public async Task FatalHeartbeatFailureImmediatelyCancelsTheClaimPump()
    {
        var events = new List<string>();
        var claimStarted = new TaskCompletionSource(
            TaskCreationOptions.RunContinuationsAsynchronously);
        var claimCanceled = new TaskCompletionSource(
            TaskCreationOptions.RunContinuationsAsynchronously);
        var runtime = new RecordingRuntime(events)
        {
            HeartbeatOperation = async cancellationToken =>
            {
                await claimStarted.Task.WaitAsync(cancellationToken);
                throw new ApplicationException("fatal heartbeat failure");
            },
            ClaimAsync = async cancellationToken =>
            {
                claimStarted.TrySetResult();
                try
                {
                    await Task.Delay(Timeout.InfiniteTimeSpan, cancellationToken);
                }
                catch (OperationCanceledException)
                    when (cancellationToken.IsCancellationRequested)
                {
                    claimCanceled.TrySetResult();
                    throw;
                }
                return NoWork();
            },
        };
        var loop = new BimWorkerServiceLoop(
            TestConfiguration(),
            new RecordingStatusSource(events),
            new RecordingRuntimeFactory(events, runtime),
            new CancellationAwareImmediateDelay(),
            TimeProvider.System,
            NullLogger<BimWorkerServiceLoop>.Instance);

        await Assert.ThrowsAsync<ApplicationException>(() =>
            loop.RunAsync(CancellationToken.None));

        await claimCanceled.Task.WaitAsync(TimeSpan.FromSeconds(2));
        Assert.Equal(1, runtime.ClaimCalls);
    }

    [Fact]
    public async Task LowMemoryAndServiceStopAwaitTheSameDrainFlight()
    {
        var events = new List<string>();
        WorkerServiceStatus low = ReadyStatus() with
        {
            ResourceHeadroomAvailable = false,
        };
        var drainStarted = new TaskCompletionSource(
            TaskCreationOptions.RunContinuationsAsynchronously);
        var releaseDrain = new TaskCompletionSource(
            TaskCreationOptions.RunContinuationsAsynchronously);
        var runtime = new RecordingRuntime(events)
        {
            DrainOperation = async cancellationToken =>
            {
                drainStarted.TrySetResult();
                await releaseDrain.Task.WaitAsync(cancellationToken);
            },
        };
        var loop = new BimWorkerServiceLoop(
            TestConfiguration(),
            new FixedStatusSource(low),
            new RecordingRuntimeFactory(events, runtime),
            new ImmediateDelay(),
            TimeProvider.System,
            NullLogger<BimWorkerServiceLoop>.Instance);

        Task lowMemoryDrain = loop.RunAsync(CancellationToken.None);
        await drainStarted.Task.WaitAsync(TimeSpan.FromSeconds(2));
        Task stopDrain = loop.RequestDrainAsync(
            WorkerDrainReason.OPERATOR_REQUEST,
            CancellationToken.None);

        Assert.False(stopDrain.IsCompleted);
        Assert.Equal(1, runtime.DrainCalls);

        releaseDrain.TrySetResult();
        await Task.WhenAll(lowMemoryDrain, stopDrain)
            .WaitAsync(TimeSpan.FromSeconds(2));
    }

    [Fact]
    public async Task FailedDrainCanBeRetriedByTheNextCaller()
    {
        var events = new List<string>();
        using var stopping = new CancellationTokenSource();
        int attempts = 0;
        var runtime = new RecordingRuntime(events)
        {
            OnClaim = stopping.Cancel,
            DrainOperation = _ =>
            {
                if (Interlocked.Increment(ref attempts) == 1)
                {
                    throw new IOException("temporary drain failure");
                }
                return Task.CompletedTask;
            },
        };
        var loop = new BimWorkerServiceLoop(
            TestConfiguration(),
            new RecordingStatusSource(events),
            new RecordingRuntimeFactory(events, runtime),
            new ImmediateDelay(),
            TimeProvider.System,
            NullLogger<BimWorkerServiceLoop>.Instance);
        await loop.RunAsync(stopping.Token);

        await Assert.ThrowsAsync<IOException>(() => loop.RequestDrainAsync(
            WorkerDrainReason.LOW_MEMORY,
            CancellationToken.None));
        await loop.RequestDrainAsync(
            WorkerDrainReason.OPERATOR_REQUEST,
            CancellationToken.None);

        Assert.Equal(2, runtime.DrainCalls);
    }

    [Fact]
    public async Task FailedDrainKeepsClaimingStoppedWhileAcknowledgementCanRetry()
    {
        var events = new List<string>();
        using var stopping = new CancellationTokenSource(TimeSpan.FromSeconds(5));
        var delay = new GateDelay();
        int claimAttempts = 0;
        int drainAttempts = 0;
        var runtime = new RecordingRuntime(events)
        {
            OnClaim = () =>
            {
                if (Interlocked.Increment(ref claimAttempts) > 1)
                {
                    stopping.Cancel();
                }
            },
            DrainOperation = _ =>
            {
                if (Interlocked.Increment(ref drainAttempts) == 1)
                {
                    throw new IOException("temporary drain failure");
                }
                return Task.CompletedTask;
            },
        };
        var loop = new BimWorkerServiceLoop(
            TestConfiguration(),
            new RecordingStatusSource(events),
            new RecordingRuntimeFactory(events, runtime),
            delay,
            TimeProvider.System,
            NullLogger<BimWorkerServiceLoop>.Instance);
        Task running = loop.RunAsync(stopping.Token);
        await delay.Entered.Task.WaitAsync(TimeSpan.FromSeconds(2));

        await Assert.ThrowsAsync<IOException>(() => loop.RequestDrainAsync(
            WorkerDrainReason.OPERATOR_REQUEST,
            CancellationToken.None));
        delay.Release.TrySetResult();

        await running.WaitAsync(TimeSpan.FromSeconds(2));
        Assert.Equal(1, runtime.ClaimCalls);

        await loop.RequestDrainAsync(
            WorkerDrainReason.OPERATOR_REQUEST,
            CancellationToken.None);
        Assert.Equal(2, runtime.DrainCalls);
    }

    [Fact]
    public async Task CancellingOneWaiterDoesNotCancelTheSharedDrain()
    {
        var events = new List<string>();
        using var stopping = new CancellationTokenSource();
        var drainStarted = new TaskCompletionSource(
            TaskCreationOptions.RunContinuationsAsynchronously);
        var releaseDrain = new TaskCompletionSource(
            TaskCreationOptions.RunContinuationsAsynchronously);
        var runtime = new RecordingRuntime(events)
        {
            OnClaim = stopping.Cancel,
            DrainOperation = async cancellationToken =>
            {
                drainStarted.TrySetResult();
                await releaseDrain.Task.WaitAsync(cancellationToken);
            },
        };
        var loop = new BimWorkerServiceLoop(
            TestConfiguration(),
            new RecordingStatusSource(events),
            new RecordingRuntimeFactory(events, runtime),
            new ImmediateDelay(),
            TimeProvider.System,
            NullLogger<BimWorkerServiceLoop>.Instance);
        await loop.RunAsync(stopping.Token);
        using var waiter = new CancellationTokenSource();

        Task cancelledWait = loop.RequestDrainAsync(
            WorkerDrainReason.LOW_MEMORY,
            waiter.Token);
        await drainStarted.Task.WaitAsync(TimeSpan.FromSeconds(2));
        Task serviceStopWait = loop.RequestDrainAsync(
            WorkerDrainReason.OPERATOR_REQUEST,
            CancellationToken.None);
        waiter.Cancel();

        await Assert.ThrowsAnyAsync<OperationCanceledException>(
            () => cancelledWait);
        Assert.False(serviceStopWait.IsCompleted);
        Assert.Equal(1, runtime.DrainCalls);
        Assert.True(runtime.LastDrainCancellationToken.CanBeCanceled);
        Assert.False(runtime.LastDrainCancellationToken.IsCancellationRequested);

        releaseDrain.TrySetResult();
        await serviceStopWait;
        Assert.Equal(1, runtime.DrainCalls);
    }

    [Fact]
    public async Task ConcurrentDisposeCallsAwaitTheSameDrainAndDisposeOnce()
    {
        var events = new List<string>();
        using var stopping = new CancellationTokenSource();
        var drainStarted = new TaskCompletionSource(
            TaskCreationOptions.RunContinuationsAsynchronously);
        var releaseDrain = new TaskCompletionSource(
            TaskCreationOptions.RunContinuationsAsynchronously);
        var runtime = new RecordingRuntime(events)
        {
            OnClaim = stopping.Cancel,
            DrainOperation = async cancellationToken =>
            {
                drainStarted.TrySetResult();
                await releaseDrain.Task.WaitAsync(cancellationToken);
            },
        };
        var loop = new BimWorkerServiceLoop(
            TestConfiguration(),
            new RecordingStatusSource(events),
            new RecordingRuntimeFactory(events, runtime),
            new ImmediateDelay(),
            TimeProvider.System,
            NullLogger<BimWorkerServiceLoop>.Instance);
        await loop.RunAsync(stopping.Token);
        Task drain = loop.RequestDrainAsync(
            WorkerDrainReason.OPERATOR_REQUEST,
            CancellationToken.None);
        await drainStarted.Task.WaitAsync(TimeSpan.FromSeconds(2));

        Task firstDispose = loop.DisposeAsync().AsTask();
        Task secondDispose = loop.DisposeAsync().AsTask();

        Assert.False(firstDispose.IsCompleted);
        Assert.False(secondDispose.IsCompleted);
        Assert.Equal(0, runtime.DisposeCalls);

        releaseDrain.TrySetResult();
        await Task.WhenAll(drain, firstDispose, secondDispose);
        Task repeatedDispose = loop.DisposeAsync().AsTask();
        Assert.Same(firstDispose, repeatedDispose);
        await repeatedDispose;
        Assert.Equal(1, runtime.DisposeCalls);
    }

    [Fact]
    public async Task DisposeSharesFailureAndStillDisposesRuntimeExactlyOnce()
    {
        var events = new List<string>();
        using var stopping = new CancellationTokenSource();
        var drainStarted = new TaskCompletionSource(
            TaskCreationOptions.RunContinuationsAsynchronously);
        var releaseFailure = new TaskCompletionSource(
            TaskCreationOptions.RunContinuationsAsynchronously);
        var runtime = new RecordingRuntime(events)
        {
            OnClaim = stopping.Cancel,
            DrainOperation = async cancellationToken =>
            {
                drainStarted.TrySetResult();
                await releaseFailure.Task.WaitAsync(cancellationToken);
                throw new ApplicationException("unexpected drain failure");
            },
        };
        var loop = new BimWorkerServiceLoop(
            TestConfiguration(),
            new RecordingStatusSource(events),
            new RecordingRuntimeFactory(events, runtime),
            new ImmediateDelay(),
            TimeProvider.System,
            NullLogger<BimWorkerServiceLoop>.Instance);
        await loop.RunAsync(stopping.Token);
        Task drain = loop.RequestDrainAsync(
            WorkerDrainReason.OPERATOR_REQUEST,
            CancellationToken.None);
        await drainStarted.Task.WaitAsync(TimeSpan.FromSeconds(2));

        Task firstDispose = loop.DisposeAsync().AsTask();
        Task secondDispose = loop.DisposeAsync().AsTask();
        Assert.Same(firstDispose, secondDispose);
        releaseFailure.TrySetResult();

        await Assert.ThrowsAsync<ApplicationException>(() => drain);
        await Assert.ThrowsAsync<ApplicationException>(() => firstDispose);
        await Assert.ThrowsAsync<ApplicationException>(() => secondDispose);
        Task repeatedDispose = loop.DisposeAsync().AsTask();
        Assert.Same(firstDispose, repeatedDispose);
        await Assert.ThrowsAsync<ApplicationException>(() => repeatedDispose);
        Assert.Equal(1, runtime.DisposeCalls);
    }

    [Fact]
    public async Task DisposeDuringStartupProbeCannotLeakALateRuntime()
    {
        var events = new List<string>();
        using var stopping = new CancellationTokenSource();
        var probeStarted = new TaskCompletionSource(
            TaskCreationOptions.RunContinuationsAsynchronously);
        var releaseProbe = new TaskCompletionSource<WorkerServiceStatus>(
            TaskCreationOptions.RunContinuationsAsynchronously);
        var runtime = new RecordingRuntime(events)
        {
            OnClaim = stopping.Cancel,
        };
        var loop = new BimWorkerServiceLoop(
            TestConfiguration(),
            new DelayedStartupStatusSource(probeStarted, releaseProbe),
            new RecordingRuntimeFactory(events, runtime),
            new ImmediateDelay(),
            TimeProvider.System,
            NullLogger<BimWorkerServiceLoop>.Instance);
        Task running = loop.RunAsync(stopping.Token);
        await probeStarted.Task.WaitAsync(TimeSpan.FromSeconds(2));

        await loop.DisposeAsync();
        releaseProbe.TrySetResult(ReadyStatus());

        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => running);
        Assert.Equal(0, runtime.DisposeCalls);
        Assert.DoesNotContain("register", events);
    }

    [Fact]
    public async Task DrainDuringStartupProbeRejectsTheLateRuntime()
    {
        var events = new List<string>();
        var probeStarted = new TaskCompletionSource(
            TaskCreationOptions.RunContinuationsAsynchronously);
        var releaseProbe = new TaskCompletionSource<WorkerServiceStatus>(
            TaskCreationOptions.RunContinuationsAsynchronously);
        var runtime = new RecordingRuntime(events);
        var loop = new BimWorkerServiceLoop(
            TestConfiguration(),
            new DelayedStartupStatusSource(probeStarted, releaseProbe),
            new RecordingRuntimeFactory(events, runtime),
            new ImmediateDelay(),
            TimeProvider.System,
            NullLogger<BimWorkerServiceLoop>.Instance);
        Task running = loop.RunAsync(CancellationToken.None);
        await probeStarted.Task.WaitAsync(TimeSpan.FromSeconds(2));

        await loop.RequestDrainAsync(
            WorkerDrainReason.OPERATOR_REQUEST,
            CancellationToken.None);
        releaseProbe.TrySetResult(ReadyStatus());

        await running.WaitAsync(TimeSpan.FromSeconds(2));
        Assert.Equal(0, runtime.DrainCalls);
        Assert.Equal(1, runtime.DisposeCalls);
        Assert.DoesNotContain("register", events);
        Assert.DoesNotContain("recover", events);

        await loop.DisposeAsync();
        Assert.Equal(1, runtime.DisposeCalls);
    }

    [Fact]
    public async Task DrainDuringRegistrationWaitsForRecoveryAndSkipsClaims()
    {
        var events = new List<string>();
        var registerStarted = new TaskCompletionSource(
            TaskCreationOptions.RunContinuationsAsynchronously);
        var releaseRegistration = new TaskCompletionSource(
            TaskCreationOptions.RunContinuationsAsynchronously);
        var runtime = new RecordingRuntime(events)
        {
            RegisterOperation = async cancellationToken =>
            {
                registerStarted.TrySetResult();
                await releaseRegistration.Task.WaitAsync(cancellationToken);
                return AcceptedRegistration();
            },
        };
        var loop = new BimWorkerServiceLoop(
            TestConfiguration(),
            new RecordingStatusSource(events),
            new RecordingRuntimeFactory(events, runtime),
            new ImmediateDelay(),
            TimeProvider.System,
            NullLogger<BimWorkerServiceLoop>.Instance);
        Task running = loop.RunAsync(CancellationToken.None);
        await registerStarted.Task.WaitAsync(TimeSpan.FromSeconds(2));

        Task drain = loop.RequestDrainAsync(
            WorkerDrainReason.OPERATOR_REQUEST,
            CancellationToken.None);

        Assert.False(drain.IsCompleted);
        Assert.Equal(0, runtime.DrainCalls);
        Assert.DoesNotContain("recover", events);
        releaseRegistration.TrySetResult();
        await Task.WhenAll(drain, running).WaitAsync(TimeSpan.FromSeconds(2));
        Assert.Equal(1, runtime.DrainCalls);
        Assert.Contains("recover", events);
        Assert.DoesNotContain("claim", events);
    }

    [Fact]
    public async Task DrainDuringRecoveryWaitsAndSkipsClaims()
    {
        var events = new List<string>();
        var recoveryStarted = new TaskCompletionSource(
            TaskCreationOptions.RunContinuationsAsynchronously);
        var releaseRecovery = new TaskCompletionSource(
            TaskCreationOptions.RunContinuationsAsynchronously);
        var runtime = new RecordingRuntime(events)
        {
            RecoverOperation = async cancellationToken =>
            {
                recoveryStarted.TrySetResult();
                await releaseRecovery.Task.WaitAsync(cancellationToken);
                return [];
            },
        };
        var loop = new BimWorkerServiceLoop(
            TestConfiguration(),
            new RecordingStatusSource(events),
            new RecordingRuntimeFactory(events, runtime),
            new ImmediateDelay(),
            TimeProvider.System,
            NullLogger<BimWorkerServiceLoop>.Instance);
        Task running = loop.RunAsync(CancellationToken.None);
        await recoveryStarted.Task.WaitAsync(TimeSpan.FromSeconds(2));

        Task drain = loop.RequestDrainAsync(
            WorkerDrainReason.OPERATOR_REQUEST,
            CancellationToken.None);

        Assert.False(drain.IsCompleted);
        Assert.Equal(0, runtime.DrainCalls);
        releaseRecovery.TrySetResult();
        await Task.WhenAll(drain, running).WaitAsync(TimeSpan.FromSeconds(2));
        Assert.Equal(1, runtime.DrainCalls);
        Assert.DoesNotContain("claim", events);
    }

    [Fact]
    public async Task RecoverFailureAfterRegistrationStillDrainsTheAcceptedNode()
    {
        var events = new List<string>();
        var recoveryStarted = new TaskCompletionSource(
            TaskCreationOptions.RunContinuationsAsynchronously);
        var failRecovery = new TaskCompletionSource(
            TaskCreationOptions.RunContinuationsAsynchronously);
        var runtime = new RecordingRuntime(events)
        {
            RecoverOperation = async cancellationToken =>
            {
                recoveryStarted.TrySetResult();
                await failRecovery.Task.WaitAsync(cancellationToken);
                throw new IOException("recovery failed");
            },
        };
        var loop = new BimWorkerServiceLoop(
            TestConfiguration(),
            new RecordingStatusSource(events),
            new RecordingRuntimeFactory(events, runtime),
            new ImmediateDelay(),
            TimeProvider.System,
            NullLogger<BimWorkerServiceLoop>.Instance);
        Task running = loop.RunAsync(CancellationToken.None);
        await recoveryStarted.Task.WaitAsync(TimeSpan.FromSeconds(2));

        Task drain = loop.RequestDrainAsync(
            WorkerDrainReason.OPERATOR_REQUEST,
            CancellationToken.None);
        failRecovery.TrySetResult();

        await Assert.ThrowsAsync<IOException>(() => running);
        await drain.WaitAsync(TimeSpan.FromSeconds(2));
        Assert.Equal(1, runtime.DrainCalls);
        Assert.DoesNotContain("claim", events);
    }

    [Fact]
    public async Task CancellingHungRecoveryRetriesDrainAfterTheFirstTimeout()
    {
        var events = new List<string>();
        using var stopping = new CancellationTokenSource();
        var recoveryStarted = new TaskCompletionSource(
            TaskCreationOptions.RunContinuationsAsynchronously);
        var runtime = new RecordingRuntime(events)
        {
            RecoverOperation = async cancellationToken =>
            {
                recoveryStarted.TrySetResult();
                await Task.Delay(Timeout.InfiniteTimeSpan, cancellationToken);
                return [];
            },
        };
        ServiceConfiguration configuration = TestConfiguration() with
        {
            GracefulDrainTimeout = TimeSpan.FromMilliseconds(50),
        };
        var loop = new BimWorkerServiceLoop(
            configuration,
            new RecordingStatusSource(events),
            new RecordingRuntimeFactory(events, runtime),
            new ImmediateDelay(),
            TimeProvider.System,
            NullLogger<BimWorkerServiceLoop>.Instance);
        Task running = loop.RunAsync(stopping.Token);
        await recoveryStarted.Task.WaitAsync(TimeSpan.FromSeconds(2));

        await Assert.ThrowsAnyAsync<OperationCanceledException>(() =>
            loop.RequestDrainAsync(
                WorkerDrainReason.OPERATOR_REQUEST,
                CancellationToken.None));
        stopping.Cancel();

        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => running);
        Assert.Equal(1, runtime.DrainCalls);
        Assert.DoesNotContain("claim", events);
    }

    [Fact]
    public async Task SlowSuccessfulRecoveryAfterDrainTimeoutStillDrainsBeforeRunCompletes()
    {
        var events = new List<string>();
        var recoveryStarted = new TaskCompletionSource(
            TaskCreationOptions.RunContinuationsAsynchronously);
        var releaseRecovery = new TaskCompletionSource(
            TaskCreationOptions.RunContinuationsAsynchronously);
        var runtime = new RecordingRuntime(events)
        {
            RecoverOperation = async cancellationToken =>
            {
                recoveryStarted.TrySetResult();
                await releaseRecovery.Task.WaitAsync(cancellationToken);
                return [];
            },
        };
        ServiceConfiguration configuration = TestConfiguration() with
        {
            GracefulDrainTimeout = TimeSpan.FromMilliseconds(50),
        };
        var loop = new BimWorkerServiceLoop(
            configuration,
            new RecordingStatusSource(events),
            new RecordingRuntimeFactory(events, runtime),
            new ImmediateDelay(),
            TimeProvider.System,
            NullLogger<BimWorkerServiceLoop>.Instance);
        Task running = loop.RunAsync(CancellationToken.None);
        await recoveryStarted.Task.WaitAsync(TimeSpan.FromSeconds(2));

        await Assert.ThrowsAnyAsync<OperationCanceledException>(() =>
            loop.RequestDrainAsync(
                WorkerDrainReason.OPERATOR_REQUEST,
                CancellationToken.None));
        Assert.Equal(0, runtime.DrainCalls);

        releaseRecovery.TrySetResult();
        await running.WaitAsync(TimeSpan.FromSeconds(2));

        Assert.Equal(1, runtime.DrainCalls);
        Assert.DoesNotContain("claim", events);
    }

    [Fact]
    public async Task SlowSuccessfulRecoverySurfacesTheRearmedDrainFailure()
    {
        var events = new List<string>();
        var recoveryStarted = new TaskCompletionSource(
            TaskCreationOptions.RunContinuationsAsynchronously);
        var releaseRecovery = new TaskCompletionSource(
            TaskCreationOptions.RunContinuationsAsynchronously);
        var runtime = new RecordingRuntime(events)
        {
            RecoverOperation = async cancellationToken =>
            {
                recoveryStarted.TrySetResult();
                await releaseRecovery.Task.WaitAsync(cancellationToken);
                return [];
            },
            DrainOperation = _ => throw new IOException("drain failed"),
        };
        ServiceConfiguration configuration = TestConfiguration() with
        {
            GracefulDrainTimeout = TimeSpan.FromMilliseconds(50),
        };
        var loop = new BimWorkerServiceLoop(
            configuration,
            new RecordingStatusSource(events),
            new RecordingRuntimeFactory(events, runtime),
            new ImmediateDelay(),
            TimeProvider.System,
            NullLogger<BimWorkerServiceLoop>.Instance);
        Task running = loop.RunAsync(CancellationToken.None);
        await recoveryStarted.Task.WaitAsync(TimeSpan.FromSeconds(2));

        await Assert.ThrowsAnyAsync<OperationCanceledException>(() =>
            loop.RequestDrainAsync(
                WorkerDrainReason.OPERATOR_REQUEST,
                CancellationToken.None));
        releaseRecovery.TrySetResult();

        await Assert.ThrowsAsync<IOException>(() => running);
        Assert.Equal(1, runtime.DrainCalls);
        Assert.DoesNotContain("claim", events);
    }

    [Fact]
    public async Task DisposeCancelsAnActiveClaimBeforeDisposingTheRuntime()
    {
        var events = new List<string>();
        using var stopping = new CancellationTokenSource();
        var claimStarted = new TaskCompletionSource(
            TaskCreationOptions.RunContinuationsAsynchronously);
        var runtime = new RecordingRuntime(events)
        {
            ClaimAsync = async cancellationToken =>
            {
                claimStarted.TrySetResult();
                await Task.Delay(Timeout.InfiniteTimeSpan, cancellationToken);
                return NoWork();
            },
        };
        var loop = new BimWorkerServiceLoop(
            TestConfiguration(),
            new RecordingStatusSource(events),
            new RecordingRuntimeFactory(events, runtime),
            new ImmediateDelay(),
            TimeProvider.System,
            NullLogger<BimWorkerServiceLoop>.Instance);
        Task running = loop.RunAsync(stopping.Token);
        await claimStarted.Task.WaitAsync(TimeSpan.FromSeconds(2));
        Task disposing = loop.DisposeAsync().AsTask();

        try
        {
            await disposing.WaitAsync(TimeSpan.FromMilliseconds(250));
            await running.WaitAsync(TimeSpan.FromMilliseconds(250));
        }
        finally
        {
            stopping.Cancel();
            await Task.WhenAll(
                IgnoreCancellation(running),
                IgnoreCancellation(disposing));
        }

        Assert.Equal(1, runtime.DisposeCalls);
    }

    private static ServiceConfiguration TestConfiguration()
    {
        string root = Path.GetPathRoot(Path.GetTempPath())!;
        var node = new WorkerNodeOptions
        {
            NodeId = "bimnode_" + new string('a', 64),
            WorkspaceRoot = Path.Combine(root, "zhuoyu-test", "active"),
            QuarantineRoot = Path.Combine(root, "zhuoyu-test", "quarantine"),
            WindowsServiceSid = "S-1-5-80-1-2-3-4-5",
        };
        return new ServiceConfiguration(
            node,
            Path.Combine(root, "zhuoyu-test", "state"),
            "1.0.0",
            new string('b', 64),
            new WindowsBimWorkerClientOptions(
                new Uri("https://worker.invalid/"),
                new string('A', 40)),
            new WorkerSlotLimits(0, 1, 1, 1),
            TimeSpan.FromSeconds(2),
            TimeSpan.FromSeconds(5),
            TimeSpan.FromSeconds(2),
            TimeSpan.FromSeconds(60),
            TimeSpan.FromSeconds(30))
        { Enabled = true };
    }

    private static WorkerServiceStatus ReadyStatus() => new(
        new WorkerNodeCapabilityReport(
            "1.0.0",
            "Windows",
            "test",
            [WorkerNodeCapability.IFC_OPEN_SOURCE],
            [],
            Resources(),
            DateTimeOffset.UtcNow),
        new WorkerClaimCapacity(
            [WorkerNodeCapability.IFC_OPEN_SOURCE],
            AvailableRvtSlots: 0,
            AvailableIfcSlots: 1),
        StartupAdmissible: true,
        ResourceHeadroomAvailable: true,
        []);

    private static WorkerRegistrationResult AcceptedRegistration() => new(
        WorkerRegistrationDecision.ACCEPTED,
        DateTimeOffset.UtcNow.AddMinutes(1),
        DateTimeOffset.UtcNow);

    private static async Task IgnoreCancellation(Task task)
    {
        try
        {
            await task;
        }
        catch (OperationCanceledException)
        {
        }
    }

    private static WorkerResourceCapacity Resources() => new(
        4,
        8,
        16L * 1024 * 1024 * 1024,
        8L * 1024 * 1024 * 1024,
        100L * 1024 * 1024 * 1024,
        50L * 1024 * 1024 * 1024,
        0,
        1,
        1,
        1);

    private static WorkerCycleResult NoWork() => new(
        WorkerCycleDisposition.NO_WORK,
        null,
        null,
        DateTimeOffset.UtcNow.AddMinutes(1));

    private static WorkerHeartbeatResult Heartbeat(
        WorkerHeartbeatDirective directive) => new(
            directive,
            DateTimeOffset.UtcNow.AddMinutes(1),
            DateTimeOffset.UtcNow);

    private sealed class RecordingStatusSource(List<string> events)
        : IWorkerNodeStatusSource
    {
        public Task<WorkerServiceStatus> ProbeStartupAsync(
            CancellationToken cancellationToken)
        {
            events.Add("probe");
            return Task.FromResult(ReadyStatus());
        }

        public Task<WorkerServiceStatus> SampleAsync(
            CancellationToken cancellationToken) =>
            Task.FromResult(ReadyStatus());
    }

    private sealed class FixedStatusSource(WorkerServiceStatus status)
        : IWorkerNodeStatusSource
    {
        public Task<WorkerServiceStatus> ProbeStartupAsync(
            CancellationToken cancellationToken) => Task.FromResult(status);

        public Task<WorkerServiceStatus> SampleAsync(
            CancellationToken cancellationToken) => Task.FromResult(status);
    }

    private sealed class ProbeThenSampleStatusSource(
        WorkerServiceStatus startup,
        WorkerServiceStatus sample) : IWorkerNodeStatusSource
    {
        public Task<WorkerServiceStatus> ProbeStartupAsync(
            CancellationToken cancellationToken) => Task.FromResult(startup);

        public Task<WorkerServiceStatus> SampleAsync(
            CancellationToken cancellationToken) => Task.FromResult(sample);
    }

    private sealed class AfterSignalStatusSource(
        TaskCompletionSource signal,
        WorkerServiceStatus startup,
        WorkerServiceStatus sample) : IWorkerNodeStatusSource
    {
        public Task<WorkerServiceStatus> ProbeStartupAsync(
            CancellationToken cancellationToken) => Task.FromResult(startup);

        public async Task<WorkerServiceStatus> SampleAsync(
            CancellationToken cancellationToken)
        {
            await signal.Task.WaitAsync(cancellationToken);
            return sample;
        }
    }

    private sealed class DelayedStartupStatusSource(
        TaskCompletionSource probeStarted,
        TaskCompletionSource<WorkerServiceStatus> releaseProbe)
        : IWorkerNodeStatusSource
    {
        public async Task<WorkerServiceStatus> ProbeStartupAsync(
            CancellationToken cancellationToken)
        {
            probeStarted.TrySetResult();
            return await releaseProbe.Task.WaitAsync(cancellationToken);
        }

        public Task<WorkerServiceStatus> SampleAsync(
            CancellationToken cancellationToken) =>
            Task.FromResult(ReadyStatus());
    }

    private sealed class RecordingRuntimeFactory(
        List<string> events,
        IWorkerServiceRuntime runtime) : IWorkerServiceRuntimeFactory
    {
        public IWorkerServiceRuntime Create()
        {
            events.Add("create-runtime");
            return runtime;
        }
    }

    private sealed class RecordingRuntime(List<string> events)
        : IWorkerServiceRuntime
    {
        public Action? OnClaim { get; init; }

        public Action? OnHeartbeat { get; init; }

        public Func<CancellationToken, Task<WorkerHeartbeatResult>>?
            HeartbeatOperation
        { get; init; }

        public Func<CancellationToken, Task<WorkerCycleResult>>? ClaimAsync
        {
            get;
            init;
        }

        public int HeartbeatCalls { get; private set; }

        public int ClaimCalls { get; private set; }

        public int DrainCalls { get; private set; }

        public CancellationToken LastDrainCancellationToken { get; private set; }

        public WorkerDrainReason? LastDrainReason { get; private set; }

        public Func<CancellationToken, Task>? DrainOperation { get; init; }

        public Func<CancellationToken, Task<WorkerRegistrationResult>>?
            RegisterOperation
        { get; init; }

        public Func<CancellationToken, Task<IReadOnlyList<WorkerRecoveryResult>>>?
            RecoverOperation
        { get; init; }

        public int MaximumConcurrentClaims { get; private set; }

        public int DisposeCalls { get; private set; }

        private int concurrentClaims;

        public Task<WorkerRegistrationResult> RegisterAsync(
            WorkerNodeCapabilityReport report,
            CancellationToken cancellationToken)
        {
            events.Add("register");
            return RegisterOperation is null
                ? Task.FromResult(AcceptedRegistration())
                : RegisterOperation(cancellationToken);
        }

        public Task<IReadOnlyList<WorkerRecoveryResult>> RecoverAsync(
            CancellationToken cancellationToken)
        {
            events.Add("recover");
            return RecoverOperation is null
                ? Task.FromResult<IReadOnlyList<WorkerRecoveryResult>>([])
                : RecoverOperation(cancellationToken);
        }

        public Task<WorkerHeartbeatResult> HeartbeatAsync(
            WorkerResourceCapacity resources,
            CancellationToken cancellationToken)
        {
            HeartbeatCalls++;
            OnHeartbeat?.Invoke();
            return HeartbeatOperation is null
                ? Task.FromResult(Heartbeat(WorkerHeartbeatDirective.CONTINUE))
                : HeartbeatOperation(cancellationToken);
        }

        public async Task<WorkerCycleResult> TryRunOneAsync(
            WorkerClaimCapacity capacity,
            CancellationToken cancellationToken)
        {
            ClaimCalls++;
            int current = Interlocked.Increment(ref concurrentClaims);
            MaximumConcurrentClaims = Math.Max(MaximumConcurrentClaims, current);
            events.Add("claim");
            try
            {
                OnClaim?.Invoke();
                return ClaimAsync is null
                    ? NoWork()
                    : await ClaimAsync(cancellationToken);
            }
            finally
            {
                Interlocked.Decrement(ref concurrentClaims);
            }
        }

        public async Task DrainAsync(
            WorkerDrainReason reason,
            CancellationToken cancellationToken)
        {
            DrainCalls++;
            LastDrainCancellationToken = cancellationToken;
            LastDrainReason = reason;
            if (DrainOperation is not null)
            {
                await DrainOperation(cancellationToken);
            }
        }

        public ValueTask DisposeAsync()
        {
            DisposeCalls++;
            return ValueTask.CompletedTask;
        }
    }

    private sealed class ImmediateDelay : IWorkerServiceDelay
    {
        public Task DelayAsync(
            TimeSpan delay,
            CancellationToken cancellationToken) => Task.CompletedTask;
    }

    private sealed class CancellationAwareImmediateDelay : IWorkerServiceDelay
    {
        public Task DelayAsync(
            TimeSpan delay,
            CancellationToken cancellationToken)
        {
            cancellationToken.ThrowIfCancellationRequested();
            return Task.CompletedTask;
        }
    }

    private sealed class GateDelay : IWorkerServiceDelay
    {
        public TaskCompletionSource Entered { get; } = new(
            TaskCreationOptions.RunContinuationsAsynchronously);

        public TaskCompletionSource Release { get; } = new(
            TaskCreationOptions.RunContinuationsAsynchronously);

        public async Task DelayAsync(
            TimeSpan delay,
            CancellationToken cancellationToken)
        {
            Entered.TrySetResult();
            await Release.Task.WaitAsync(cancellationToken);
        }
    }

    private sealed class RecordingLogger<T> : ILogger<T>
    {
        public List<string> Messages { get; } = [];

        public List<Exception> Exceptions { get; } = [];

        public IDisposable? BeginScope<TState>(TState state)
            where TState : notnull => null;

        public bool IsEnabled(LogLevel logLevel) => true;

        public void Log<TState>(
            LogLevel logLevel,
            EventId eventId,
            TState state,
            Exception? exception,
            Func<TState, Exception?, string> formatter)
        {
            Messages.Add(formatter(state, exception));
            if (exception is not null) Exceptions.Add(exception);
        }
    }
}
