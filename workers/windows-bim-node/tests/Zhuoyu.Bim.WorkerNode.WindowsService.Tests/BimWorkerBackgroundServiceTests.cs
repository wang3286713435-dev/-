using Microsoft.Extensions.Hosting;
using Microsoft.Extensions.Logging;
using System.ComponentModel;
using System.Security.Authentication;
using System.Reflection;
using Xunit;
using Zhuoyu.Bim.WorkerNode.Core;
using Zhuoyu.Bim.WorkerNode.WindowsService;

namespace Zhuoyu.Bim.WorkerNode.WindowsService.Tests;

[CollectionDefinition("EnvironmentExitCode", DisableParallelization = true)]
public sealed class EnvironmentExitCodeCollection
{
    public const string Name = "EnvironmentExitCode";
}

[Collection(EnvironmentExitCodeCollection.Name)]
public sealed class BimWorkerBackgroundServiceTests
{
    [Fact]
    public async Task HttpTransportFailureLogsOnlyItsSafeTlsCategory()
    {
        int original = Environment.ExitCode;
        var lifetime = new RecordingLifetime();
        var log = new RecordingLogger<BimWorkerBackgroundService>();
        var loop = new BimWorkerServiceLoop(
            Configuration(),
            new ThrowingStatusSource(new HttpRequestException(
                "secret-token-bucket-object-key",
                new AuthenticationException("private certificate detail"))),
            new UnexpectedRuntimeFactory(),
            new ImmediateDelay(),
            TimeProvider.System,
            new RecordingLogger<BimWorkerServiceLoop>());
        using var service = new BimWorkerBackgroundService(
            loop,
            Configuration(),
            lifetime,
            log);
        try
        {
            Environment.ExitCode = 0;

            await service.StartAsync(CancellationToken.None);
            await lifetime.Stopped.Task.WaitAsync(TimeSpan.FromSeconds(2));

            Assert.Equal(78, Environment.ExitCode);
            string rendered = string.Join('\n', log.Messages);
            Assert.Contains("HttpRequestException", rendered,
                StringComparison.Ordinal);
            Assert.Contains("REMOTE_TLS_AUTHENTICATION_FAILED", rendered,
                StringComparison.Ordinal);
            Assert.DoesNotContain("secret-token", rendered,
                StringComparison.Ordinal);
            Assert.DoesNotContain("private certificate", rendered,
                StringComparison.Ordinal);
            Assert.Empty(log.Exceptions);
        }
        finally
        {
            Environment.ExitCode = original;
        }
    }

    [Fact]
    public async Task HttpTransportFailureLogsTheSafeNestedWin32Code()
    {
        int original = Environment.ExitCode;
        var lifetime = new RecordingLifetime();
        var log = new RecordingLogger<BimWorkerBackgroundService>();
        var loop = new BimWorkerServiceLoop(
            Configuration(),
            new ThrowingStatusSource(new HttpRequestException(
                "secret-token-bucket-object-key",
                new AuthenticationException(
                    "private certificate detail",
                    new Win32Exception(
                        unchecked((int)0x8009030D),
                        "credential detail")))),
            new UnexpectedRuntimeFactory(),
            new ImmediateDelay(),
            TimeProvider.System,
            new RecordingLogger<BimWorkerServiceLoop>());
        using var service = new BimWorkerBackgroundService(
            loop,
            Configuration(),
            lifetime,
            log);
        try
        {
            Environment.ExitCode = 0;

            await service.StartAsync(CancellationToken.None);
            await lifetime.Stopped.Task.WaitAsync(TimeSpan.FromSeconds(2));

            string rendered = string.Join('\n', log.Messages);
            Assert.Contains("REMOTE_TLS_WIN32_8009030D", rendered,
                StringComparison.Ordinal);
            Assert.DoesNotContain("credential detail", rendered,
                StringComparison.Ordinal);
            Assert.Empty(log.Exceptions);
        }
        finally
        {
            Environment.ExitCode = original;
        }
    }

