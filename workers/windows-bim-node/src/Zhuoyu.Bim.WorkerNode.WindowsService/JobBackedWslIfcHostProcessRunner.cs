namespace Zhuoyu.Bim.WorkerNode.WindowsService;

public interface IWindowsRedirectedChildProcess : IWindowsChildProcess
{
    Stream StandardInput { get; }

    Stream StandardOutput { get; }

    Stream StandardError { get; }
}

public interface IWindowsRedirectedProcessLauncher
{
    IWindowsRedirectedChildProcess StartSuspended(
        WslIfcHostProcessInvocation invocation);
}

public sealed class JobBackedWslIfcHostProcessRunner
    : IWslIfcHostProcessRunner
{
    private const uint ContainmentExitCode = 0xC000013A;
    private static readonly TimeSpan ContainmentTimeout = TimeSpan.FromSeconds(30);

    private readonly IWindowsJobObjectNativePort nativePort;
    private readonly IWindowsRedirectedProcessLauncher processLauncher;

    public JobBackedWslIfcHostProcessRunner()
        : this(
            new WindowsJobObjectNativePort(),
            new RedirectedSuspendedWindowsProcessLauncher())
    {
    }

    public JobBackedWslIfcHostProcessRunner(
        IWindowsJobObjectNativePort nativePort,
        IWindowsRedirectedProcessLauncher processLauncher)
    {
        this.nativePort = nativePort
            ?? throw new ArgumentNullException(nameof(nativePort));
        this.processLauncher = processLauncher
            ?? throw new ArgumentNullException(nameof(processLauncher));
    }

    public async Task<WslIfcHostProcessResult> RunAsync(
        WslIfcHostProcessInvocation invocation,
        Func<Stream, CancellationToken, Task> writeStandardInput,
        CancellationToken cancellationToken)
    {
        ArgumentNullException.ThrowIfNull(writeStandardInput);
        ExecutionResult result = await ExecuteAsync(
            invocation,
            writeStandardInput,
            async (output, maximumBytes, token) =>
                await ReadBoundedAsync(
                    output,
                    maximumBytes,
                    token).ConfigureAwait(false),
            cancellationToken).ConfigureAwait(false);
        return new WslIfcHostProcessResult(
            result.ExitCode,
            result.StandardOutput ?? [],
            result.StandardError);
    }

    public async Task<WslIfcHostStreamingResult> RunStreamingOutputAsync(
        WslIfcHostProcessInvocation invocation,
        Func<Stream, CancellationToken, Task> writeStandardInput,
        Func<Stream, CancellationToken, Task> readStandardOutput,
        CancellationToken cancellationToken)
    {
        ArgumentNullException.ThrowIfNull(readStandardOutput);
        ExecutionResult result = await ExecuteAsync(
            invocation,
            writeStandardInput,
            async (output, _, token) =>
            {
                await readStandardOutput(output, token).ConfigureAwait(false);
                return null;
            },
            cancellationToken).ConfigureAwait(false);
        return new WslIfcHostStreamingResult(
            result.ExitCode,
            result.StandardError);
    }

    private async Task<ExecutionResult> ExecuteAsync(
        WslIfcHostProcessInvocation invocation,
        Func<Stream, CancellationToken, Task> writeStandardInput,
        Func<Stream, int, CancellationToken, Task<byte[]?>> readStandardOutput,
        CancellationToken cancellationToken)
    {
        ValidateInvocation(invocation);
        ArgumentNullException.ThrowIfNull(writeStandardInput);
        cancellationToken.ThrowIfCancellationRequested();

        using IWindowsKillOnCloseJob job = nativePort.CreateKillOnCloseJob();
        await using IWindowsRedirectedChildProcess process =
            processLauncher.StartSuspended(invocation);
        try
        {
            job.Assign(process.NativeHandle);
        }
        catch
        {
            await StopUnassignedProcessAsync(process).ConfigureAwait(false);
            throw;
        }

        try
        {
            process.Resume();
        }
        catch (Exception resumeFailure)
        {
            await ContainOrThrowAsync(job, resumeFailure).ConfigureAwait(false);
            throw;
        }

        using var timeout = new CancellationTokenSource(invocation.Timeout);
        using var operation = CancellationTokenSource.CreateLinkedTokenSource(
            cancellationToken,
            timeout.Token);
        Task writeTask = CancelOperationOnFailureAsync(
            async () =>
            {
                try
                {
                    await writeStandardInput(
                        process.StandardInput,
                        operation.Token).ConfigureAwait(false);
                    await process.StandardInput.FlushAsync(operation.Token)
                        .ConfigureAwait(false);
                }
                finally
                {
                    process.StandardInput.Close();
                }
            },
            operation);
        Task<byte[]?> outputTask = CancelOperationOnFailureAsync(
            () => readStandardOutput(
                process.StandardOutput,
                invocation.MaximumStandardOutputBytes,
                operation.Token),
            operation);
        Task<byte[]> errorTask = CancelOperationOnFailureAsync(
            () => ReadBoundedAsync(
                process.StandardError,
                invocation.MaximumStandardErrorBytes,
                operation.Token),
            operation);
        Task waitTask = CancelOperationOnFailureAsync(
            () => process.WaitForExitAsync(operation.Token),
            operation);
        Task allOperations = Task.WhenAll(
            writeTask,
            outputTask,
            errorTask,
            waitTask);

        try
        {
            await allOperations.WaitAsync(operation.Token).ConfigureAwait(false);
        }
        catch (Exception failure)
        {
            Exception containmentReason = failure;
            try
            {
                await operation.CancelAsync().ConfigureAwait(false);
            }
            catch (Exception cancellationFailure)
            {
                containmentReason = new AggregateException(
                    failure,
                    cancellationFailure);
            }

            try
            {
                await ContainOrThrowAsync(job, containmentReason)
                    .ConfigureAwait(false);
            }
            finally
            {
                ObserveFault(allOperations);
            }

            if (failure is OperationCanceledException
                && !cancellationToken.IsCancellationRequested
                && timeout.IsCancellationRequested)
            {
                throw new TimeoutException(
                    "The fixed WSL helper exceeded its bounded timeout.");
            }

            throw;
        }

        return new ExecutionResult(
            process.ExitCode,
            await outputTask.ConfigureAwait(false),
            await errorTask.ConfigureAwait(false));
    }

    private static void ObserveFault(Task task)
    {
        _ = task.ContinueWith(
            completed => _ = completed.Exception,
            CancellationToken.None,
            TaskContinuationOptions.ExecuteSynchronously
                | TaskContinuationOptions.OnlyOnFaulted,
            TaskScheduler.Default);
    }

    private static void ValidateInvocation(WslIfcHostProcessInvocation invocation)
    {
        ArgumentNullException.ThrowIfNull(invocation);
        if (invocation.Timeout <= TimeSpan.Zero)
        {
            throw new ArgumentOutOfRangeException(nameof(invocation));
        }

        ValidateBound(invocation.MaximumStandardOutputBytes, nameof(invocation));
        ValidateBound(invocation.MaximumStandardErrorBytes, nameof(invocation));
    }

    private static void ValidateBound(int maximumBytes, string parameterName)
    {
        if (maximumBytes is < 1 or > 64 * 1024)
        {
            throw new ArgumentOutOfRangeException(parameterName);
        }
    }

    private static async Task ContainOrThrowAsync(
        IWindowsKillOnCloseJob job,
        Exception originalFailure)
    {
        try
        {
            job.Terminate(ContainmentExitCode);
            await job.WaitForEmptyAsync(
                ContainmentTimeout,
                CancellationToken.None).ConfigureAwait(false);
        }
        catch (Exception containmentFailure)
        {
            throw new InvalidOperationException(
                "The WSL helper process could not be proven contained.",
                new AggregateException(originalFailure, containmentFailure));
        }
    }

    private static async Task StopUnassignedProcessAsync(
        IWindowsRedirectedChildProcess process)
    {
        process.Kill();
        using var containment = new CancellationTokenSource(ContainmentTimeout);
        await process.WaitForExitAsync(containment.Token).ConfigureAwait(false);
    }

    private static async Task CancelOperationOnFailureAsync(
        Func<Task> action,
        CancellationTokenSource operation)
    {
        try
        {
            await action().ConfigureAwait(false);
        }
        catch
        {
            await operation.CancelAsync().ConfigureAwait(false);
            throw;
        }
    }

    private static async Task<T> CancelOperationOnFailureAsync<T>(
        Func<Task<T>> action,
        CancellationTokenSource operation)
    {
        try
        {
            return await action().ConfigureAwait(false);
        }
        catch
        {
            await operation.CancelAsync().ConfigureAwait(false);
            throw;
        }
    }

    private static async Task<byte[]> ReadBoundedAsync(
        Stream source,
        int maximumBytes,
        CancellationToken cancellationToken)
    {
        using var output = new MemoryStream(Math.Min(maximumBytes, 4096));
        var buffer = new byte[Math.Min(maximumBytes + 1, 4096)];
        while (true)
        {
            int read = await source.ReadAsync(
                buffer.AsMemory(),
                cancellationToken).ConfigureAwait(false);
            if (read == 0)
            {
                return output.ToArray();
            }

            if (output.Length + read > maximumBytes)
            {
                throw new InvalidDataException(
                    "The fixed WSL helper exceeded its output byte limit.");
            }

            output.Write(buffer, 0, read);
        }
    }

    private sealed record ExecutionResult(
        int ExitCode,
        byte[]? StandardOutput,
        byte[] StandardError);
}
