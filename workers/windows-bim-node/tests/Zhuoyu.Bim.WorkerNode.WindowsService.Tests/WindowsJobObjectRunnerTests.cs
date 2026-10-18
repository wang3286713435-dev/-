using Zhuoyu.Bim.WorkerNode.WindowsService;
using Xunit;

namespace Zhuoyu.Bim.WorkerNode.WindowsService.Tests;

public sealed class WindowsJobObjectRunnerTests
{
    [Fact]
    public async Task StartsSuspendedAndAssignsTheChildBeforeResumingIt()
    {
        var events = new List<string>();
        var job = new RecordingJob(events);
        var process = new RecordingProcess(events, exitCode: 0);
        var runner = new WindowsJobObjectRunner(
            new RecordingNativePort(events, job),
            new RecordingProcessLauncher(events, process),
            new RecordingDetachedWorkloadCancellation(events));
        var command = new WindowsProcessCommand(
            "/tools/converter.exe",
            ["--input", "model.ifc"],
            "/workspace/attempt");

        WindowsProcessResult result = await runner.RunAsync(
            command,
            CancellationToken.None);

        Assert.Equal(0, result.ExitCode);
        Assert.Equal(
            ["job:create", "process:start-suspended", "job:assign:42", "process:resume", "process:wait", "process:dispose", "job:dispose"],
            events);
    }

    [Fact]
    public async Task CancellationTerminatesTheWholeJobBeforeDisposal()
    {
        var events = new List<string>();
        var job = new RecordingJob(events);
        var process = new RecordingProcess(events, exitCode: 1, cancelOnWait: true);
        var runner = new WindowsJobObjectRunner(
            new RecordingNativePort(events, job),
            new RecordingProcessLauncher(events, process),
            new RecordingDetachedWorkloadCancellation(events));
        using var cancellation = new CancellationTokenSource();
        cancellation.Cancel();

        await Assert.ThrowsAnyAsync<OperationCanceledException>(
            () => runner.RunAsync(
                new WindowsProcessCommand(
                    "/tools/converter.exe",
                    [],
                    "/workspace/attempt",
                    "bimattempt_" + new string('a', 64)),
                cancellation.Token));

        Assert.Equal(
            ["job:create", "process:start-suspended", "job:assign:42", "process:resume", "process:wait", "job:terminate:3221225786", "job:wait-empty", "detached:cancel-and-confirm", "process:dispose", "job:dispose"],
            events);
    }

    [Fact]
    public async Task AssignmentFailureKillsTheUncontainedChild()
    {
        var events = new List<string>();
        var job = new RecordingJob(events, throwOnAssign: true);
        var process = new RecordingProcess(
            events,
            exitCode: 1,
            hasExited: false);
        var runner = new WindowsJobObjectRunner(
            new RecordingNativePort(events, job),
            new RecordingProcessLauncher(events, process),
            new RecordingDetachedWorkloadCancellation(events));

        await Assert.ThrowsAsync<InvalidOperationException>(
            () => runner.RunAsync(
                new WindowsProcessCommand(
                    "/tools/converter.exe",
                    [],
                    "/workspace/attempt"),
                CancellationToken.None));

        Assert.Equal(
            ["job:create", "process:start-suspended", "job:assign:42", "process:kill", "process:dispose", "job:dispose"],
            events);
    }

    [Fact]
    public async Task DoesNotTreatCancellationAsContainedUntilDetachedWorkloadStops()
    {
        var events = new List<string>();
        var job = new RecordingJob(events);
        var process = new RecordingProcess(events, exitCode: 1, cancelOnWait: true);
        var runner = new WindowsJobObjectRunner(
            new RecordingNativePort(events, job),
            new RecordingProcessLauncher(events, process),
            new RecordingDetachedWorkloadCancellation(
                events,
                throwOnCancel: true));
        using var cancellation = new CancellationTokenSource();
        cancellation.Cancel();

        InvalidOperationException error = await Assert.ThrowsAsync<InvalidOperationException>(
            () => runner.RunAsync(
                new WindowsProcessCommand(
                    "/tools/converter.exe",
                    [],
                    "/workspace/attempt",
                    "bimattempt_" + new string('b', 64)),
                cancellation.Token));

        Assert.Contains("still active", error.Message, StringComparison.OrdinalIgnoreCase);
        Assert.Contains("job:wait-empty", events);
        Assert.Contains("detached:cancel-and-confirm", events);
    }

    [Fact]
    public async Task DefaultRunnerFailsClosedOutsideWindows()
    {
        if (OperatingSystem.IsWindows())
        {
            return;
        }

        var runner = new WindowsJobObjectRunner();

        await Assert.ThrowsAsync<PlatformNotSupportedException>(
            () => runner.RunAsync(
                new WindowsProcessCommand(
                    "/tools/converter.exe",
                    [],
                    "/workspace/attempt"),
                CancellationToken.None));
    }

    private sealed class RecordingNativePort(
        List<string> events,
        IWindowsKillOnCloseJob job) : IWindowsJobObjectNativePort
    {
        public IWindowsKillOnCloseJob CreateKillOnCloseJob()
        {
            events.Add("job:create");
            return job;
        }
    }

    private sealed class RecordingJob(
        List<string> events,
        bool throwOnAssign = false)
        : IWindowsKillOnCloseJob
    {
        public void Assign(nint processHandle)
        {
            events.Add($"job:assign:{processHandle}");
            if (throwOnAssign)
            {
                throw new InvalidOperationException("assignment failed");
            }
        }

        public void Terminate(uint exitCode) =>
            events.Add($"job:terminate:{exitCode}");

        public Task WaitForEmptyAsync(
            TimeSpan timeout,
            CancellationToken cancellationToken)
        {
            events.Add("job:wait-empty");
            return Task.CompletedTask;
        }

        public void Dispose() => events.Add("job:dispose");
    }

    private sealed class RecordingProcessLauncher(
        List<string> events,
        IWindowsChildProcess process) : IWindowsProcessLauncher
    {
        public IWindowsChildProcess StartSuspended(WindowsProcessCommand command)
        {
            events.Add("process:start-suspended");
            return process;
        }
    }

    private sealed class RecordingProcess(
        List<string> events,
        int exitCode,
        bool cancelOnWait = false,
        bool hasExited = true)
        : IWindowsChildProcess
    {
        public nint NativeHandle => 42;

        public bool HasExited => hasExited;

        public int ExitCode => exitCode;

        public Task WaitForExitAsync(CancellationToken cancellationToken)
        {
            events.Add("process:wait");
            return cancelOnWait
                ? Task.FromCanceled(cancellationToken)
                : Task.CompletedTask;
        }

        public void Resume() => events.Add("process:resume");

        public void Kill() => events.Add("process:kill");

        public ValueTask DisposeAsync()
        {
            events.Add("process:dispose");
            return ValueTask.CompletedTask;
        }
    }

    private sealed class RecordingDetachedWorkloadCancellation(
        List<string> events,
        bool throwOnCancel = false)
        : IWindowsDetachedWorkloadCancellation
    {
        public Task CancelAndConfirmStoppedAsync(
            WindowsProcessCommand command,
            CancellationToken cancellationToken)
        {
            events.Add("detached:cancel-and-confirm");
            if (throwOnCancel)
            {
                throw new InvalidOperationException(
                    "Detached container is still active.");
            }

            return Task.CompletedTask;
        }
    }
}