    [Fact]
    public async Task RegistrationTransportFailureExits78WithoutLoggingItsMessage()
    {
        int original = Environment.ExitCode;
        var lifetime = new RecordingLifetime();
        var log = new RecordingLogger<BimWorkerBackgroundService>();
        var loop = new BimWorkerServiceLoop(
            Configuration(),
            new ThrowingStatusSource(
                new IOException("secret-token-bucket-object-key")),
            new UnexpectedRuntimeFactory(),
            new ImmediateDelay(),
            TimeProvider.System,
            new RecordingLogger<BimWorkerServiceLoop>());
        using var service = new BimWorkerBackgroundService(
            loop,
            Configuration(),
            lifetime,
            log);
        try
        {
            Environment.ExitCode = 0;

            await service.StartAsync(CancellationToken.None);
            await lifetime.Stopped.Task.WaitAsync(TimeSpan.FromSeconds(2));

            Assert.Equal(78, Environment.ExitCode);
            string rendered = string.Join('\n', log.Messages);
            Assert.Contains("IOException", rendered, StringComparison.Ordinal);
            Assert.DoesNotContain("secret-token", rendered, StringComparison.Ordinal);
            Assert.Empty(log.Exceptions);
        }
        finally
        {
            Environment.ExitCode = original;
        }
    }

    [Fact]
    public async Task TrustedClientFailureLogsOnlyItsSafeErrorCode()
    {
        int original = Environment.ExitCode;
        var lifetime = new RecordingLifetime();
        var log = new RecordingLogger<BimWorkerBackgroundService>();
        var trustedFailure = (BimWorkerTrustedClientException)(
            Activator.CreateInstance(
                typeof(BimWorkerTrustedClientException),
                BindingFlags.Instance | BindingFlags.NonPublic,
                binder: null,
                args: ["HTTP_409"],
                culture: null)
            ?? throw new InvalidOperationException(
                "The trusted client exception could not be created."));
        var loop = new BimWorkerServiceLoop(
            Configuration(),
            new ThrowingStatusSource(trustedFailure),
            new UnexpectedRuntimeFactory(),
            new ImmediateDelay(),
            TimeProvider.System,
            new RecordingLogger<BimWorkerServiceLoop>());
        using var service = new BimWorkerBackgroundService(
            loop,
            Configuration(),
            lifetime,
            log);
        try
        {
            Environment.ExitCode = 0;

            await service.StartAsync(CancellationToken.None);
            await lifetime.Stopped.Task.WaitAsync(TimeSpan.FromSeconds(2));

            Assert.Equal(78, Environment.ExitCode);
            string rendered = string.Join('\n', log.Messages);
            Assert.Contains("BimWorkerTrustedClientException", rendered,
                StringComparison.Ordinal);
            Assert.Contains("HTTP_409", rendered, StringComparison.Ordinal);
            Assert.DoesNotContain("secret", rendered, StringComparison.Ordinal);
            Assert.Empty(log.Exceptions);
        }
        finally
        {
            Environment.ExitCode = original;
        }
    }

    [Fact]
    public async Task StartupFailureLogsOnlyItsSafeStartupCode()
    {
        int original = Environment.ExitCode;
        var lifetime = new RecordingLifetime();
        var log = new RecordingLogger<BimWorkerBackgroundService>();
        ServiceConfiguration disabled = Configuration() with { Enabled = false };
        var loop = new BimWorkerServiceLoop(
            disabled,
            new ThrowingStatusSource(
                new ApplicationException("must-not-be-observed")),
            new UnexpectedRuntimeFactory(),
            new ImmediateDelay(),
            TimeProvider.System,
            new RecordingLogger<BimWorkerServiceLoop>());
        using var service = new BimWorkerBackgroundService(
            loop,
            disabled,
            lifetime,
            log);
        try
        {
            Environment.ExitCode = 0;

            await service.StartAsync(CancellationToken.None);
            await lifetime.Stopped.Task.WaitAsync(TimeSpan.FromSeconds(2));

            Assert.Equal(78, Environment.ExitCode);
            string rendered = string.Join('\n', log.Messages);
            Assert.Contains("WorkerServiceStartupException", rendered,
                StringComparison.Ordinal);
            Assert.Contains("WORKER_DISABLED", rendered,
                StringComparison.Ordinal);
            Assert.DoesNotContain("must-not-be-observed", rendered,
                StringComparison.Ordinal);
            Assert.Empty(log.Exceptions);
        }
        finally
        {
            Environment.ExitCode = original;
        }
    }

