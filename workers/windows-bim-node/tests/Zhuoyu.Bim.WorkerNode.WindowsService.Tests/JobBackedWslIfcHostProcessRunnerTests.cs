using System.Text;
using Zhuoyu.Bim.WorkerNode.WindowsService;
using Xunit;

namespace Zhuoyu.Bim.WorkerNode.WindowsService.Tests;

public sealed class JobBackedWslIfcHostProcessRunnerTests
{
    [Fact]
    public async Task AssignsSuspendedRedirectedProcessBeforeResumeAndExchangesBoundedStreams()
    {
        var events = new List<string>();
        var process = new RecordingRedirectedProcess(
            events,
            standardOutput: "response",
            standardError: string.Empty,
            exitCode: 0);
        var runner = new JobBackedWslIfcHostProcessRunner(
            new RecordingNativePort(events),
            new RecordingRedirectedLauncher(events, process));

        WslIfcHostProcessResult result = await runner.RunAsync(
            Invocation(),
            async (input, cancellationToken) =>
            {
                await input.WriteAsync(
                    Encoding.UTF8.GetBytes("request"),
                    cancellationToken);
            },
            CancellationToken.None);

        Assert.Equal("request", process.StandardInputText);
        Assert.Equal("response", Encoding.UTF8.GetString(result.StandardOutput));
        Assert.Empty(result.StandardError);
        Assert.Equal(
            [
                "job:create",
                "process:start-suspended",
                "job:assign:42",
                "process:resume",
                "process:wait",
                "process:dispose",
                "job:dispose",
            ],
            events);
    }

    [Fact]
    public async Task CallerCancellationTerminatesAndWaitsForJobWithFreshToken()
    {
        var events = new List<string>();
        using var cancellation = new CancellationTokenSource();
        var process = new RecordingRedirectedProcess(
            events,
            standardOutput: string.Empty,
            standardError: string.Empty,
            exitCode: 1,
            cancelOnWait: cancellation.Cancel);
        var nativePort = new RecordingNativePort(events);
        var runner = new JobBackedWslIfcHostProcessRunner(
            nativePort,
            new RecordingRedirectedLauncher(events, process));
        await Assert.ThrowsAnyAsync<OperationCanceledException>(
            () => runner.RunAsync(
                Invocation(),
                (_, _) => Task.CompletedTask,
                cancellation.Token));

        Assert.Contains("job:terminate:3221225786", events);
        Assert.Contains("job:wait-empty:fresh-token", events);
    }

    [Fact]
    public async Task OutputOverflowIsContainedWithoutEchoingHelperBytes()
    {
        var events = new List<string>();
        string sensitiveOutput = new string('s', 1025) + "secret-value";
        var process = new RecordingRedirectedProcess(
            events,
            standardOutput: sensitiveOutput,
            standardError: string.Empty,
            exitCode: 1);
        var runner = new JobBackedWslIfcHostProcessRunner(
            new RecordingNativePort(events),
            new RecordingRedirectedLauncher(events, process));

        InvalidDataException error = await Assert.ThrowsAsync<InvalidDataException>(
            () => runner.RunAsync(
                Invocation(),
                (_, _) => Task.CompletedTask,
                CancellationToken.None));

        Assert.DoesNotContain("secret-value", error.ToString(), StringComparison.Ordinal);
        Assert.Contains("job:terminate:3221225786", events);
        Assert.Contains("job:wait-empty:fresh-token", events);
    }

    [Fact]
    public async Task AssignmentFailureKillsAndWaitsForTheStillSuspendedChild()
    {
        var events = new List<string>();
        var process = new RecordingRedirectedProcess(
            events,
            standardOutput: string.Empty,
            standardError: string.Empty,
            exitCode: 1,
            hasExited: false);
        var runner = new JobBackedWslIfcHostProcessRunner(
            new RecordingNativePort(events, throwOnAssign: true),
            new RecordingRedirectedLauncher(events, process));

        await Assert.ThrowsAsync<InvalidOperationException>(
            () => runner.RunAsync(
                Invocation(),
                (_, _) => Task.CompletedTask,
                CancellationToken.None));

        Assert.Equal(
            [
                "job:create",
                "process:start-suspended",
                "job:assign:42",
                "process:kill",
                "process:wait",
                "process:dispose",
                "job:dispose",
            ],
            events);
    }

