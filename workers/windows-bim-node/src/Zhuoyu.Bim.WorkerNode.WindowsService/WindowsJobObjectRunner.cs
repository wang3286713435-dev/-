namespace Zhuoyu.Bim.WorkerNode.WindowsService;

public sealed record WindowsProcessCommand(
    string FileName,
    IReadOnlyList<string> Arguments,
    string WorkingDirectory,
    string? DetachedWorkloadHandle = null);

public sealed record WindowsProcessResult(int ExitCode);

public interface IWindowsKillOnCloseJob : IDisposable
{
    void Assign(nint processHandle);

    void Terminate(uint exitCode);

    Task WaitForEmptyAsync(
        TimeSpan timeout,
        CancellationToken cancellationToken);
}

public interface IWindowsJobObjectNativePort
{
    IWindowsKillOnCloseJob CreateKillOnCloseJob();
}

public interface IWindowsChildProcess : IAsyncDisposable
{
    nint NativeHandle { get; }

    bool HasExited { get; }

    int ExitCode { get; }

    void Resume();

    Task WaitForExitAsync(CancellationToken cancellationToken);

    void Kill();
}

public interface IWindowsProcessLauncher
{
    IWindowsChildProcess StartSuspended(WindowsProcessCommand command);
}

public interface IWindowsDetachedWorkloadCancellation
{
    Task CancelAndConfirmStoppedAsync(
        WindowsProcessCommand command,
        CancellationToken cancellationToken);
}

internal sealed class RejectingDetachedWorkloadCancellation
    : IWindowsDetachedWorkloadCancellation
{
    internal static RejectingDetachedWorkloadCancellation Instance { get; } =
        new();

    private RejectingDetachedWorkloadCancellation()
    {
    }

    public Task CancelAndConfirmStoppedAsync(
        WindowsProcessCommand command,
        CancellationToken cancellationToken)
    {
        cancellationToken.ThrowIfCancellationRequested();
        if (command.DetachedWorkloadHandle is not null)
        {
            throw new InvalidOperationException(
                "A detached workload cancellation adapter is required before the attempt can be reported stopped.");
        }

        return Task.CompletedTask;
    }
}

public sealed class WindowsJobObjectRunner
{
    private const uint CanceledProcessExitCode = 0xC000013A;
    private static readonly TimeSpan ContainmentTimeout = TimeSpan.FromSeconds(30);

    private readonly IWindowsJobObjectNativePort nativePort;
    private readonly IWindowsProcessLauncher processLauncher;
    private readonly IWindowsDetachedWorkloadCancellation detachedCancellation;

    public WindowsJobObjectRunner()
        : this(
            new WindowsJobObjectNativePort(),
            new SuspendedWindowsProcessLauncher(),
            RejectingDetachedWorkloadCancellation.Instance)
    {
    }

    public WindowsJobObjectRunner(
        IWindowsJobObjectNativePort nativePort,
        IWindowsProcessLauncher processLauncher,
        IWindowsDetachedWorkloadCancellation detachedCancellation)
    {
        this.nativePort = nativePort
            ?? throw new ArgumentNullException(nameof(nativePort));
        this.processLauncher = processLauncher
            ?? throw new ArgumentNullException(nameof(processLauncher));
        this.detachedCancellation = detachedCancellation
            ?? throw new ArgumentNullException(nameof(detachedCancellation));
    }

    public async Task<WindowsProcessResult> RunAsync(
        WindowsProcessCommand command,
        CancellationToken cancellationToken)
    {
        ArgumentNullException.ThrowIfNull(command);
        using IWindowsKillOnCloseJob job = nativePort.CreateKillOnCloseJob();
        await using IWindowsChildProcess process =
            processLauncher.StartSuspended(command);
        try
        {
            job.Assign(process.NativeHandle);
        }
        catch
        {
            if (!process.HasExited)
            {
                process.Kill();
            }

            throw;
        }

        try
        {
            process.Resume();
        }
        catch
        {
            job.Terminate(CanceledProcessExitCode);
            await job.WaitForEmptyAsync(
                ContainmentTimeout,
                CancellationToken.None).ConfigureAwait(false);
            throw;
        }

        try
        {
            await process.WaitForExitAsync(cancellationToken).ConfigureAwait(false);
        }
        catch (OperationCanceledException)
        {
            job.Terminate(CanceledProcessExitCode);
            await job.WaitForEmptyAsync(
                ContainmentTimeout,
                CancellationToken.None).ConfigureAwait(false);
            using var containment = new CancellationTokenSource(
                ContainmentTimeout);
            await detachedCancellation.CancelAndConfirmStoppedAsync(
                command,
                containment.Token).ConfigureAwait(false);
            throw;
        }

        return new WindowsProcessResult(process.ExitCode);
    }
}