    [Fact]
    public async Task UnexpectedFatalFailureExits78AndLogsOnlyItsType()
    {
        int original = Environment.ExitCode;
        var lifetime = new RecordingLifetime();
        var log = new RecordingLogger<BimWorkerBackgroundService>();
        var loop = new BimWorkerServiceLoop(
            Configuration(),
            new ThrowingStatusSource(
                new ApplicationException("secret-token-bucket-object-key")),
            new UnexpectedRuntimeFactory(),
            new ImmediateDelay(),
            TimeProvider.System,
            new RecordingLogger<BimWorkerServiceLoop>());
        using var service = new BimWorkerBackgroundService(
            loop,
            Configuration(),
            lifetime,
            log);
        try
        {
            Environment.ExitCode = 0;

            await service.StartAsync(CancellationToken.None);
            await lifetime.Stopped.Task.WaitAsync(TimeSpan.FromSeconds(2));

            Assert.Equal(78, Environment.ExitCode);
            string rendered = string.Join('\n', log.Messages);
            Assert.Contains("ApplicationException", rendered, StringComparison.Ordinal);
            Assert.DoesNotContain("secret-token", rendered, StringComparison.Ordinal);
            Assert.DoesNotContain("bucket-object-key", rendered, StringComparison.Ordinal);
            Assert.Empty(log.Exceptions);
        }
        finally
        {
            Environment.ExitCode = original;
        }
    }

    [Fact]
    public async Task ArgumentFailureLogsOnlyItsSafeParameterCode()
    {
        int original = Environment.ExitCode;
        var lifetime = new RecordingLifetime();
        var log = new RecordingLogger<BimWorkerBackgroundService>();
        var loop = new BimWorkerServiceLoop(
            Configuration(),
            new ThrowingStatusSource(new ArgumentException(
                "secret-token-bucket-object-key",
                "cleanupAuthorization")),
            new UnexpectedRuntimeFactory(),
            new ImmediateDelay(),
            TimeProvider.System,
            new RecordingLogger<BimWorkerServiceLoop>());
        using var service = new BimWorkerBackgroundService(
            loop,
            Configuration(),
            lifetime,
            log);
        try
        {
            Environment.ExitCode = 0;

            await service.StartAsync(CancellationToken.None);
            await lifetime.Stopped.Task.WaitAsync(TimeSpan.FromSeconds(2));

            Assert.Equal(78, Environment.ExitCode);
            string rendered = string.Join('\n', log.Messages);
            Assert.Contains("ARGUMENT_CLEANUPAUTHORIZATION", rendered,
                StringComparison.Ordinal);
            Assert.DoesNotContain("secret-token", rendered,
                StringComparison.Ordinal);
            Assert.DoesNotContain("bucket-object-key", rendered,
                StringComparison.Ordinal);
            Assert.Empty(log.Exceptions);
        }
        finally
        {
            Environment.ExitCode = original;
        }
    }

    [Fact]
    public async Task RecoveryFailureLogsOnlyItsValidatedSafeStageCode()
    {
        int original = Environment.ExitCode;
        var lifetime = new RecordingLifetime();
        var log = new RecordingLogger<BimWorkerBackgroundService>();
        var failure = new InvalidDataException(
            "secret-token-bucket-object-key");
        failure.Data["BimWorkerSafeFailureCode"] =
            "RECOVERY_LOCAL_CLEANUP_FAILED";
        var loop = new BimWorkerServiceLoop(
            Configuration(),
            new ThrowingStatusSource(failure),
            new UnexpectedRuntimeFactory(),
            new ImmediateDelay(),
            TimeProvider.System,
            new RecordingLogger<BimWorkerServiceLoop>());
        using var service = new BimWorkerBackgroundService(
            loop,
            Configuration(),
            lifetime,
            log);
        try
        {
            Environment.ExitCode = 0;

            await service.StartAsync(CancellationToken.None);
            await lifetime.Stopped.Task.WaitAsync(TimeSpan.FromSeconds(2));

            Assert.Equal(78, Environment.ExitCode);
            string rendered = string.Join('\n', log.Messages);
            Assert.Contains("InvalidDataException", rendered,
                StringComparison.Ordinal);
            Assert.Contains("RECOVERY_LOCAL_CLEANUP_FAILED", rendered,
                StringComparison.Ordinal);
            Assert.DoesNotContain("secret-token", rendered,
                StringComparison.Ordinal);
            Assert.DoesNotContain("bucket-object-key", rendered,
                StringComparison.Ordinal);
            Assert.Empty(log.Exceptions);
        }
        finally
        {
            Environment.ExitCode = original;
        }
    }