    [Fact]
    public async Task StreamingOutputIsNotBufferedAndStderrRemainsBounded()
    {
        var events = new List<string>();
        var process = new RecordingRedirectedProcess(
            events,
            standardOutput: "binary-member",
            standardError: "safe-diagnostic",
            exitCode: 7);
        var runner = new JobBackedWslIfcHostProcessRunner(
            new RecordingNativePort(events),
            new RecordingRedirectedLauncher(events, process));
        using var received = new MemoryStream();

        WslIfcHostStreamingResult result = await runner.RunStreamingOutputAsync(
            Invocation(),
            (_, _) => Task.CompletedTask,
            (output, cancellationToken) => output.CopyToAsync(
                received,
                cancellationToken),
            CancellationToken.None);

        Assert.Equal(7, result.ExitCode);
        Assert.Equal("binary-member", Encoding.UTF8.GetString(received.ToArray()));
        Assert.Equal(
            "safe-diagnostic",
            Encoding.UTF8.GetString(result.StandardError));
    }

    [Fact]
    public async Task DefaultRunnerFailsClosedOutsideWindows()
    {
        if (OperatingSystem.IsWindows())
        {
            return;
        }

        var runner = new JobBackedWslIfcHostProcessRunner();

        await Assert.ThrowsAsync<PlatformNotSupportedException>(
            () => runner.RunAsync(
                Invocation(),
                (_, _) => Task.CompletedTask,
                CancellationToken.None));
    }

    [Fact]
    public async Task ResumeFailureTerminatesAndDrainsTheAssignedJob()
    {
        var events = new List<string>();
        var process = new RecordingRedirectedProcess(
            events,
            standardOutput: string.Empty,
            standardError: string.Empty,
            exitCode: 1,
            throwOnResume: true);
        var runner = new JobBackedWslIfcHostProcessRunner(
            new RecordingNativePort(events),
            new RecordingRedirectedLauncher(events, process));

        await Assert.ThrowsAsync<InvalidOperationException>(
            () => runner.RunAsync(
                Invocation(),
                (_, _) => Task.CompletedTask,
                CancellationToken.None));

        Assert.Equal(
            [
                "job:create",
                "process:start-suspended",
                "job:assign:42",
                "process:resume",
                "job:terminate:3221225786",
                "job:wait-empty:fresh-token",
                "process:dispose",
                "job:dispose",
            ],
            events);
    }

    [Fact]
    public void RedirectedLauncherFailsClosedOutsideWindows()
    {
        if (OperatingSystem.IsWindows())
        {
            return;
        }

        var launcher = new RedirectedSuspendedWindowsProcessLauncher();

        Assert.Throws<PlatformNotSupportedException>(
            () => launcher.StartSuspended(Invocation()));
    }

    [Fact]
    public void RedirectedLauncherAddsOnlyTheDerivedWindowsRootsToTheFixedEnvironment()
    {
        WslIfcHostProcessInvocation invocation = Invocation();

        string block = RedirectedSuspendedWindowsProcessLauncher
            .BuildEnvironmentBlock(
                invocation.FileName,
                invocation.EnvironmentVariables,
                name => name switch
                {
                    "USERPROFILE" => @"C:\Windows\ServiceProfiles\Worker",
                    "LOCALAPPDATA" => @"C:\Windows\ServiceProfiles\Worker\AppData\Local",
                    "TEMP" => @"C:\Windows\Temp\Worker",
                    "TMP" => @"C:\Windows\Temp\Worker",
                    _ => null,
                });
        string[] entries = block.Split(
            '\0',
            StringSplitOptions.RemoveEmptyEntries);

        Assert.Contains(@"SystemRoot=C:\Windows", entries);
        Assert.Contains(@"WINDIR=C:\Windows", entries);
        Assert.Contains(
            "WSLENV=ZHUOYU_BIM_WSL_ROOT",
            entries);
        Assert.Contains(
            @"USERPROFILE=C:\Windows\ServiceProfiles\Worker",
            entries);
        Assert.Contains(
            @"LOCALAPPDATA=C:\Windows\ServiceProfiles\Worker\AppData\Local",
            entries);
        Assert.Contains(@"TEMP=C:\Windows\Temp\Worker", entries);
        Assert.Contains(@"TMP=C:\Windows\Temp\Worker", entries);
        Assert.Equal(8, entries.Length);
        Assert.DoesNotContain(
            entries,
            value => value.StartsWith("PATH=", StringComparison.OrdinalIgnoreCase));
    }

    [Fact]
    public async Task TimeoutContainsJobAndReturnsOnlySafeErrorText()
    {
        var events = new List<string>();
        var process = new RecordingRedirectedProcess(
            events,
            standardOutput: string.Empty,
            standardError: "credential=must-not-escape",
            exitCode: 1,
            hangOnWait: true);
        var runner = new JobBackedWslIfcHostProcessRunner(
            new RecordingNativePort(events),
            new RecordingRedirectedLauncher(events, process));
        WslIfcHostProcessInvocation invocation = Invocation() with
        {
            Timeout = TimeSpan.FromMilliseconds(20),
        };

        TimeoutException error = await Assert.ThrowsAsync<TimeoutException>(
            () => runner.RunAsync(
                invocation,
                (_, _) => Task.CompletedTask,
                CancellationToken.None));

        Assert.DoesNotContain(
            "must-not-escape",
            error.ToString(),
            StringComparison.Ordinal);
        Assert.Contains("job:terminate:3221225786", events);
        Assert.Contains("job:wait-empty:fresh-token", events);
    }

    private static WslIfcHostProcessInvocation Invocation() => new(
        @"C:\Windows\System32\wsl.exe",
        ["-d", "ZhuoyuBimWorker"],
        new Dictionary<string, string>(StringComparer.Ordinal)
        {
            ["WSLENV"] = "ZHUOYU_BIM_WSL_ROOT",
            ["ZHUOYU_BIM_WSL_ROOT"] = "/srv/zhuoyu-bim-worker",
        },
        TimeSpan.FromSeconds(5),
        1024,
        1024);

    private sealed class RecordingNativePort(
        List<string> events,
        bool throwOnAssign = false)
        : IWindowsJobObjectNativePort
    {
        public IWindowsKillOnCloseJob CreateKillOnCloseJob()
        {
            events.Add("job:create");
            return new RecordingJob(events, throwOnAssign);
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
            events.Add(
                cancellationToken.IsCancellationRequested
                    ? "job:wait-empty:canceled-token"
                    : "job:wait-empty:fresh-token");
            return Task.CompletedTask;
        }

        public void Dispose() => events.Add("job:dispose");
    }

    private sealed class RecordingRedirectedLauncher(
        List<string> events,
        IWindowsRedirectedChildProcess process)
        : IWindowsRedirectedProcessLauncher
    {
        public IWindowsRedirectedChildProcess StartSuspended(
            WslIfcHostProcessInvocation invocation)
        {
            events.Add("process:start-suspended");
            return process;
        }
    }

    private sealed class RecordingRedirectedProcess : IWindowsRedirectedChildProcess
    {
        private readonly List<string> events;
        private readonly MemoryStream standardInput = new();
        private readonly MemoryStream standardOutput;
        private readonly MemoryStream standardError;
        private readonly int exitCode;
        private readonly Action? cancelOnWait;
        private readonly bool hasExited;
        private readonly bool throwOnResume;
        private readonly bool hangOnWait;

        internal RecordingRedirectedProcess(
            List<string> events,
            string standardOutput,
            string standardError,
            int exitCode,
            Action? cancelOnWait = null,
            bool hasExited = true,
            bool throwOnResume = false,
            bool hangOnWait = false)
        {
            this.events = events;
            this.standardOutput = new MemoryStream(
                Encoding.UTF8.GetBytes(standardOutput));
            this.standardError = new MemoryStream(
                Encoding.UTF8.GetBytes(standardError));
            this.exitCode = exitCode;
            this.cancelOnWait = cancelOnWait;
            this.hasExited = hasExited;
            this.throwOnResume = throwOnResume;
            this.hangOnWait = hangOnWait;
        }

        public nint NativeHandle => 42;

        public bool HasExited => hasExited;

        public int ExitCode => exitCode;

        public Stream StandardInput => standardInput;

        public Stream StandardOutput => standardOutput;

        public Stream StandardError => standardError;

        internal string StandardInputText =>
            Encoding.UTF8.GetString(standardInput.ToArray());

        public void Resume()
        {
            events.Add("process:resume");
            if (throwOnResume)
            {
                throw new InvalidOperationException("resume failed");
            }
        }

        public Task WaitForExitAsync(CancellationToken cancellationToken)
        {
            events.Add("process:wait");
            if (cancelOnWait is null)
            {
                return hangOnWait
                    ? Task.Delay(Timeout.InfiniteTimeSpan, cancellationToken)
                    : Task.CompletedTask;
            }

            cancelOnWait();
            return Task.FromCanceled(cancellationToken);
        }

        public void Kill() => events.Add("process:kill");

        public ValueTask DisposeAsync()
        {
            standardInput.Dispose();
            standardOutput.Dispose();
            standardError.Dispose();
            events.Add("process:dispose");
            return ValueTask.CompletedTask;
        }
    }
}