    [Fact]
    public async Task IfcHostFailureLogsOnlyItsSafeOperationCode()
    {
        int original = Environment.ExitCode;
        var lifetime = new RecordingLifetime();
        var log = new RecordingLogger<BimWorkerBackgroundService>();
        var loop = new BimWorkerServiceLoop(
            Configuration(),
            new ThrowingStatusSource(
                new IfcHostOperationException(
                    "REQUEST_REJECTED",
                    "secret-token-bucket-object-key")),
            new UnexpectedRuntimeFactory(),
            new ImmediateDelay(),
            TimeProvider.System,
            new RecordingLogger<BimWorkerServiceLoop>());
        using var service = new BimWorkerBackgroundService(
            loop,
            Configuration(),
            lifetime,
            log);
        try
        {
            Environment.ExitCode = 0;

            await service.StartAsync(CancellationToken.None);
            await lifetime.Stopped.Task.WaitAsync(TimeSpan.FromSeconds(2));

            Assert.Equal(78, Environment.ExitCode);
            string rendered = string.Join('\n', log.Messages);
            Assert.Contains("IfcHostOperationException", rendered,
                StringComparison.Ordinal);
            Assert.Contains("REQUEST_REJECTED", rendered,
                StringComparison.Ordinal);
            Assert.DoesNotContain("secret-token", rendered,
                StringComparison.Ordinal);
            Assert.DoesNotContain("bucket-object-key", rendered,
                StringComparison.Ordinal);
            Assert.Empty(log.Exceptions);
        }
        finally
        {
            Environment.ExitCode = original;
        }
    }

    [Fact]
    public void ProgramFailsClosedWithExit78OffWindows()
    {
        if (OperatingSystem.IsWindows()) return;

        Assert.Equal(78, Program.Main([]));
    }

    private static ServiceConfiguration Configuration()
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

    private sealed class ThrowingStatusSource(Exception error)
        : IWorkerNodeStatusSource
    {
        public Task<WorkerServiceStatus> ProbeStartupAsync(
            CancellationToken cancellationToken) => Task.FromException<WorkerServiceStatus>(
                error);

        public Task<WorkerServiceStatus> SampleAsync(
            CancellationToken cancellationToken) => throw new InvalidOperationException();
    }

    private sealed class UnexpectedRuntimeFactory : IWorkerServiceRuntimeFactory
    {
        public IWorkerServiceRuntime Create() =>
            throw new InvalidOperationException("Runtime must not be created.");
    }

    private sealed class ImmediateDelay : IWorkerServiceDelay
    {
        public Task DelayAsync(TimeSpan delay, CancellationToken cancellationToken) =>
            Task.CompletedTask;
    }

    private sealed class RecordingLifetime : IHostApplicationLifetime
    {
        private readonly CancellationTokenSource started = new();
        private readonly CancellationTokenSource stopping = new();
        private readonly CancellationTokenSource stopped = new();

        public TaskCompletionSource Stopped { get; } = new(
            TaskCreationOptions.RunContinuationsAsynchronously);

        public CancellationToken ApplicationStarted => started.Token;

        public CancellationToken ApplicationStopping => stopping.Token;

        public CancellationToken ApplicationStopped => stopped.Token;

        public void StopApplication()
        {
            stopping.Cancel();
            stopped.Cancel();
            Stopped.TrySetResult();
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
            if (exception is not null)
            {
                Exceptions.Add(exception);
            }
        }
    }
}
