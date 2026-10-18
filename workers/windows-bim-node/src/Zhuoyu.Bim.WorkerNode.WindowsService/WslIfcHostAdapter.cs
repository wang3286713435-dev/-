using System.Buffers;
using System.Collections.ObjectModel;
using System.Diagnostics;
using System.Runtime.InteropServices;
using Microsoft.Win32.SafeHandles;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;
using Zhuoyu.Bim.WorkerNode.Protocol.V1;

namespace Zhuoyu.Bim.WorkerNode.WindowsService;

public interface IIfcHostAdapter
{
    Task<IfcHostAttempt> RehydrateAndVerifyAsync(
        IfcHostAttempt persistedAttempt,
        CancellationToken cancellationToken);

    Task<IfcHostAttempt> BindForCleanupAsync(
        IfcHostAttempt persistedAttempt,
        IfcHostCleanupAuthorizationDigest cleanupAuthorization,
        CancellationToken cancellationToken);

    Task<IfcHostAttempt> PrepareAndImportAsync(
        IfcHostAttempt attempt,
        string sourcePath,
        Stream source,
        CancellationToken cancellationToken);

    Task<IfcArtifactPackage> ConvertAndExportAsync(
        IfcHostAttempt attempt,
        Func<IfcHostContainerProof, CancellationToken, Task> persistContainerProofAsync,
        CancellationToken cancellationToken);

    Task CancelAndConfirmStoppedAsync(
        IfcHostAttempt attempt,
        CancellationToken cancellationToken);

    // Recovery-only overload. The caller must persist a digest intent that was
    // validated while current before invoking it; expiry cannot invalidate an
    // exact tombstone replay after a crash.
    Task<IfcHostDeletionReceiptIdentity> QuarantineAndDeleteAsync(
        IfcHostAttempt attempt,
        IfcHostCleanupAuthorizationDigest cleanupAuthorization,
        CancellationToken cancellationToken);

    Task<IfcHostDeletionReceipt> QueryDeletionReceiptAsync(
        IfcHostDeletionReceiptIdentity identity,
        CancellationToken cancellationToken);

    Task<IfcHostDeletionReceipt> AcknowledgeDeletionReceiptAsync(
        IfcHostDeletionReceiptIdentity identity,
        string dataHubAcknowledgementDigest,
        CancellationToken cancellationToken);
}

public sealed record IfcHostAttempt(
    string AttemptHandle,
    string ModelHandle,
    long LeaseEpoch,
    string FencingTokenDigest,
    string SourceSha256,
    long SourceSizeBytes,
    string ConfigDigest,
    string? MarkerDigest = null,
    string? ContainerName = null,
    string? NodeId = null,
    string? JobHandle = null,
    string? ContainerSpecDigest = null,
    string? ContainerIdDigest = null);

public sealed record IfcHostContainerProof(
    string ContainerSpecDigest,
    string ContainerIdDigest);

public sealed record IfcHostCleanupAuthorizationDigest(
    WorkerBinding Binding,
    string JobHandle,
    string AuthorizationDigest,
    ServerAttemptStatus TerminalStatus,
    string? PublicationHandle,
    string? BatchHandle,
    string? ArtifactSetDigest,
    DateTimeOffset IssuedAt,
    DateTimeOffset ExpiresAt);

public sealed record IfcHostDeletionReceiptIdentity(
    string NodeId,
    string JobHandle,
    string AttemptHandle,
    long LeaseEpoch,
    string FencingTokenDigest,
    string MarkerDigest,
    string CleanupAuthorizationDigest,
    string DeletionTombstoneDigest);

public enum IfcHostDeletionReceiptState
{
    MISSING,
    DELETE_PENDING,
    DELETED,
    ACKNOWLEDGED,
}

public sealed record IfcHostDeletionReceipt(
    IfcHostDeletionReceiptState State,
    IfcHostDeletionReceiptIdentity Identity,
    string? DataHubAcknowledgementDigest);

public sealed class IfcHostCleanupAuthorization
{
    private IfcHostCleanupAuthorization(
        WorkerBinding binding,
        string authorizationHandle,
        string cleanupCredential,
        ServerAttemptStatus terminalStatus,
        string? publicationHandle,
        string? batchHandle,
        string? artifactSetDigest,
        DateTimeOffset issuedAt,
        DateTimeOffset expiresAt)
    {
        Binding = binding;
        AuthorizationHandle = authorizationHandle;
        CleanupCredential = cleanupCredential;
        TerminalStatus = terminalStatus;
        PublicationHandle = publicationHandle;
        BatchHandle = batchHandle;
        ArtifactSetDigest = artifactSetDigest;
        IssuedAt = issuedAt;
        ExpiresAt = expiresAt;
    }

    public WorkerBinding Binding { get; }

    public string AuthorizationHandle { get; }

    internal string CleanupCredential { get; }

    public ServerAttemptStatus TerminalStatus { get; }

    public string? PublicationHandle { get; }

    public string? BatchHandle { get; }

    public string? ArtifactSetDigest { get; }

    public DateTimeOffset IssuedAt { get; }

    public DateTimeOffset ExpiresAt { get; }

    public static IfcHostCleanupAuthorization FromServer(
        CleanupAuthorization authorization)
    {
        ArgumentNullException.ThrowIfNull(authorization);
        return new IfcHostCleanupAuthorization(
            authorization.Binding,
            authorization.AuthorizationHandle,
            authorization.CleanupCredential,
            ServerAttemptStatus.SUCCEEDED,
            authorization.PublicationHandle,
            authorization.BatchHandle,
            authorization.ArtifactSetDigest,
            authorization.IssuedAt,
            authorization.ExpiresAt);
    }

    public static IfcHostCleanupAuthorization FromServer(
        RecoveryCleanupAuthorization authorization)
    {
        ArgumentNullException.ThrowIfNull(authorization);
        return new IfcHostCleanupAuthorization(
            authorization.Binding,
            authorization.AuthorizationHandle,
            authorization.CleanupCredential,
            authorization.TerminalStatus,
            authorization.PublicationHandle,
            authorization.BatchHandle,
            authorization.ArtifactSetDigest,
            authorization.IssuedAt,
            authorization.ExpiresAt);
    }

    public override string ToString() =>
        $"IfcHostCleanupAuthorization {{ Binding = {Binding}, "
        + $"AuthorizationHandle = {AuthorizationHandle}, "
        + "CleanupCredential = [REDACTED], "
        + $"TerminalStatus = {TerminalStatus}, "
        + $"PublicationHandle = {PublicationHandle}, BatchHandle = {BatchHandle}, "
        + $"ArtifactSetDigest = {ArtifactSetDigest}, "
        + $"IssuedAt = {IssuedAt:O}, ExpiresAt = {ExpiresAt:O} }}";
}

public sealed record IfcArtifactPackage(
    string InventoryDigest,
    IReadOnlyList<IfcArtifactPackageMember> Members);

public sealed record IfcArtifactPackageMember(
    string UploadSlot,
    string RelativePath,
    long SizeBytes,
    string Sha256,
    string MimeType,
    string LocalPath);

public interface IIfcCanonicalConfigRegistry
{
    string ReleaseIdentity { get; }

    bool TryResolve(string configDigest, out string canonicalConfigJson);
}

public sealed class ReleasePinnedIfcCanonicalConfigRegistry
    : IIfcCanonicalConfigRegistry
{
    private static readonly Regex ReleaseIdentityPattern = new(
        "^[A-Za-z0-9._+-]{1,128}$",
        RegexOptions.CultureInvariant);

    private readonly IReadOnlyDictionary<string, string> configurations;

    public ReleasePinnedIfcCanonicalConfigRegistry(
        string releaseIdentity,
        IReadOnlyDictionary<string, string> configurations)
    {
        if (string.IsNullOrWhiteSpace(releaseIdentity)
            || !ReleaseIdentityPattern.IsMatch(releaseIdentity))
        {
            throw new ArgumentException(
                "The canonical IFC config registry requires a safe, immutable release identity.",
                nameof(releaseIdentity));
        }

        ArgumentNullException.ThrowIfNull(configurations);
        if (configurations.Count == 0)
        {
            throw new ArgumentException(
                "At least one release-pinned canonical IFC config is required.",
                nameof(configurations));
        }

        var frozen = new Dictionary<string, string>(StringComparer.Ordinal);
        foreach ((string digest, string canonicalJson) in configurations)
        {
            WslIfcHostAdapter.RequireDigest(digest, nameof(configurations));
            ValidateCanonicalConfig(digest, canonicalJson);
            if (!frozen.TryAdd(digest, canonicalJson))
            {
                throw new ArgumentException(
                    "The canonical IFC config registry contains a duplicate digest.",
                    nameof(configurations));
            }
        }

        ReleaseIdentity = releaseIdentity;
        this.configurations = new ReadOnlyDictionary<string, string>(frozen);
    }

    public string ReleaseIdentity { get; }

    public bool TryResolve(
        string configDigest,
        out string canonicalConfigJson) =>
        configurations.TryGetValue(configDigest, out canonicalConfigJson!);

    internal static void ValidateCanonicalConfig(
        string expectedDigest,
        string canonicalJson)
    {
        if (canonicalJson is null)
        {
            throw new ArgumentNullException(nameof(canonicalJson));
        }

        byte[] encoded;
        try
        {
            encoded = WslIfcHostAdapter.StrictUtf8.GetBytes(canonicalJson);
        }
        catch (EncoderFallbackException error)
        {
            throw new ArgumentException(
                "Canonical IFC config JSON must be valid UTF-8.",
                nameof(canonicalJson),
                error);
        }

        if (encoded.Length is < 3 or > 32 * 1024
            || !canonicalJson.EndsWith('\n')
            || canonicalJson.Contains('\r'))
        {
            throw new ArgumentException(
                "Canonical IFC config JSON does not meet the frozen byte contract.",
                nameof(canonicalJson));
        }

        string actualDigest = Convert.ToHexString(SHA256.HashData(encoded))
            .ToLowerInvariant();
        if (!StringComparer.Ordinal.Equals(expectedDigest, actualDigest))
        {
            throw new ArgumentException(
                "Canonical IFC config JSON does not match its release-pinned digest.",
                nameof(canonicalJson));
        }

        using JsonDocument parsed = StrictJson.Parse(
            encoded,
            maximumDepth: 16,
            maximumEntries: 1024,
            context: "canonical IFC config");
        if (parsed.RootElement.ValueKind != JsonValueKind.Object)
        {
            throw new ArgumentException(
                "Canonical IFC config JSON must contain exactly one object.",
                nameof(canonicalJson));
        }
    }
}

public sealed class WslIfcHostAdapterOptions
{
    public string WslExecutablePath { get; init; } = string.Empty;

    public string DedicatedDistribution { get; init; } = string.Empty;

    public string PythonExecutablePath { get; init; } = "/usr/bin/python3";

    public string HelperPath { get; init; } = string.Empty;

    public string WorkspaceRoot { get; init; } = string.Empty;

    public string ContainerImage { get; init; } = string.Empty;

    public string WorkerBuildId { get; init; } = string.Empty;

    public string ArtifactStagingRoot { get; init; } = string.Empty;

    public TimeSpan HelperTimeout { get; init; } = TimeSpan.FromSeconds(30);

    public TimeSpan ConversionTimeout { get; init; } = TimeSpan.FromHours(2);

    public TimeSpan StatusPollInterval { get; init; } = TimeSpan.FromSeconds(1);

    public int MaximumStandardOutputBytes { get; init; } = 64 * 1024;

    public int MaximumStandardErrorBytes { get; init; } = 4 * 1024;
}

public sealed record WslIfcHostProcessInvocation(
    string FileName,
    IReadOnlyList<string> Arguments,
    IReadOnlyDictionary<string, string> EnvironmentVariables,
    TimeSpan Timeout,
    int MaximumStandardOutputBytes,
    int MaximumStandardErrorBytes);

public sealed record WslIfcHostProcessResult(
    int ExitCode,
    byte[] StandardOutput,
    byte[] StandardError);

public sealed record WslIfcHostStreamingResult(
    int ExitCode,
    byte[] StandardError);

public interface IWslIfcHostProcessRunner
{
    Task<WslIfcHostProcessResult> RunAsync(
        WslIfcHostProcessInvocation invocation,
        Func<Stream, CancellationToken, Task> writeStandardInput,
        CancellationToken cancellationToken);

    Task<WslIfcHostStreamingResult> RunStreamingOutputAsync(
        WslIfcHostProcessInvocation invocation,
        Func<Stream, CancellationToken, Task> writeStandardInput,
        Func<Stream, CancellationToken, Task> readStandardOutput,
        CancellationToken cancellationToken);
}

public sealed class ProcessWslIfcHostProcessRunner
    : IWslIfcHostProcessRunner
{
    public async Task<WslIfcHostProcessResult> RunAsync(
        WslIfcHostProcessInvocation invocation,
        Func<Stream, CancellationToken, Task> writeStandardInput,
        CancellationToken cancellationToken)
    {
        ArgumentNullException.ThrowIfNull(invocation);
        ArgumentNullException.ThrowIfNull(writeStandardInput);
        if (invocation.Timeout <= TimeSpan.Zero)
        {
            throw new ArgumentOutOfRangeException(nameof(invocation));
        }

        ProcessStartInfo startInfo = CreateStartInfo(invocation);

        using var process = new Process { StartInfo = startInfo };
        if (!process.Start())
        {
            throw new IOException("The fixed WSL helper process could not be started.");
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
                        process.StandardInput.BaseStream,
                        operation.Token).ConfigureAwait(false);
                    await process.StandardInput.BaseStream.FlushAsync(
                        operation.Token).ConfigureAwait(false);
                }
                finally
                {
                    process.StandardInput.Close();
                }
            },
            operation);
        Task<byte[]> stdoutTask = CancelOperationOnFailureAsync(
            () => ReadBoundedAsync(
                process.StandardOutput.BaseStream,
                invocation.MaximumStandardOutputBytes,
                operation.Token),
            operation);
        Task<byte[]> stderrTask = CancelOperationOnFailureAsync(
            () => ReadBoundedAsync(
                process.StandardError.BaseStream,
                invocation.MaximumStandardErrorBytes,
                operation.Token),
            operation);
        Task waitTask = process.WaitForExitAsync(operation.Token);
        try
        {
            await Task.WhenAll(
                writeTask,
                stdoutTask,
                stderrTask,
                waitTask).ConfigureAwait(false);
        }
        catch (OperationCanceledException) when (!cancellationToken.IsCancellationRequested)
        {
            await KillAndWaitAsync(process).ConfigureAwait(false);
            throw new TimeoutException(
                "The fixed WSL helper process exceeded its bounded timeout.");
        }
        catch
        {
            await KillAndWaitAsync(process).ConfigureAwait(false);
            throw;
        }

        return new WslIfcHostProcessResult(
            process.ExitCode,
            await stdoutTask.ConfigureAwait(false),
            await stderrTask.ConfigureAwait(false));
    }

    public async Task<WslIfcHostStreamingResult> RunStreamingOutputAsync(
        WslIfcHostProcessInvocation invocation,
        Func<Stream, CancellationToken, Task> writeStandardInput,
        Func<Stream, CancellationToken, Task> readStandardOutput,
        CancellationToken cancellationToken)
    {
        ArgumentNullException.ThrowIfNull(invocation);
        ArgumentNullException.ThrowIfNull(writeStandardInput);
        ArgumentNullException.ThrowIfNull(readStandardOutput);
        if (invocation.Timeout <= TimeSpan.Zero)
        {
            throw new ArgumentOutOfRangeException(nameof(invocation));
        }

        using var process = new Process
        {
            StartInfo = CreateStartInfo(invocation),
        };
        if (!process.Start())
        {
            throw new IOException("The fixed WSL helper process could not be started.");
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
                        process.StandardInput.BaseStream,
                        operation.Token).ConfigureAwait(false);
                    await process.StandardInput.BaseStream.FlushAsync(
                        operation.Token).ConfigureAwait(false);
                }
                finally
                {
                    process.StandardInput.Close();
                }
            },
            operation);
        Task outputTask = CancelOperationOnFailureAsync(
            () => readStandardOutput(
                process.StandardOutput.BaseStream,
                operation.Token),
            operation);
        Task<byte[]> stderrTask = CancelOperationOnFailureAsync(
            () => ReadBoundedAsync(
                process.StandardError.BaseStream,
                invocation.MaximumStandardErrorBytes,
                operation.Token),
            operation);
        Task waitTask = process.WaitForExitAsync(operation.Token);
        try
        {
            await Task.WhenAll(writeTask, outputTask, stderrTask, waitTask)
                .ConfigureAwait(false);
        }
        catch (OperationCanceledException) when (!cancellationToken.IsCancellationRequested)
        {
            await KillAndWaitAsync(process).ConfigureAwait(false);
            throw new TimeoutException(
                "The fixed WSL helper process exceeded its bounded timeout.");
        }
        catch
        {
            await KillAndWaitAsync(process).ConfigureAwait(false);
            throw;
        }

        return new WslIfcHostStreamingResult(
            process.ExitCode,
            await stderrTask.ConfigureAwait(false));
    }

    internal static ProcessStartInfo CreateStartInfo(
        WslIfcHostProcessInvocation invocation)
    {
        var startInfo = new ProcessStartInfo
        {
            FileName = invocation.FileName,
            WorkingDirectory = WslIfcHostAdapter.GetExecutableDirectory(
                invocation.FileName),
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardInput = true,
            RedirectStandardOutput = true,
            RedirectStandardError = true,
        };
        foreach (string argument in invocation.Arguments)
        {
            if (string.IsNullOrEmpty(argument) || argument.Any(char.IsControl))
            {
                throw new ArgumentException(
                    "WSL helper arguments contain an invalid value.",
                    nameof(invocation));
            }

            startInfo.ArgumentList.Add(argument);
        }

        startInfo.Environment.Clear();
        string windowsDirectory = WslIfcHostAdapter
            .GetWindowsDirectoryFromWslExecutable(invocation.FileName);
        startInfo.Environment.Add("SystemRoot", windowsDirectory);
        startInfo.Environment.Add("WINDIR", windowsDirectory);
        foreach ((string name, string value) in invocation.EnvironmentVariables)
        {
            if (string.IsNullOrEmpty(name)
                || name.Contains('=')
                || name.Any(char.IsControl)
                || name.Equals("SystemRoot", StringComparison.OrdinalIgnoreCase)
                || name.Equals("WINDIR", StringComparison.OrdinalIgnoreCase)
                || value.Any(character => character == '\0'))
            {
                throw new ArgumentException(
                    "WSL helper environment contains an invalid value.",
                    nameof(invocation));
            }

            startInfo.Environment.Add(name, value);
        }

        return startInfo;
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
        if (maximumBytes is < 1 or > 64 * 1024)
        {
            throw new ArgumentOutOfRangeException(nameof(maximumBytes));
        }

        using var output = new MemoryStream(Math.Min(maximumBytes, 4096));
        var buffer = new byte[4096];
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

    private static async Task KillAndWaitAsync(Process process)
    {
        try
        {
            if (!process.HasExited)
            {
                process.Kill(entireProcessTree: true);
            }
        }
        catch (InvalidOperationException)
        {
            return;
        }

        try
        {
            await process.WaitForExitAsync(CancellationToken.None)
                .ConfigureAwait(false);
        }
        catch (InvalidOperationException)
        {
            // The process exited between the two bounded containment checks.
        }
    }
}

public sealed class IfcHostOperationException : InvalidOperationException
{
    public IfcHostOperationException(string code, string message)
        : base($"WSL IFC helper rejected the operation ({code}): {message}")
    {
        Code = code;
    }

    public string Code { get; }
}

public sealed class IfcHostContainmentException : InvalidOperationException
{
    public IfcHostContainmentException(Exception containmentFailure)
        : base(
            "The WSL IFC operation failed and the detached workload could not be proven stopped.",
            containmentFailure)
    {
    }
}

public sealed class WslIfcHostAdapter : IIfcHostAdapter
{
    internal static readonly UTF8Encoding StrictUtf8 = new(
        encoderShouldEmitUTF8Identifier: false,
        throwOnInvalidBytes: true);

    private const string ProtocolVersion = "bim-wsl-ifc-helper/3";
    private const long MaximumSourceBytes = 1024L * 1024 * 1024;
    private const int SourceBufferBytes = 64 * 1024;
    private const string ProviderId = "THAT_OPEN_FRAGMENTS";
    private const string EngineVersion = "3.4.7";
    private const string WebIfcVersion = "0.0.77";

    private static readonly Regex DigestPattern = new(
        "^[0-9a-f]{64}$",
        RegexOptions.CultureInvariant);
    private static readonly Regex AttemptPattern = new(
        "^bimattempt_[0-9a-f]{64}$",
        RegexOptions.CultureInvariant);
    private static readonly Regex NodePattern = new(
        "^bimnode_[0-9a-f]{64}$",
        RegexOptions.CultureInvariant);
    private static readonly Regex JobPattern = new(
        "^bimjob_[0-9a-f]{64}$",
        RegexOptions.CultureInvariant);
    private static readonly Regex ModelPattern = new(
        "^bimmodel_[0-9a-f]{64}$",
        RegexOptions.CultureInvariant);
    private static readonly Regex DistributionPattern = new(
        "^[A-Za-z0-9._-]{1,64}$",
        RegexOptions.CultureInvariant);
    private static readonly Regex ImagePattern = new(
        "^[a-z0-9][a-z0-9./_-]{0,239}@sha256:[0-9a-f]{64}$",
        RegexOptions.CultureInvariant);
    private static readonly Regex WorkerBuildPattern = new(
        "^sha256:[0-9a-f]{64}$",
        RegexOptions.CultureInvariant);
    private static readonly Regex SafeErrorCodePattern = new(
        "^[A-Z][A-Z0-9_]{0,95}$",
        RegexOptions.CultureInvariant);

    private static readonly ArtifactContract[] ArtifactContracts =
    [
        new("FRAGMENTS_MODEL", "model.frag", "application/octet-stream", 768L * 1024 * 1024),
        new("PROPERTIES", "properties.json", "application/json", 128L * 1024 * 1024),
        new("RELATIONS", "relations.json", "application/json", 128L * 1024 * 1024),
        new("COMPONENT_INDEX", "component-index.json", "application/json", 128L * 1024 * 1024),
        new("MODEL_METADATA", "model-metadata.json", "application/json", 128L * 1024 * 1024),
        new("QUALITY_REPORT", "quality-report.json", "application/json", 128L * 1024 * 1024),
        new("THUMBNAIL_IMAGE", "thumbnail.png", "image/png", 32L * 1024 * 1024),
        new("PREVIEW_IMAGE", "preview.png", "image/png", 32L * 1024 * 1024),
        new("CANDIDATE_MANIFEST", "manifest.json", "application/json", 1024L * 1024),
    ];

    private readonly WslIfcHostAdapterOptions options;
    private readonly IIfcCanonicalConfigRegistry configRegistry;
    private readonly IWslIfcHostProcessRunner processRunner;
    private readonly TimeProvider timeProvider;
    private readonly string imageDigest;
    private readonly IReadOnlyList<string> fixedArguments;
    private readonly IReadOnlyDictionary<string, string> fixedEnvironment;

    public WslIfcHostAdapter(
        WslIfcHostAdapterOptions options,
        IIfcCanonicalConfigRegistry configRegistry)
        : this(
            options,
            configRegistry,
            new JobBackedWslIfcHostProcessRunner(),
            TimeProvider.System)
    {
    }

    public WslIfcHostAdapter(
        WorkerNodeOptions options,
        string workerBuildId,
        IIfcCanonicalConfigRegistry configRegistry)
        : this(ToAdapterOptions(options, workerBuildId), configRegistry)
    {
    }

    public WslIfcHostAdapter(
        WslIfcHostAdapterOptions options,
        IIfcCanonicalConfigRegistry configRegistry,
        IWslIfcHostProcessRunner processRunner,
        TimeProvider timeProvider)
    {
        this.options = ValidateOptions(options);
        this.configRegistry = configRegistry
            ?? throw new ArgumentNullException(nameof(configRegistry));
        this.processRunner = processRunner
            ?? throw new ArgumentNullException(nameof(processRunner));
        this.timeProvider = timeProvider
            ?? throw new ArgumentNullException(nameof(timeProvider));
        imageDigest = this.options.ContainerImage[
            (this.options.ContainerImage.LastIndexOf(
                "@sha256:",
                StringComparison.Ordinal) + "@sha256:".Length)..];
        fixedArguments = Array.AsReadOnly(
        new[]
        {
            "-d",
            this.options.DedicatedDistribution,
            "--",
            this.options.PythonExecutablePath,
            this.options.HelperPath,
        });
        fixedEnvironment = new ReadOnlyDictionary<string, string>(
            new Dictionary<string, string>(StringComparer.Ordinal)
            {
                ["WSLENV"] = "ZHUOYU_BIM_WSL_ROOT:ZHUOYU_BIM_IFC_IMAGE",
                ["ZHUOYU_BIM_WSL_ROOT"] = this.options.WorkspaceRoot,
                ["ZHUOYU_BIM_IFC_IMAGE"] = this.options.ContainerImage,
            });
    }

    public async Task<IfcHostAttempt> PrepareAndImportAsync(
        IfcHostAttempt attempt,
        string sourcePath,
        Stream source,
        CancellationToken cancellationToken)
    {
        IfcHostAttempt requested = ValidateAttempt(attempt, requireBinding: false);
        _ = ResolveCanonicalConfig(requested.ConfigDigest);
        ValidateSourcePath(sourcePath);
        ArgumentNullException.ThrowIfNull(source);
        if (!source.CanRead)
        {
            throw new ArgumentException(
                "The exact IFC source stream must be readable.",
                nameof(source));
        }

        JsonElement preparedResponse;
        try
        {
            preparedResponse = await InvokeAsync(
                "prepare",
                writer =>
                {
                    WriteUnboundIdentity(writer, requested);
                    writer.WriteString("modelHandle", requested.ModelHandle);
                    writer.WriteString("sourceSha256", requested.SourceSha256);
                    writer.WriteNumber("sourceSizeBytes", requested.SourceSizeBytes);
                    writer.WriteString("imageDigest", imageDigest);
                },
                binaryBody: null,
                cancellationToken).ConfigureAwait(false);
        }
        catch (Exception error)
        {
            MarkSafeFailureStage(
                error,
                "IFC_HELPER_PREPARE_PROTOCOL_FAILED");
            throw;
        }
        string expectedContainerName = ContainerNameFor(requested.AttemptHandle);
        var expectedBoundAttempt = requested with
        {
            MarkerDigest = ComputeMarkerDigest(requested, expectedContainerName),
            ContainerName = expectedContainerName,
        };
        BoundResult prepared;
        try
        {
            prepared = ParseBoundResult(
                preparedResponse,
                expectedBoundAttempt,
                "PREPARED",
                requireContainerName: true);
        }
        catch (Exception error)
        {
            MarkSafeFailureStage(
                error,
                "IFC_HELPER_PREPARE_RESULT_INVALID");
            throw;
        }
        var boundAttempt = expectedBoundAttempt with
        {
            MarkerDigest = prepared.MarkerDigest,
            ContainerName = prepared.ContainerName,
        };

        JsonElement importedResponse;
        try
        {
            importedResponse = await InvokeAsync(
                "import-source",
                writer =>
                {
                    WriteBoundIdentity(writer, boundAttempt);
                    writer.WriteString("sourceSha256", boundAttempt.SourceSha256);
                    writer.WriteNumber(
                        "sourceSizeBytes",
                        boundAttempt.SourceSizeBytes);
                },
                (destination, token) => CopyExactSourceAsync(
                    source,
                    destination,
                    boundAttempt,
                    token),
                cancellationToken).ConfigureAwait(false);
        }
        catch (Exception error)
        {
            MarkSafeFailureStage(
                error,
                "IFC_HELPER_IMPORT_PROTOCOL_FAILED");
            throw;
        }
        try
        {
            ParseImportResult(importedResponse, boundAttempt);
        }
        catch (Exception error)
        {
            MarkSafeFailureStage(
                error,
                "IFC_HELPER_IMPORT_RESULT_INVALID");
            throw;
        }
        return boundAttempt;
    }

    public async Task<IfcHostAttempt> RehydrateAndVerifyAsync(
        IfcHostAttempt persistedAttempt,
        CancellationToken cancellationToken)
    {
        IfcHostAttempt requested = ValidateAttempt(
            persistedAttempt,
            requireBinding: false,
            allowExistingBinding: true);
        string containerName = ContainerNameFor(requested.AttemptHandle);
        string markerDigest = ComputeMarkerDigest(requested, containerName);
        IfcHostAttempt rebound = requested with
        {
            MarkerDigest = markerDigest,
            ContainerName = containerName,
        };
        JsonElement statusResult = await InvokeAsync(
            "status",
            writer =>
            {
                WriteBoundIdentity(writer, rebound);
                WriteExpectedContainerProof(writer, rebound);
            },
            binaryBody: null,
            cancellationToken).ConfigureAwait(false);
        _ = ParseStatus(statusResult, rebound);
        return rebound;
    }

    public async Task<IfcHostAttempt> BindForCleanupAsync(
        IfcHostAttempt persistedAttempt,
        IfcHostCleanupAuthorizationDigest cleanupAuthorization,
        CancellationToken cancellationToken)
    {
        IfcHostAttempt requested = ValidateAttempt(
            persistedAttempt,
            requireBinding: false,
            allowExistingBinding: true);
        string containerName = ContainerNameFor(requested.AttemptHandle);
        string markerDigest = ComputeMarkerDigest(requested, containerName);
        IfcHostAttempt rebound = requested with
        {
            MarkerDigest = markerDigest,
            ContainerName = containerName,
        };
        string authorizationDigest = ValidateCleanupAuthorizationDigest(
            rebound,
            cleanupAuthorization);
        JsonElement result = await InvokeAsync(
            "bind-cleanup",
            writer =>
            {
                WriteBoundIdentity(writer, rebound);
                WriteExpectedContainerProof(writer, rebound);
                writer.WriteString(
                    "cleanupAuthorizationDigest",
                    authorizationDigest);
            },
            binaryBody: null,
            cancellationToken).ConfigureAwait(false);
        ParseCleanupBinding(result, rebound, authorizationDigest);
        return rebound;
    }

    public async Task<IfcArtifactPackage> ConvertAndExportAsync(
        IfcHostAttempt attempt,
        Func<IfcHostContainerProof, CancellationToken, Task> persistContainerProofAsync,
        CancellationToken cancellationToken)
    {
        IfcHostAttempt boundAttempt = ValidateAttempt(attempt, requireBinding: true);
        ArgumentNullException.ThrowIfNull(persistContainerProofAsync);
        string canonicalConfig = ResolveCanonicalConfig(boundAttempt.ConfigDigest);
        using var conversionTimeout = new CancellationTokenSource(
            options.ConversionTimeout);
        using var linked = CancellationTokenSource.CreateLinkedTokenSource(
            cancellationToken,
            conversionTimeout.Token);
        bool runMayHaveDetached = false;
        try
        {
            bool containerProofWasAlreadyPersisted =
                boundAttempt.ContainerSpecDigest is not null;
            bool conversionAlreadySucceeded = false;
            if (containerProofWasAlreadyPersisted)
            {
                JsonElement recoveredStatusResponse = await InvokeAsync(
                    "status",
                    writer =>
                    {
                        WriteBoundIdentity(writer, boundAttempt);
                        WriteExpectedContainerProof(writer, boundAttempt);
                    },
                    binaryBody: null,
                    linked.Token).ConfigureAwait(false);
                HostStatus recoveredStatus = ParseStatus(
                    recoveredStatusResponse,
                    boundAttempt);
                conversionAlreadySucceeded = StringComparer.Ordinal.Equals(
                    recoveredStatus.State,
                    "SUCCEEDED");
                if (StringComparer.Ordinal.Equals(recoveredStatus.State, "FAILED"))
                {
                    throw new IfcHostOperationException(
                        "CONVERSION_FAILED",
                        "The detached converter reached a failed terminal state.");
                }
                if (StringComparer.Ordinal.Equals(recoveredStatus.State, "CANCELED"))
                {
                    throw new IfcHostOperationException(
                        "CONVERSION_CANCELED",
                        "The detached converter was canceled before export.");
                }
            }

            if (!conversionAlreadySucceeded)
            {
                runMayHaveDetached = true;
                JsonElement runResponse = await InvokeAsync(
                    "run",
                    writer =>
                    {
                        WriteBoundIdentity(writer, boundAttempt);
                        WriteExpectedContainerProof(writer, boundAttempt);
                        WriteConfigBinding(writer, boundAttempt, canonicalConfig);
                    },
                    binaryBody: null,
                    linked.Token).ConfigureAwait(false);
                BoundResult run = containerProofWasAlreadyPersisted
                    ? ParseProofBoundRunResult(runResponse, boundAttempt)
                    : ParseBoundResult(
                        runResponse,
                        boundAttempt,
                        "CONTAINER_PROOF_PENDING",
                        requireContainerName: true,
                        requireContainerProof: true);
                IfcHostAttempt provedAttempt = boundAttempt with
                {
                    ContainerSpecDigest = run.ContainerSpecDigest,
                    ContainerIdDigest = run.ContainerIdDigest,
                };
                if (!containerProofWasAlreadyPersisted)
                {
                    await persistContainerProofAsync(
                        new IfcHostContainerProof(
                            provedAttempt.ContainerSpecDigest!,
                            provedAttempt.ContainerIdDigest!),
                        CancellationToken.None).ConfigureAwait(false);
                    boundAttempt = provedAttempt;

                    JsonElement startResponse = await InvokeAsync(
                        "run",
                        writer =>
                        {
                            WriteBoundIdentity(writer, boundAttempt);
                            WriteExpectedContainerProof(writer, boundAttempt);
                            WriteConfigBinding(writer, boundAttempt, canonicalConfig);
                        },
                        binaryBody: null,
                        linked.Token).ConfigureAwait(false);
                    _ = ParseProofBoundRunResult(startResponse, boundAttempt);
                }
                else
                {
                    boundAttempt = provedAttempt;
                }

                while (true)
                {
                    JsonElement statusResponse = await InvokeAsync(
                        "status",
                        writer =>
                        {
                            WriteBoundIdentity(writer, boundAttempt);
                            WriteExpectedContainerProof(writer, boundAttempt);
                        },
                        binaryBody: null,
                        linked.Token).ConfigureAwait(false);
                    HostStatus status = ParseStatus(statusResponse, boundAttempt);
                    if (StringComparer.Ordinal.Equals(status.State, "SUCCEEDED"))
                    {
                        runMayHaveDetached = false;
                        break;
                    }

                    if (StringComparer.Ordinal.Equals(status.State, "FAILED"))
                    {
                        runMayHaveDetached = false;
                        throw new IfcHostOperationException(
                            "CONVERSION_FAILED",
                            "The detached converter reached a failed terminal state.");
                    }

                    if (StringComparer.Ordinal.Equals(status.State, "CANCELED"))
                    {
                        runMayHaveDetached = false;
                        throw new IfcHostOperationException(
                            "CONVERSION_CANCELED",
                            "The detached converter was canceled before export.");
                    }

                    await Task.Delay(
                        options.StatusPollInterval,
                        timeProvider,
                        linked.Token).ConfigureAwait(false);
                }
            }

            JsonElement exportResponse = await InvokeAsync(
                "export-package",
                writer =>
                {
                    WriteBoundIdentity(writer, boundAttempt);
                    WriteExpectedContainerProof(writer, boundAttempt);
                    WriteConfigBinding(writer, boundAttempt, canonicalConfig);
                    writer.WriteString("providerId", ProviderId);
                    writer.WriteString("engineVersion", EngineVersion);
                    writer.WriteString("webIfcVersion", WebIfcVersion);
                    writer.WriteString(
                        "workerBuildId",
                        this.options.WorkerBuildId);
                },
                binaryBody: null,
                linked.Token).ConfigureAwait(false);
            IfcArtifactPackage inventory = ParsePackage(
                exportResponse,
                boundAttempt);
            return await ExportMembersAsync(
                boundAttempt,
                inventory,
                linked.Token).ConfigureAwait(false);
        }
        catch (TimeoutException error) when (runMayHaveDetached)
        {
            await ContainAfterFailureAsync(boundAttempt).ConfigureAwait(false);
            throw new TimeoutException(
                "The WSL IFC conversion exceeded a bounded helper operation timeout.",
                error);
        }
        catch (OperationCanceledException) when (runMayHaveDetached)
        {
            bool callerCanceled = cancellationToken.IsCancellationRequested;
            await ContainAfterFailureAsync(boundAttempt).ConfigureAwait(false);
            if (callerCanceled)
            {
                throw;
            }

            throw new TimeoutException(
                "The WSL IFC conversion exceeded its release-pinned conversion timeout.");
        }
        catch (Exception) when (runMayHaveDetached)
        {
            await ContainAfterFailureAsync(boundAttempt).ConfigureAwait(false);
            throw;
        }
    }

    public async Task CancelAndConfirmStoppedAsync(
        IfcHostAttempt attempt,
        CancellationToken cancellationToken)
    {
        _ = cancellationToken;
        IfcHostAttempt bound = ValidateAttempt(attempt, requireBinding: true);
        using var containment = CreateContainmentTokenSource();
        await CancelAndConfirmStoppedCoreAsync(
            bound,
            containment.Token).ConfigureAwait(false);
    }

    public async Task QuarantineAndDeleteAsync(
        IfcHostAttempt attempt,
        IfcHostCleanupAuthorization cleanupAuthorization,
        CancellationToken cancellationToken)
    {
        IfcHostAttempt boundAttempt = ValidateAttempt(attempt, requireBinding: true);
        string cleanupAuthorizationDigest = ValidateCleanupAuthorization(
            boundAttempt,
            cleanupAuthorization);
        var digestAuthorization = new IfcHostCleanupAuthorizationDigest(
            cleanupAuthorization.Binding,
            RequireJobHandle(boundAttempt.JobHandle),
            cleanupAuthorizationDigest,
            cleanupAuthorization.TerminalStatus,
            cleanupAuthorization.PublicationHandle,
            cleanupAuthorization.BatchHandle,
            cleanupAuthorization.ArtifactSetDigest,
            cleanupAuthorization.IssuedAt,
            cleanupAuthorization.ExpiresAt);
        _ = await QuarantineAndDeleteAsync(
            boundAttempt,
            digestAuthorization,
            cancellationToken).ConfigureAwait(false);
    }

    public async Task<IfcHostDeletionReceiptIdentity> QuarantineAndDeleteAsync(
        IfcHostAttempt attempt,
        IfcHostCleanupAuthorizationDigest cleanupAuthorization,
        CancellationToken cancellationToken)
    {
        IfcHostAttempt boundAttempt = ValidateAttempt(attempt, requireBinding: true);
        string cleanupAuthorizationDigest = ValidateCleanupAuthorizationDigest(
            boundAttempt,
            cleanupAuthorization);
        string tombstoneDigest = ComputeDeletionTombstoneDigest(
            boundAttempt,
            cleanupAuthorization.JobHandle,
            cleanupAuthorizationDigest);
        var receiptIdentity = new IfcHostDeletionReceiptIdentity(
            boundAttempt.NodeId!,
            cleanupAuthorization.JobHandle,
            boundAttempt.AttemptHandle,
            boundAttempt.LeaseEpoch,
            boundAttempt.FencingTokenDigest,
            boundAttempt.MarkerDigest!,
            cleanupAuthorizationDigest,
            tombstoneDigest);
        IfcHostDeletionReceipt existing = await QueryDeletionReceiptAsync(
            receiptIdentity,
            cancellationToken).ConfigureAwait(false);
        if (existing.State is IfcHostDeletionReceiptState.DELETED
            or IfcHostDeletionReceiptState.ACKNOWLEDGED)
        {
            return receiptIdentity;
        }
        if (existing.State == IfcHostDeletionReceiptState.DELETE_PENDING)
        {
            await DeleteWithReplayAsync(
                receiptIdentity,
                cancellationToken).ConfigureAwait(false);
            return receiptIdentity;
        }
        if (existing.State != IfcHostDeletionReceiptState.MISSING)
        {
            throw new InvalidDataException(
                "The WSL IFC helper returned an unsupported cleanup recovery state.");
        }

        JsonElement quarantined = await InvokeAsync(
            "quarantine",
            writer =>
            {
                WriteBoundIdentity(writer, boundAttempt);
                WriteExpectedContainerProof(writer, boundAttempt);
                writer.WriteString(
                    "cleanupAuthorizationDigest",
                    cleanupAuthorizationDigest);
            },
            binaryBody: null,
            cancellationToken).ConfigureAwait(false);
        ParseCleanupResult(
            quarantined,
            boundAttempt,
            cleanupAuthorizationDigest,
            "QUARANTINED");
        await DeleteWithReplayAsync(
            receiptIdentity,
            cancellationToken).ConfigureAwait(false);
        return receiptIdentity;
    }

    public async Task<IfcHostDeletionReceipt> QueryDeletionReceiptAsync(
        IfcHostDeletionReceiptIdentity identity,
        CancellationToken cancellationToken)
    {
        IfcHostDeletionReceiptIdentity bound = ValidateDeletionReceiptIdentity(identity);
        JsonElement result = await InvokeAsync(
            "deletion-receipt",
            writer => WriteDeletionReceiptIdentity(writer, bound),
            binaryBody: null,
            cancellationToken).ConfigureAwait(false);
        return ParseDeletionReceipt(result, bound, acknowledgementExpected: false);
    }

    public async Task<IfcHostDeletionReceipt> AcknowledgeDeletionReceiptAsync(
        IfcHostDeletionReceiptIdentity identity,
        string dataHubAcknowledgementDigest,
        CancellationToken cancellationToken)
    {
        IfcHostDeletionReceiptIdentity bound = ValidateDeletionReceiptIdentity(identity);
        RequireDigest(dataHubAcknowledgementDigest, nameof(dataHubAcknowledgementDigest));
        JsonElement result = await InvokeAsync(
            "acknowledge-deletion",
            writer =>
            {
                WriteDeletionReceiptIdentity(writer, bound);
                writer.WriteString(
                    "dataHubAcknowledgementDigest",
                    dataHubAcknowledgementDigest);
            },
            binaryBody: null,
            cancellationToken).ConfigureAwait(false);
        IfcHostDeletionReceipt receipt = ParseDeletionReceipt(
            result,
            bound,
            acknowledgementExpected: true);
        if (!StringComparer.Ordinal.Equals(
                receipt.DataHubAcknowledgementDigest,
                dataHubAcknowledgementDigest))
        {
            throw new InvalidDataException(
                "The deletion acknowledgement digest drifted.");
        }
        return receipt;
    }

    internal static void RequireDigest(string? value, string parameterName)
    {
        if (value is null || !DigestPattern.IsMatch(value))
        {
            throw new ArgumentException(
                $"{parameterName} must be a lowercase SHA-256 digest.",
                parameterName);
        }
    }

    internal static string GetExecutableDirectory(string executablePath)
    {
        string normalized = executablePath.Replace('\\', '/');
        int separator = normalized.LastIndexOf('/');
        if (separator <= 0)
        {
            throw new ArgumentException(
                "The fixed WSL executable must have an absolute parent directory.",
                nameof(executablePath));
        }

        return executablePath[..separator];
    }

    internal static string GetWindowsDirectoryFromWslExecutable(
        string executablePath)
    {
        string executableDirectory = GetExecutableDirectory(executablePath);
        string normalizedDirectory = executableDirectory.Replace('\\', '/');
        int parentSeparator = normalizedDirectory.LastIndexOf('/');
        if (parentSeparator <= 2)
        {
            throw new ArgumentException(
                "The fixed WSL executable must remain under the Windows directory.",
                nameof(executablePath));
        }

        return executableDirectory[..parentSeparator];
    }

    private static WslIfcHostAdapterOptions ToAdapterOptions(
        WorkerNodeOptions options,
        string workerBuildId)
    {
        ArgumentNullException.ThrowIfNull(options);
        return new WslIfcHostAdapterOptions
        {
            WslExecutablePath = options.WslExecutablePath ?? string.Empty,
            DedicatedDistribution = options.DedicatedWslDistribution ?? string.Empty,
            PythonExecutablePath = options.WslPythonExecutablePath ?? string.Empty,
            HelperPath = options.IfcHelperPath ?? string.Empty,
            WorkspaceRoot = options.WslWorkspaceRoot ?? string.Empty,
            ContainerImage = options.IfcContainerImage ?? string.Empty,
            WorkerBuildId = workerBuildId,
            ArtifactStagingRoot = string.IsNullOrWhiteSpace(options.WorkspaceRoot)
                ? string.Empty
                : Path.Combine(options.WorkspaceRoot, "ifc-artifacts"),
            HelperTimeout = TimeSpan.FromSeconds(
                options.CapabilityCommandTimeoutSeconds),
        };
    }

    private static WslIfcHostAdapterOptions ValidateOptions(
        WslIfcHostAdapterOptions options)
    {
        ArgumentNullException.ThrowIfNull(options);
        string normalizedExecutable = options.WslExecutablePath.Replace('\\', '/');
        bool absoluteWindowsPath = Regex.IsMatch(
            normalizedExecutable,
            "^[A-Za-z]:/[^\\0]+$",
            RegexOptions.CultureInvariant);
        bool absolutePlatformPath = Path.IsPathFullyQualified(
            options.WslExecutablePath);
        if ((!absoluteWindowsPath && !absolutePlatformPath)
            || !normalizedExecutable.EndsWith(
                "/wsl.exe",
                StringComparison.OrdinalIgnoreCase)
            || options.WslExecutablePath.Any(char.IsControl))
        {
            throw new ArgumentException(
                "WslExecutablePath must be a fixed absolute wsl.exe path.",
                nameof(options));
        }

        if (!DistributionPattern.IsMatch(options.DedicatedDistribution))
        {
            throw new ArgumentException(
                "DedicatedDistribution must be one fixed safe WSL distribution name.",
                nameof(options));
        }

        ValidateLinuxPath(options.PythonExecutablePath, "PythonExecutablePath");
        ValidateLinuxPath(options.HelperPath, "HelperPath");
        ValidateLinuxPath(options.WorkspaceRoot, "WorkspaceRoot");
        string artifactRoot = ValidateLocalArtifactRoot(
            options.ArtifactStagingRoot);
        if (!ImagePattern.IsMatch(options.ContainerImage))
        {
            throw new ArgumentException(
                "ContainerImage must be a fixed digest-pinned image reference.",
                nameof(options));
        }
        if (!WorkerBuildPattern.IsMatch(options.WorkerBuildId))
        {
            throw new ArgumentException(
                "WorkerBuildId must be an immutable sha256 worker fingerprint.",
                nameof(options));
        }

        if (options.HelperTimeout < TimeSpan.FromSeconds(1)
            || options.HelperTimeout > TimeSpan.FromMinutes(2)
            || options.ConversionTimeout < TimeSpan.FromSeconds(1)
            || options.ConversionTimeout > TimeSpan.FromHours(24)
            || options.StatusPollInterval < TimeSpan.Zero
            || options.StatusPollInterval > TimeSpan.FromSeconds(30))
        {
            throw new ArgumentOutOfRangeException(
                nameof(options),
                "WSL helper timeout values are outside their fixed limits.");
        }

        if (options.MaximumStandardOutputBytes is < 4096 or > 64 * 1024
            || options.MaximumStandardErrorBytes is < 256 or > 16 * 1024)
        {
            throw new ArgumentOutOfRangeException(
                nameof(options),
                "WSL helper output limits are outside their fixed limits.");
        }

        return new WslIfcHostAdapterOptions
        {
            WslExecutablePath = options.WslExecutablePath,
            DedicatedDistribution = options.DedicatedDistribution,
            PythonExecutablePath = options.PythonExecutablePath,
            HelperPath = options.HelperPath,
            WorkspaceRoot = options.WorkspaceRoot,
            ContainerImage = options.ContainerImage,
            WorkerBuildId = options.WorkerBuildId,
            ArtifactStagingRoot = artifactRoot,
            HelperTimeout = options.HelperTimeout,
            ConversionTimeout = options.ConversionTimeout,
            StatusPollInterval = options.StatusPollInterval,
            MaximumStandardOutputBytes = options.MaximumStandardOutputBytes,
            MaximumStandardErrorBytes = options.MaximumStandardErrorBytes,
        };
    }

    private static void ValidateLinuxPath(string value, string parameterName)
    {
        if (string.IsNullOrWhiteSpace(value)
            || !value.StartsWith('/')
            || value.StartsWith("/mnt/", StringComparison.Ordinal)
            || value.Contains("..", StringComparison.Ordinal)
            || value.Any(char.IsControl)
            || value.Any(char.IsWhiteSpace))
        {
            throw new ArgumentException(
                $"{parameterName} must be one fixed absolute WSL path outside /mnt.",
                parameterName);
        }
    }

    private static string ValidateLocalArtifactRoot(string value)
    {
        if (string.IsNullOrWhiteSpace(value)
            || value.Any(char.IsControl)
            || value.StartsWith("\\\\", StringComparison.Ordinal)
            || value.StartsWith("//", StringComparison.Ordinal)
            || value.Contains("\\\\wsl$", StringComparison.OrdinalIgnoreCase))
        {
            throw new ArgumentException(
                "ArtifactStagingRoot must be one local absolute Windows directory.",
                nameof(WslIfcHostAdapterOptions.ArtifactStagingRoot));
        }

        string normalized = value.Replace('\\', '/');
        bool windowsAbsolute = Regex.IsMatch(
            normalized,
            "^[A-Za-z]:/[^\\0]+$",
            RegexOptions.CultureInvariant);
        if (!windowsAbsolute && !Path.IsPathFullyQualified(value))
        {
            throw new ArgumentException(
                "ArtifactStagingRoot must be one local absolute Windows directory.",
                nameof(WslIfcHostAdapterOptions.ArtifactStagingRoot));
        }

        return Path.GetFullPath(value);
    }

    private static void ValidateSourcePath(string sourcePath)
    {
        if (string.IsNullOrWhiteSpace(sourcePath)
            || sourcePath.Any(char.IsControl)
            || sourcePath.StartsWith("\\\\", StringComparison.Ordinal)
            || sourcePath.StartsWith("//", StringComparison.Ordinal))
        {
            throw new ArgumentException(
                "sourcePath must identify one local absolute source without control characters.",
                nameof(sourcePath));
        }

        string normalized = sourcePath.Replace('\\', '/');
        bool windowsAbsolute = Regex.IsMatch(
            normalized,
            "^[A-Za-z]:/[^\\0]+$",
            RegexOptions.CultureInvariant);
        if (!windowsAbsolute && !Path.IsPathFullyQualified(sourcePath))
        {
            throw new ArgumentException(
                "sourcePath must identify one local absolute source.",
                nameof(sourcePath));
        }
    }

    private static IfcHostAttempt ValidateAttempt(
        IfcHostAttempt attempt,
        bool requireBinding,
        bool allowExistingBinding = false)
    {
        ArgumentNullException.ThrowIfNull(attempt);
        if (attempt.NodeId is null || !NodePattern.IsMatch(attempt.NodeId))
        {
            throw new ArgumentException(
                "NodeId must be one opaque worker node identity.",
                nameof(attempt));
        }
        if (!AttemptPattern.IsMatch(attempt.AttemptHandle))
        {
            throw new ArgumentException(
                "AttemptHandle must be one opaque attempt identity.",
                nameof(attempt));
        }
        if (!ModelPattern.IsMatch(attempt.ModelHandle))
        {
            throw new ArgumentException(
                "ModelHandle must be one opaque logical model identity.",
                nameof(attempt));
        }

        if (attempt.LeaseEpoch is < 1 or > 9_007_199_254_740_991)
        {
            throw new ArgumentOutOfRangeException(
                nameof(attempt),
                "LeaseEpoch must be a positive safe integer.");
        }

        RequireDigest(attempt.FencingTokenDigest, nameof(attempt));
        RequireDigest(attempt.SourceSha256, nameof(attempt));
        RequireDigest(attempt.ConfigDigest, nameof(attempt));
        bool hasContainerSpecDigest = attempt.ContainerSpecDigest is not null;
        bool hasContainerIdDigest = attempt.ContainerIdDigest is not null;
        if (hasContainerSpecDigest != hasContainerIdDigest)
        {
            throw new ArgumentException(
                "Container proof must contain both digests or neither digest.",
                nameof(attempt));
        }
        if (hasContainerSpecDigest)
        {
            RequireDigest(attempt.ContainerSpecDigest, nameof(attempt));
            RequireDigest(attempt.ContainerIdDigest, nameof(attempt));
        }
        if (attempt.SourceSizeBytes is < 1 or > MaximumSourceBytes)
        {
            throw new ArgumentOutOfRangeException(
                nameof(attempt),
                "SourceSizeBytes must fit the fixed IFC source limit.");
        }

        bool hasMarkerDigest = attempt.MarkerDigest is not null;
        bool hasContainerName = attempt.ContainerName is not null;
        if (requireBinding || hasMarkerDigest || hasContainerName)
        {
            if (!requireBinding
                && (!allowExistingBinding
                    || hasMarkerDigest != hasContainerName))
            {
                throw new ArgumentException(
                    "An unprepared attempt cannot carry a partial host binding.",
                    nameof(attempt));
            }
            RequireDigest(attempt.MarkerDigest, nameof(attempt));
            string expectedContainer = ContainerNameFor(attempt.AttemptHandle);
            if (!StringComparer.Ordinal.Equals(
                    attempt.ContainerName,
                    expectedContainer))
            {
                throw new ArgumentException(
                    "ContainerName does not match the immutable attempt identity.",
                    nameof(attempt));
            }
        }
        return attempt;
    }

    private string ValidateCleanupAuthorization(
        IfcHostAttempt attempt,
        IfcHostCleanupAuthorization authorization)
    {
        ArgumentNullException.ThrowIfNull(authorization);
        WorkerBinding binding = authorization.Binding;
        if (!StringComparer.Ordinal.Equals(binding.NodeId, attempt.NodeId)
            || !StringComparer.Ordinal.Equals(
                binding.AttemptHandle,
                attempt.AttemptHandle)
            || binding.LeaseEpoch != attempt.LeaseEpoch
            || !StringComparer.Ordinal.Equals(
                binding.FencingTokenDigest,
                attempt.FencingTokenDigest))
        {
            throw new InvalidOperationException(
                "The server cleanup authorization does not match the exact worker binding.");
        }

        DateTimeOffset now = timeProvider.GetUtcNow();
        if (authorization.ExpiresAt <= now
            || authorization.IssuedAt > now.AddMinutes(1))
        {
            throw new InvalidOperationException(
                "The server cleanup authorization is expired or not yet valid.");
        }

        bool succeeded = authorization.TerminalStatus
            == ServerAttemptStatus.SUCCEEDED;
        if (succeeded != (authorization.PublicationHandle is not null)
            || succeeded != (authorization.BatchHandle is not null)
            || succeeded != (authorization.ArtifactSetDigest is not null))
        {
            throw new InvalidOperationException(
                "The server cleanup authorization has an invalid publication binding.");
        }

        if (!succeeded
            && authorization.TerminalStatus is not (
                ServerAttemptStatus.RETRYABLE_FAILED
                    or ServerAttemptStatus.FINAL_FAILED
                    or ServerAttemptStatus.CANCELED))
        {
            throw new InvalidOperationException(
                "The server cleanup authorization is not terminal.");
        }

        string canonical = string.Join(
            "\n",
            "bim-wsl-cleanup-authorization/1",
            binding.NodeId,
            binding.AttemptHandle,
            binding.LeaseEpoch.ToString(
                System.Globalization.CultureInfo.InvariantCulture),
            binding.FencingTokenDigest,
            authorization.AuthorizationHandle,
            authorization.CleanupCredential,
            authorization.TerminalStatus.ToString(),
            authorization.PublicationHandle ?? "-",
            authorization.BatchHandle ?? "-",
            authorization.ArtifactSetDigest ?? "-",
            authorization.IssuedAt.ToUnixTimeMilliseconds().ToString(
                System.Globalization.CultureInfo.InvariantCulture),
            authorization.ExpiresAt.ToUnixTimeMilliseconds().ToString(
                System.Globalization.CultureInfo.InvariantCulture));
        return Convert.ToHexString(
                SHA256.HashData(StrictUtf8.GetBytes(canonical)))
            .ToLowerInvariant();
    }

    private string ValidateCleanupAuthorizationDigest(
        IfcHostAttempt attempt,
        IfcHostCleanupAuthorizationDigest authorization)
    {
        ArgumentNullException.ThrowIfNull(authorization);
        WorkerBinding binding = authorization.Binding
            ?? throw new InvalidOperationException(
                "The structured cleanup authorization requires one worker binding.");
        if (!StringComparer.Ordinal.Equals(binding.NodeId, attempt.NodeId)
            || !StringComparer.Ordinal.Equals(binding.AttemptHandle, attempt.AttemptHandle)
            || binding.LeaseEpoch != attempt.LeaseEpoch
            || !StringComparer.Ordinal.Equals(
                binding.FencingTokenDigest,
                attempt.FencingTokenDigest)
            || !StringComparer.Ordinal.Equals(
                RequireJobHandle(authorization.JobHandle),
                RequireJobHandle(attempt.JobHandle)))
        {
            throw new InvalidOperationException(
                "The structured cleanup authorization does not match the exact worker binding.");
        }
        RequireDigest(authorization.AuthorizationDigest, nameof(authorization));
        if (authorization.ExpiresAt <= authorization.IssuedAt)
        {
            throw new InvalidOperationException(
                "The persisted cleanup authorization has an invalid validity window.");
        }
        bool succeeded = authorization.TerminalStatus == ServerAttemptStatus.SUCCEEDED;
        if (succeeded != (authorization.PublicationHandle is not null)
            || succeeded != (authorization.BatchHandle is not null)
            || succeeded != (authorization.ArtifactSetDigest is not null)
            || (!succeeded
                && authorization.TerminalStatus is not (
                    ServerAttemptStatus.RETRYABLE_FAILED
                        or ServerAttemptStatus.FINAL_FAILED
                        or ServerAttemptStatus.CANCELED)))
        {
            throw new InvalidOperationException(
                "The structured cleanup authorization has an invalid terminal binding.");
        }
        return authorization.AuthorizationDigest;
    }

    private static string RequireJobHandle(string? value)
    {
        if (value is null || !JobPattern.IsMatch(value))
        {
            throw new InvalidOperationException(
                "The exact host attempt requires one opaque job identity for cleanup receipts.");
        }
        return value;
    }

    private static IfcHostDeletionReceiptIdentity ValidateDeletionReceiptIdentity(
        IfcHostDeletionReceiptIdentity identity)
    {
        ArgumentNullException.ThrowIfNull(identity);
        if (!NodePattern.IsMatch(identity.NodeId)
            || !JobPattern.IsMatch(identity.JobHandle)
            || !AttemptPattern.IsMatch(identity.AttemptHandle)
            || identity.LeaseEpoch is < 1 or > 9_007_199_254_740_991)
        {
            throw new ArgumentException(
                "The deletion receipt identity contains an invalid opaque binding.",
                nameof(identity));
        }
        RequireDigest(identity.FencingTokenDigest, nameof(identity));
        RequireDigest(identity.MarkerDigest, nameof(identity));
        RequireDigest(identity.CleanupAuthorizationDigest, nameof(identity));
        RequireDigest(identity.DeletionTombstoneDigest, nameof(identity));
        return identity;
    }

    private static string ComputeDeletionTombstoneDigest(
        IfcHostAttempt attempt,
        string jobHandle,
        string cleanupAuthorizationDigest)
    {
        string canonical = string.Join(
            "\n",
            "bim-wsl-deletion-tombstone/1",
            attempt.NodeId,
            jobHandle,
            attempt.AttemptHandle,
            attempt.LeaseEpoch.ToString(
                System.Globalization.CultureInfo.InvariantCulture),
            attempt.FencingTokenDigest,
            attempt.MarkerDigest,
            cleanupAuthorizationDigest);
        return Convert.ToHexString(
                SHA256.HashData(StrictUtf8.GetBytes(canonical)))
            .ToLowerInvariant();
    }

    private string ComputeMarkerDigest(
        IfcHostAttempt attempt,
        string containerName)
    {
        var output = new ArrayBufferWriter<byte>(512);
        using (var writer = new Utf8JsonWriter(output))
        {
            // Python helper hashes sorted compact JSON.  Keep this key order
            // byte-for-byte identical so restart recovery can reconstruct the
            // binding without persisting a host-generated secret.
            writer.WriteStartObject();
            writer.WriteString("attemptHandle", attempt.AttemptHandle);
            writer.WriteString("containerName", containerName);
            writer.WriteString("fencingTokenDigest", attempt.FencingTokenDigest);
            writer.WriteString("imageDigest", imageDigest);
            writer.WriteString(
                "inputVolumeName",
                InputVolumeNameFor(attempt.AttemptHandle));
            writer.WriteNumber("leaseEpoch", attempt.LeaseEpoch);
            writer.WriteString("modelHandle", attempt.ModelHandle);
            writer.WriteString(
                "outputVolumeName",
                OutputVolumeNameFor(attempt.AttemptHandle));
            writer.WriteString("protocolVersion", ProtocolVersion);
            writer.WriteString("sourceSha256", attempt.SourceSha256);
            writer.WriteNumber("sourceSizeBytes", attempt.SourceSizeBytes);
            writer.WriteString(
                "stagingContainerName",
                StagingContainerNameFor(attempt.AttemptHandle));
            writer.WriteEndObject();
        }
        return Convert.ToHexString(SHA256.HashData(output.WrittenSpan))
            .ToLowerInvariant();
    }

    private static string ContainerNameFor(string attemptHandle) =>
        "zhuoyu-bim-ifc-"
        + attemptHandle["bimattempt_".Length..][..24];

    private static string StagingContainerNameFor(string attemptHandle) =>
        "zhuoyu-bim-ifc-stage-"
        + attemptHandle["bimattempt_".Length..][..32];

    private static string InputVolumeNameFor(string attemptHandle) =>
        "zhuoyu-bim-ifc-input-"
        + attemptHandle["bimattempt_".Length..][..32];

    private static string OutputVolumeNameFor(string attemptHandle) =>
        "zhuoyu-bim-ifc-output-"
        + attemptHandle["bimattempt_".Length..][..32];

    private async Task DeleteWithReplayAsync(
        IfcHostDeletionReceiptIdentity identity,
        CancellationToken cancellationToken)
    {
        for (int invocation = 0; invocation < 2; invocation++)
        {
            try
            {
                JsonElement deleted = await InvokeAsync(
                    "delete",
                    writer =>
                    {
                        WriteDeletionReceiptIdentity(writer, identity);
                    },
                    binaryBody: null,
                    cancellationToken).ConfigureAwait(false);
                ParseDeleteResult(
                    deleted,
                    identity);
                return;
            }
            catch (Exception error) when (
                invocation == 0
                && error is IOException or InvalidDataException or TimeoutException)
            {
                // The helper may have deleted the workspace before its response was
                // observed. One exact replay must resolve against the durable WSL
                // tombstone; an arbitrary retry cannot authorize another deletion.
            }
        }

        throw new InvalidOperationException(
            "The exact deletion replay did not reach a terminal response.");
    }

    private string ResolveCanonicalConfig(string configDigest)
    {
        if (!configRegistry.TryResolve(configDigest, out string canonicalJson))
        {
            throw new InvalidOperationException(
                "execution.configDigest is not present in the release-pinned local canonical config registry.");
        }

        ReleasePinnedIfcCanonicalConfigRegistry.ValidateCanonicalConfig(
            configDigest,
            canonicalJson);
        return canonicalJson;
    }

    private async Task CancelAndConfirmStoppedCoreAsync(
        IfcHostAttempt attempt,
        CancellationToken cancellationToken)
    {
        JsonElement canceled = await InvokeAsync(
            "cancel",
            writer =>
            {
                WriteBoundIdentity(writer, attempt);
                WriteExpectedContainerProof(writer, attempt);
            },
            binaryBody: null,
            cancellationToken).ConfigureAwait(false);
        _ = ParseBoundResult(
            canceled,
            attempt,
            "CANCELED",
            requireContainerName: true);

        JsonElement confirmed = await InvokeAsync(
            "status",
            writer =>
            {
                WriteBoundIdentity(writer, attempt);
                WriteExpectedContainerProof(writer, attempt);
            },
            binaryBody: null,
            cancellationToken).ConfigureAwait(false);
        HostStatus status = ParseStatus(confirmed, attempt);
        if (!StringComparer.Ordinal.Equals(status.State, "CANCELED"))
        {
            throw new InvalidDataException(
                "The exact detached WSL workload is not stopped.");
        }
    }

    private async Task ContainAfterFailureAsync(IfcHostAttempt attempt)
    {
        using var containment = CreateContainmentTokenSource();
        try
        {
            await CancelAndConfirmStoppedCoreAsync(
                attempt,
                containment.Token).ConfigureAwait(false);
        }
        catch (Exception error) when (
            error is IOException
                or InvalidDataException
                or InvalidOperationException
                or OperationCanceledException
                or TimeoutException)
        {
            throw new IfcHostContainmentException(error);
        }
    }

    private CancellationTokenSource CreateContainmentTokenSource() =>
        new(TimeSpan.FromTicks(checked(options.HelperTimeout.Ticks * 3)));

    private async Task<IfcArtifactPackage> ExportMembersAsync(
        IfcHostAttempt attempt,
        IfcArtifactPackage inventory,
        CancellationToken cancellationToken)
    {
        string attemptRoot = Path.Combine(
            options.ArtifactStagingRoot,
            attempt.AttemptHandle,
            attempt.MarkerDigest!);
        using BoundArtifactStagingDirectory staging =
            BoundArtifactStagingDirectory.Acquire(
                options.ArtifactStagingRoot,
                attempt.AttemptHandle,
                attempt.MarkerDigest!);
        staging.VerifyStillBound();

        var exported = new List<IfcArtifactPackageMember>(
            inventory.Members.Count);
        foreach (IfcArtifactPackageMember member in inventory.Members)
        {
            string destination = Path.Combine(attemptRoot, member.RelativePath);
            await ExportMemberAsync(
                attempt,
                member,
                destination,
                staging,
                cancellationToken).ConfigureAwait(false);
            exported.Add(member with { LocalPath = destination });
        }

        return inventory with { Members = exported.AsReadOnly() };
    }

    private async Task ExportMemberAsync(
        IfcHostAttempt attempt,
        IfcArtifactPackageMember member,
        string destination,
        BoundArtifactStagingDirectory staging,
        CancellationToken cancellationToken)
    {
        staging.VerifyMemberPath(destination, member.RelativePath);
        if (!StringComparer.Ordinal.Equals(
                Path.GetFileName(destination),
                member.RelativePath))
        {
            throw new InvalidDataException(
                "The artifact destination escaped its bound attempt directory.");
        }

        if (File.Exists(destination))
        {
            await VerifyExistingMemberAsync(
                destination,
                member,
                cancellationToken).ConfigureAwait(false);
            return;
        }

        string partial = destination + ".part";
        if (File.Exists(partial))
        {
            throw new InvalidDataException(
                "A bound artifact staging file already exists.");
        }

        try
        {
            staging.VerifyStillBound();
            await using var output = new FileStream(
                partial,
                FileMode.CreateNew,
                FileAccess.Write,
                FileShare.None,
                SourceBufferBytes,
                FileOptions.Asynchronous | FileOptions.WriteThrough);
            await InvokeBinaryOutputAsync(
                "export-member",
                writer =>
                {
                    WriteBoundIdentity(writer, attempt);
                    WriteExpectedContainerProof(writer, attempt);
                    writer.WriteString("slot", member.UploadSlot);
                    writer.WriteString("fileName", member.RelativePath);
                    writer.WriteNumber("expectedSizeBytes", member.SizeBytes);
                    writer.WriteString("expectedSha256", member.Sha256);
                },
                (source, token) => CopyExactMemberAsync(
                    source,
                    output,
                    member,
                    token),
                cancellationToken).ConfigureAwait(false);
            output.Flush(flushToDisk: true);
            output.Close();
            staging.VerifyStillBound();
            File.Move(partial, destination, overwrite: false);
            staging.VerifyStillBound();
            await VerifyExistingMemberAsync(
                destination,
                member,
                cancellationToken).ConfigureAwait(false);
        }
        catch
        {
            try
            {
                File.Delete(partial);
            }
            catch (IOException)
            {
                // A locked partial remains a visible fail-closed recovery signal.
            }

            throw;
        }
    }

    private async Task InvokeBinaryOutputAsync(
        string verb,
        Action<Utf8JsonWriter> writePayload,
        Func<Stream, CancellationToken, Task> readBinaryOutput,
        CancellationToken cancellationToken)
    {
        string requestId = "bimrequest_"
            + Convert.ToHexString(RandomNumberGenerator.GetBytes(32))
                .ToLowerInvariant();
        byte[] header = BuildRequest(requestId, verb, writePayload);
        var invocation = new WslIfcHostProcessInvocation(
            options.WslExecutablePath,
            fixedArguments,
            fixedEnvironment,
            options.HelperTimeout,
            options.MaximumStandardOutputBytes,
            options.MaximumStandardErrorBytes);
        WslIfcHostStreamingResult result = await processRunner
            .RunStreamingOutputAsync(
                invocation,
                async (input, token) =>
                {
                    await input.WriteAsync(header.AsMemory(), token)
                        .ConfigureAwait(false);
                },
                readBinaryOutput,
                cancellationToken).ConfigureAwait(false);
        if (result.ExitCode != 0 || result.StandardError.Length != 0)
        {
            throw new IfcHostOperationException(
                "MEMBER_EXPORT_FAILED",
                "The fixed WSL helper could not export a bound artifact member.");
        }
    }

    private static async Task CopyExactMemberAsync(
        Stream source,
        Stream destination,
        IfcArtifactPackageMember member,
        CancellationToken cancellationToken)
    {
        var buffer = new byte[SourceBufferBytes];
        using IncrementalHash digest = IncrementalHash.CreateHash(
            HashAlgorithmName.SHA256);
        long remaining = member.SizeBytes;
        while (remaining > 0)
        {
            int requested = checked((int)Math.Min(buffer.Length, remaining));
            int read = await source.ReadAsync(
                buffer.AsMemory(0, requested),
                cancellationToken).ConfigureAwait(false);
            if (read == 0)
            {
                throw new EndOfStreamException(
                    "The bound artifact member is shorter than its inventory.");
            }

            digest.AppendData(buffer, 0, read);
            await destination.WriteAsync(
                buffer.AsMemory(0, read),
                cancellationToken).ConfigureAwait(false);
            remaining -= read;
        }

        int extra = await source.ReadAsync(
            buffer.AsMemory(0, 1),
            cancellationToken).ConfigureAwait(false);
        if (extra != 0)
        {
            throw new InvalidDataException(
                "The bound artifact member is longer than its inventory.");
        }

        string actual = Convert.ToHexString(digest.GetHashAndReset())
            .ToLowerInvariant();
        if (!StringComparer.Ordinal.Equals(actual, member.Sha256))
        {
            throw new InvalidDataException(
                "The bound artifact member digest does not match its inventory.");
        }
    }

    private static async Task VerifyExistingMemberAsync(
        string path,
        IfcArtifactPackageMember member,
        CancellationToken cancellationToken)
    {
        RejectReparsePoint(path);
        await using var source = new FileStream(
            path,
            FileMode.Open,
            FileAccess.Read,
            FileShare.Read,
            SourceBufferBytes,
            FileOptions.Asynchronous | FileOptions.SequentialScan);
        await CopyExactMemberAsync(
            source,
            Stream.Null,
            member,
            cancellationToken).ConfigureAwait(false);
    }

    private static void RejectReparsePoint(string path)
    {
        if ((File.GetAttributes(path) & FileAttributes.ReparsePoint) != 0)
        {
            throw new InvalidDataException(
                "The bound artifact path cannot traverse a reparse point.");
        }
    }

    private async Task<JsonElement> InvokeAsync(
        string verb,
        Action<Utf8JsonWriter> writePayload,
        Func<Stream, CancellationToken, Task>? binaryBody,
        CancellationToken cancellationToken)
    {
        string requestId = "bimrequest_"
            + Convert.ToHexString(RandomNumberGenerator.GetBytes(32))
                .ToLowerInvariant();
        byte[] header = BuildRequest(requestId, verb, writePayload);
        if (header.Length > 64 * 1024)
        {
            throw new InvalidDataException(
                "The fixed WSL helper request exceeded its protocol byte limit.");
        }

        var invocation = new WslIfcHostProcessInvocation(
            options.WslExecutablePath,
            fixedArguments,
            fixedEnvironment,
            options.HelperTimeout,
            options.MaximumStandardOutputBytes,
            options.MaximumStandardErrorBytes);
        WslIfcHostProcessResult result = await processRunner.RunAsync(
            invocation,
            async (input, token) =>
            {
                await input.WriteAsync(header.AsMemory(), token)
                    .ConfigureAwait(false);
                if (binaryBody is not null)
                {
                    await input.WriteAsync(
                        new byte[] { (byte)'\n' },
                        token).ConfigureAwait(false);
                    await binaryBody(input, token).ConfigureAwait(false);
                }
            },
            cancellationToken).ConfigureAwait(false);
        return ParseResponse(requestId, result);
    }

    private static byte[] BuildRequest(
        string requestId,
        string verb,
        Action<Utf8JsonWriter> writePayload)
    {
        var output = new ArrayBufferWriter<byte>(4096);
        using (var writer = new Utf8JsonWriter(output))
        {
            writer.WriteStartObject();
            writer.WriteString("protocolVersion", ProtocolVersion);
            writer.WriteString("requestId", requestId);
            writer.WriteString("verb", verb);
            writer.WritePropertyName("payload");
            writer.WriteStartObject();
            writePayload(writer);
            writer.WriteEndObject();
            writer.WriteEndObject();
        }

        return output.WrittenSpan.ToArray();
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

    private JsonElement ParseResponse(
        string requestId,
        WslIfcHostProcessResult result)
    {
        ArgumentNullException.ThrowIfNull(result.StandardOutput);
        ArgumentNullException.ThrowIfNull(result.StandardError);
        if (result.StandardOutput.Length > options.MaximumStandardOutputBytes)
        {
            throw new InvalidDataException(
                "The WSL IFC helper response exceeded its output limit.");
        }

        if (result.StandardOutput.Length == 0)
        {
            var emptyOutputError = new InvalidDataException(
                "The WSL IFC helper returned no protocol response.");
            MarkSafeFailureStage(
                emptyOutputError,
                "IFC_HELPER_STDOUT_EMPTY");
            throw emptyOutputError;
        }

        if (result.StandardError.Length != 0)
        {
            var diagnosticError = new InvalidDataException(
                "The WSL IFC helper produced unexpected diagnostic output.");
            MarkSafeFailureStage(
                diagnosticError,
                "IFC_HELPER_STDERR_NONEMPTY");
            throw diagnosticError;
        }

        using JsonDocument response = ParseHelperResponseJson(
            result.StandardOutput,
            result.ExitCode);
        JsonElement root = response.RootElement;
        if (root.ValueKind != JsonValueKind.Object)
        {
            throw new InvalidDataException(
                "The WSL IFC helper response must be one JSON object.");
        }

        bool ok = RequireBoolean(root, "ok");
        StrictJson.RequireExactProperties(
            root,
            ok
                ? ["protocolVersion", "requestId", "ok", "result"]
                : ["protocolVersion", "requestId", "ok", "error"],
            "WSL IFC helper response");
        RequireExactString(root, "protocolVersion", ProtocolVersion);
        RequireExactString(root, "requestId", requestId);
        if (ok)
        {
            if (result.ExitCode != 0)
            {
                throw new InvalidDataException(
                    "The WSL IFC helper exit code contradicts its success response.");
            }

            JsonElement payload = root.GetProperty("result");
            if (payload.ValueKind != JsonValueKind.Object)
            {
                throw new InvalidDataException(
                    "The WSL IFC helper success result must be one object.");
            }

            return payload.Clone();
        }

        if (result.ExitCode == 0)
        {
            throw new InvalidDataException(
                "The WSL IFC helper exit code contradicts its error response.");
        }

        JsonElement error = root.GetProperty("error");
        StrictJson.RequireExactProperties(
            error,
            ["code", "message"],
            "WSL IFC helper error");
        string code = RequireString(error, "code");
        string message = RequireString(error, "message");
        if (!SafeErrorCodePattern.IsMatch(code)
            || (code != "REQUEST_REJECTED" && code != "HELPER_INTERNAL_ERROR")
            || message.Length is < 1 or > 512
            || message.Any(char.IsControl))
        {
            throw new InvalidDataException(
                "The WSL IFC helper returned an unsupported error object.");
        }

        string safeMessage = code switch
        {
            "REQUEST_REJECTED" =>
                "The WSL IFC helper rejected the fixed request.",
            "HELPER_INTERNAL_ERROR" =>
                "The WSL IFC helper failed safely.",
            _ => throw new InvalidDataException(
                "The WSL IFC helper returned an unsupported error code."),
        };
        throw new IfcHostOperationException(code, safeMessage);
    }

    private static JsonDocument ParseHelperResponseJson(
        byte[] responseBytes,
        int exitCode)
    {
        if (LooksLikeUtf16(responseBytes))
        {
            var encodingError = new InvalidDataException(
                "The WSL IFC helper response did not use strict UTF-8.");
            MarkSafeFailureStage(
                encodingError,
                "IFC_HELPER_JSON_ENCODING_INVALID");
            throw encodingError;
        }
        byte first = responseBytes.FirstOrDefault(value =>
            value is not ((byte)' ' or (byte)'\t' or (byte)'\r' or (byte)'\n'));
        if (first != (byte)'{')
        {
            var prefixError = new InvalidDataException(
                "The WSL IFC helper response did not begin with a JSON object.");
            bool wslServiceError = responseBytes.AsSpan().IndexOf(
                "Wsl/Service"u8) >= 0;
            string nonJsonText = Encoding.UTF8.GetString(responseBytes);
            bool wslDiagnostic = nonJsonText
                .Contains("wsl", StringComparison.OrdinalIgnoreCase);
            bool pythonFailure = nonJsonText.Contains(
                "Traceback",
                StringComparison.Ordinal);
            bool helperPathUnavailable = nonJsonText.Contains(
                    "can't open file",
                    StringComparison.OrdinalIgnoreCase)
                || nonJsonText.Contains(
                    "No such file",
                    StringComparison.OrdinalIgnoreCase);
            MarkSafeFailureStage(
                prefixError,
                wslServiceError
                    ? "IFC_WSL_SERVICE_ERROR"
                    : wslDiagnostic
                        ? "IFC_WSL_DIAGNOSTIC"
                    : pythonFailure
                        ? "IFC_HELPER_PYTHON_FAILURE"
                    : helperPathUnavailable
                        ? "IFC_HELPER_PATH_UNAVAILABLE"
                    : first is >= 0x20 and <= 0x7e
                    ? exitCode == 0
                        ? "IFC_HELPER_NON_JSON_TEXT"
                        : "IFC_WSL_PROCESS_TEXT_NONZERO"
                    : "IFC_HELPER_BINARY_OUTPUT");
            throw prefixError;
        }
        try
        {
            return StrictJson.Parse(
                responseBytes,
                maximumDepth: 16,
                maximumEntries: 1024,
                context: "WSL IFC helper response");
        }
        catch (Exception error)
        {
            MarkSafeFailureStage(
                error,
                "IFC_HELPER_JSON_INVALID");
            throw;
        }
    }

    private static bool LooksLikeUtf16(byte[] value)
    {
        if (value.Length >= 2
            && ((value[0] == 0xff && value[1] == 0xfe)
                || (value[0] == 0xfe && value[1] == 0xff)))
        {
            return true;
        }
        int sampled = Math.Min(value.Length, 32);
        if (sampled < 8) return false;
        int evenZeros = 0;
        int oddZeros = 0;
        for (int index = 0; index < sampled; index++)
        {
            if (value[index] != 0) continue;
            if ((index & 1) == 0) evenZeros++;
            else oddZeros++;
        }
        return evenZeros >= sampled / 4 || oddZeros >= sampled / 4;
    }

    private static async Task CopyExactSourceAsync(
        Stream source,
        Stream destination,
        IfcHostAttempt attempt,
        CancellationToken cancellationToken)
    {
        var buffer = new byte[SourceBufferBytes];
        using IncrementalHash digest = IncrementalHash.CreateHash(
            HashAlgorithmName.SHA256);
        long remaining = attempt.SourceSizeBytes;
        while (remaining > 0)
        {
            int requested = checked((int)Math.Min(buffer.Length, remaining));
            int read = await source.ReadAsync(
                buffer.AsMemory(0, requested),
                cancellationToken).ConfigureAwait(false);
            if (read == 0)
            {
                throw new EndOfStreamException(
                    "The exact IFC source is shorter than SourceSizeBytes.");
            }

            digest.AppendData(buffer, 0, read);
            await destination.WriteAsync(
                buffer.AsMemory(0, read),
                cancellationToken).ConfigureAwait(false);
            remaining -= read;
        }

        int extra = await source.ReadAsync(
            buffer.AsMemory(0, 1),
            cancellationToken).ConfigureAwait(false);
        if (extra != 0)
        {
            throw new InvalidDataException(
                "The exact IFC source is longer than SourceSizeBytes.");
        }

        string actualDigest = Convert.ToHexString(digest.GetHashAndReset())
            .ToLowerInvariant();
        if (!StringComparer.Ordinal.Equals(actualDigest, attempt.SourceSha256))
        {
            throw new InvalidDataException(
                "The streamed exact IFC source digest does not match SourceSha256.");
        }
    }

    private static void WriteUnboundIdentity(
        Utf8JsonWriter writer,
        IfcHostAttempt attempt)
    {
        writer.WriteString("attemptHandle", attempt.AttemptHandle);
        writer.WriteNumber("leaseEpoch", attempt.LeaseEpoch);
        writer.WriteString("fencingTokenDigest", attempt.FencingTokenDigest);
    }

    private static void WriteBoundIdentity(
        Utf8JsonWriter writer,
        IfcHostAttempt attempt)
    {
        WriteUnboundIdentity(writer, attempt);
        writer.WriteString("markerDigest", attempt.MarkerDigest);
    }

    private static void WriteExpectedContainerProof(
        Utf8JsonWriter writer,
        IfcHostAttempt attempt)
    {
        writer.WriteString(
            "expectedContainerSpecDigest",
            attempt.ContainerSpecDigest);
        writer.WriteString(
            "expectedContainerIdDigest",
            attempt.ContainerIdDigest);
    }

    private static void WriteDeletionReceiptIdentity(
        Utf8JsonWriter writer,
        IfcHostDeletionReceiptIdentity identity)
    {
        writer.WriteString("nodeId", identity.NodeId);
        writer.WriteString("jobHandle", identity.JobHandle);
        writer.WriteString("attemptHandle", identity.AttemptHandle);
        writer.WriteNumber("leaseEpoch", identity.LeaseEpoch);
        writer.WriteString("fencingTokenDigest", identity.FencingTokenDigest);
        writer.WriteString("markerDigest", identity.MarkerDigest);
        writer.WriteString(
            "cleanupAuthorizationDigest",
            identity.CleanupAuthorizationDigest);
        writer.WriteString(
            "deletionTombstoneDigest",
            identity.DeletionTombstoneDigest);
    }

    private static void WriteConfigBinding(
        Utf8JsonWriter writer,
        IfcHostAttempt attempt,
        string canonicalConfig)
    {
        writer.WriteString("expectedConfigDigest", attempt.ConfigDigest);
        writer.WriteString("canonicalConfigJson", canonicalConfig);
    }

    private static BoundResult ParseBoundResult(
        JsonElement result,
        IfcHostAttempt attempt,
        string expectedState,
        bool requireContainerName,
        bool requireContainerProof = false)
    {
        StrictJson.RequireExactProperties(
            result,
            requireContainerProof
                ? [
                    "state", "attemptHandle", "containerName", "markerDigest",
                    "containerSpecDigest", "containerIdDigest",
                ]
                : requireContainerName
                    ? ["state", "attemptHandle", "containerName", "markerDigest"]
                    : ["state", "attemptHandle", "markerDigest"],
            expectedState + " result");
        RequireExactString(result, "state", expectedState);
        RequireExactString(result, "attemptHandle", attempt.AttemptHandle);
        string markerDigest = RequireString(result, "markerDigest");
        RequireDigest(markerDigest, "markerDigest");
        if (attempt.MarkerDigest is not null
            && !StringComparer.Ordinal.Equals(
                markerDigest,
                attempt.MarkerDigest))
        {
            throw new InvalidDataException(
                "The WSL IFC helper response marker identity drifted.");
        }

        string? containerName = null;
        if (requireContainerName)
        {
            containerName = RequireString(result, "containerName");
            string expectedContainer = "zhuoyu-bim-ifc-"
                + attempt.AttemptHandle["bimattempt_".Length..][..24];
            if (!StringComparer.Ordinal.Equals(containerName, expectedContainer)
                || (attempt.ContainerName is not null
                    && !StringComparer.Ordinal.Equals(
                        containerName,
                        attempt.ContainerName)))
            {
                throw new InvalidDataException(
                    "The WSL IFC helper response container identity drifted.");
            }
        }

        string? containerSpecDigest = null;
        string? containerIdDigest = null;
        if (requireContainerProof)
        {
            containerSpecDigest = RequireString(result, "containerSpecDigest");
            containerIdDigest = RequireString(result, "containerIdDigest");
            RequireDigest(containerSpecDigest, "containerSpecDigest");
            RequireDigest(containerIdDigest, "containerIdDigest");
            if ((attempt.ContainerSpecDigest is not null
                    && !StringComparer.Ordinal.Equals(
                        attempt.ContainerSpecDigest,
                        containerSpecDigest))
                || (attempt.ContainerIdDigest is not null
                    && !StringComparer.Ordinal.Equals(
                        attempt.ContainerIdDigest,
                        containerIdDigest)))
            {
                throw new InvalidDataException(
                    "The WSL IFC helper response container proof drifted.");
            }
        }

        return new BoundResult(
            markerDigest,
            containerName,
            containerSpecDigest,
            containerIdDigest);
    }

    private static BoundResult ParseProofBoundRunResult(
        JsonElement result,
        IfcHostAttempt attempt)
    {
        string state = RequireString(result, "state");
        if (state is not ("RUNNING" or "SUCCEEDED"))
        {
            throw new InvalidDataException(
                "The proof-bound WSL IFC run returned an unsupported workload state.");
        }

        return ParseBoundResult(
            result,
            attempt,
            state,
            requireContainerName: true,
            requireContainerProof: true);
    }

    private static void ParseImportResult(
        JsonElement result,
        IfcHostAttempt attempt)
    {
        StrictJson.RequireExactProperties(
            result,
            [
                "state",
                "attemptHandle",
                "markerDigest",
                "sourceSha256",
                "sourceSizeBytes",
            ],
            "SOURCE_IMPORTED result");
        RequireExactString(result, "state", "SOURCE_IMPORTED");
        RequireExactString(result, "attemptHandle", attempt.AttemptHandle);
        RequireExactString(result, "markerDigest", attempt.MarkerDigest!);
        RequireExactString(result, "sourceSha256", attempt.SourceSha256);
        long sourceSize = RequirePositiveInteger(result, "sourceSizeBytes");
        if (sourceSize != attempt.SourceSizeBytes)
        {
            var sizeError = new InvalidDataException(
                "The WSL IFC helper imported source identity drifted.");
            MarkSafeFailureStage(
                sizeError,
                "IFC_HELPER_IMPORT_SIZE_INVALID");
            throw sizeError;
        }
    }

    private static HostStatus ParseStatus(
        JsonElement result,
        IfcHostAttempt attempt)
    {
        StrictJson.RequireExactProperties(
            result,
            ["state", "attemptHandle", "containerName", "markerDigest", "exitCode"],
            "status result");
        string state = RequireString(result, "state");
        if (state is not (
            "PREPARED"
                or "RUNNING"
                or "SUCCEEDED"
                or "FAILED"
                or "CANCELED"))
        {
            throw new InvalidDataException(
                "The WSL IFC helper returned an unsupported workload state.");
        }

        RequireExactString(result, "attemptHandle", attempt.AttemptHandle);
        RequireExactString(result, "containerName", attempt.ContainerName!);
        RequireExactString(result, "markerDigest", attempt.MarkerDigest!);
        JsonElement exitCodeElement = result.GetProperty("exitCode");
        int? exitCode = exitCodeElement.ValueKind switch
        {
            JsonValueKind.Null => null,
            JsonValueKind.Number when exitCodeElement.TryGetInt32(out int value) => value,
            _ => throw new InvalidDataException(
                "The WSL IFC helper returned an invalid exitCode."),
        };
        if (state == "SUCCEEDED" && exitCode != 0)
        {
            throw new InvalidDataException(
                "A successful WSL IFC workload must report exitCode 0.");
        }

        return new HostStatus(state, exitCode);
    }

    private static void ParseCleanupResult(
        JsonElement result,
        IfcHostAttempt attempt,
        string cleanupAuthorizationDigest,
        string expectedState)
    {
        StrictJson.RequireExactProperties(
            result,
            [
                "state",
                "attemptHandle",
                "markerDigest",
                "cleanupAuthorizationDigest",
            ],
            expectedState + " result");
        RequireExactString(result, "state", expectedState);
        RequireExactString(result, "attemptHandle", attempt.AttemptHandle);
        RequireExactString(result, "markerDigest", attempt.MarkerDigest!);
        RequireExactString(
            result,
            "cleanupAuthorizationDigest",
            cleanupAuthorizationDigest);
    }

    private static void ParseCleanupBinding(
        JsonElement result,
        IfcHostAttempt attempt,
        string cleanupAuthorizationDigest)
    {
        StrictJson.RequireExactProperties(
            result,
            [
                "state",
                "attemptHandle",
                "containerName",
                "markerDigest",
                "cleanupAuthorizationDigest",
            ],
            "bind-cleanup result");
        RequireExactString(result, "state", "BOUND_FOR_CLEANUP");
        RequireExactString(result, "attemptHandle", attempt.AttemptHandle);
        RequireExactString(result, "containerName", attempt.ContainerName!);
        RequireExactString(result, "markerDigest", attempt.MarkerDigest!);
        RequireExactString(
            result,
            "cleanupAuthorizationDigest",
            cleanupAuthorizationDigest);
    }

    private static void ParseDeleteResult(
        JsonElement result,
        IfcHostDeletionReceiptIdentity identity)
    {
        StrictJson.RequireExactProperties(
            result,
            [
                "state",
                "attemptHandle",
                "markerDigest",
                "cleanupAuthorizationDigest",
                "deletionTombstoneDigest",
            ],
            "delete result");
        string state = RequireString(result, "state");
        if (state is not ("DELETED" or "ALREADY_DELETED"))
        {
            throw new InvalidDataException(
                "The WSL IFC helper returned an unsupported delete state.");
        }

        RequireExactString(result, "attemptHandle", identity.AttemptHandle);
        RequireExactString(result, "markerDigest", identity.MarkerDigest);
        RequireExactString(
            result,
            "cleanupAuthorizationDigest",
            identity.CleanupAuthorizationDigest);
        RequireExactString(
            result,
            "deletionTombstoneDigest",
            identity.DeletionTombstoneDigest);
    }

    private static IfcHostDeletionReceipt ParseDeletionReceipt(
        JsonElement result,
        IfcHostDeletionReceiptIdentity identity,
        bool acknowledgementExpected)
    {
        string stateValue = RequireString(result, "state");
        bool hasAcknowledgement = StringComparer.Ordinal.Equals(
            stateValue,
            nameof(IfcHostDeletionReceiptState.ACKNOWLEDGED));
        bool isMissing = StringComparer.Ordinal.Equals(
            stateValue,
            nameof(IfcHostDeletionReceiptState.MISSING));
        StrictJson.RequireExactProperties(
            result,
            hasAcknowledgement
                ? [
                    "state", "nodeId", "jobHandle", "attemptHandle",
                    "leaseEpoch", "fencingTokenDigest", "markerDigest",
                    "cleanupAuthorizationDigest", "deletionTombstoneDigest",
                    "dataHubAcknowledgementDigest",
                ]
                : isMissing
                    ? [
                        "protocolVersion", "state", "nodeId", "jobHandle",
                        "attemptHandle", "leaseEpoch", "fencingTokenDigest",
                        "markerDigest", "cleanupAuthorizationDigest",
                        "deletionTombstoneDigest",
                    ]
                : [
                    "state", "nodeId", "jobHandle", "attemptHandle",
                    "leaseEpoch", "fencingTokenDigest", "markerDigest",
                    "cleanupAuthorizationDigest", "deletionTombstoneDigest",
                ],
            "deletion receipt result");
        if (!Enum.TryParse(
                stateValue,
                ignoreCase: false,
                out IfcHostDeletionReceiptState state)
            || (acknowledgementExpected
                && state != IfcHostDeletionReceiptState.ACKNOWLEDGED))
        {
            throw new InvalidDataException(
                "The WSL IFC helper returned an unsupported deletion receipt state.");
        }
        if (isMissing)
        {
            RequireExactString(result, "protocolVersion", ProtocolVersion);
        }
        RequireExactString(result, "nodeId", identity.NodeId);
        RequireExactString(result, "jobHandle", identity.JobHandle);
        RequireExactString(result, "attemptHandle", identity.AttemptHandle);
        long leaseEpoch = RequirePositiveInteger(result, "leaseEpoch");
        if (leaseEpoch != identity.LeaseEpoch)
        {
            throw new InvalidDataException("The deletion receipt lease identity drifted.");
        }
        RequireExactString(
            result,
            "fencingTokenDigest",
            identity.FencingTokenDigest);
        RequireExactString(result, "markerDigest", identity.MarkerDigest);
        RequireExactString(
            result,
            "cleanupAuthorizationDigest",
            identity.CleanupAuthorizationDigest);
        RequireExactString(
            result,
            "deletionTombstoneDigest",
            identity.DeletionTombstoneDigest);
        string? acknowledgementDigest = null;
        if (hasAcknowledgement)
        {
            acknowledgementDigest = RequireString(
                result,
                "dataHubAcknowledgementDigest");
            RequireDigest(acknowledgementDigest, "dataHubAcknowledgementDigest");
        }
        return new IfcHostDeletionReceipt(
            state,
            identity,
            acknowledgementDigest);
    }

    private static IfcArtifactPackage ParsePackage(
        JsonElement result,
        IfcHostAttempt attempt)
    {
        StrictJson.RequireExactProperties(
            result,
            ["state", "attemptHandle", "markerDigest", "inventoryDigest", "members"],
            "EXPORTED result");
        RequireExactString(result, "state", "EXPORTED");
        RequireExactString(result, "attemptHandle", attempt.AttemptHandle);
        RequireExactString(result, "markerDigest", attempt.MarkerDigest!);
        string inventoryDigest = RequireString(result, "inventoryDigest");
        RequireDigest(inventoryDigest, "inventoryDigest");
        JsonElement membersElement = result.GetProperty("members");
        if (membersElement.ValueKind != JsonValueKind.Array
            || membersElement.GetArrayLength() != ArtifactContracts.Length)
        {
            throw new InvalidDataException(
                "The WSL IFC package must contain exactly eight artifacts plus one manifest.");
        }

        var members = new List<IfcArtifactPackageMember>(ArtifactContracts.Length);
        long totalBytes = 0;
        int index = 0;
        foreach (JsonElement encodedMember in membersElement.EnumerateArray())
        {
            ArtifactContract expected = ArtifactContracts[index++];
            StrictJson.RequireExactProperties(
                encodedMember,
                ["slot", "fileName", "sizeBytes", "contentSha256", "mimeType"],
                "artifact inventory member");
            RequireExactString(encodedMember, "slot", expected.Slot);
            RequireExactString(encodedMember, "fileName", expected.RelativePath);
            RequireExactString(encodedMember, "mimeType", expected.MimeType);
            long size = RequirePositiveInteger(encodedMember, "sizeBytes");
            if (size > expected.MaximumBytes)
            {
                throw new InvalidDataException(
                    "A WSL IFC package member exceeded its release-pinned size limit.");
            }

            totalBytes = checked(totalBytes + size);
            string sha256 = RequireString(encodedMember, "contentSha256");
            RequireDigest(sha256, "contentSha256");
            members.Add(new IfcArtifactPackageMember(
                expected.Slot,
                expected.RelativePath,
                size,
                sha256,
                expected.MimeType,
                string.Empty));
        }

        if (totalBytes > MaximumSourceBytes + 1024 * 1024)
        {
            throw new InvalidDataException(
                "The WSL IFC package inventory exceeded its total size limit.");
        }

        string inventoryInput = string.Concat(
            members
                .OrderBy(member => member.UploadSlot, StringComparer.Ordinal)
                .Select(member => "|" + member.UploadSlot + ":" + member.Sha256));
        string computedDigest = Convert.ToHexString(
                SHA256.HashData(StrictUtf8.GetBytes(inventoryInput)))
            .ToLowerInvariant();
        if (!StringComparer.Ordinal.Equals(inventoryDigest, computedDigest))
        {
            throw new InvalidDataException(
                "The WSL IFC package inventory digest does not match its members.");
        }

        return new IfcArtifactPackage(
            inventoryDigest,
            members.AsReadOnly());
    }

    private static string RequireString(JsonElement parent, string propertyName)
    {
        if (!parent.TryGetProperty(propertyName, out JsonElement value)
            || value.ValueKind != JsonValueKind.String)
        {
            throw new InvalidDataException(
                $"The WSL IFC helper field {propertyName} must be a string.");
        }

        return value.GetString()!;
    }

    private static bool RequireBoolean(JsonElement parent, string propertyName)
    {
        if (!parent.TryGetProperty(propertyName, out JsonElement value)
            || value.ValueKind is not (JsonValueKind.True or JsonValueKind.False))
        {
            throw new InvalidDataException(
                $"The WSL IFC helper field {propertyName} must be a boolean.");
        }

        return value.GetBoolean();
    }

    private static long RequirePositiveInteger(
        JsonElement parent,
        string propertyName)
    {
        if (!parent.TryGetProperty(propertyName, out JsonElement value)
            || value.ValueKind != JsonValueKind.Number
            || !value.TryGetInt64(out long integer)
            || integer < 1
            || integer > 9_007_199_254_740_991)
        {
            throw new InvalidDataException(
                $"The WSL IFC helper field {propertyName} must be a positive safe integer.");
        }

        return integer;
    }

    private static void RequireExactString(
        JsonElement parent,
        string propertyName,
        string expected)
    {
        string actual = RequireString(parent, propertyName);
        if (!StringComparer.Ordinal.Equals(actual, expected))
        {
            throw new InvalidDataException(
                $"The WSL IFC helper field {propertyName} drifted from its bound identity.");
        }
    }

    private sealed record BoundResult(
        string MarkerDigest,
        string? ContainerName,
        string? ContainerSpecDigest = null,
        string? ContainerIdDigest = null);

    private sealed record HostStatus(string State, int? ExitCode);

    private sealed record ArtifactContract(
        string Slot,
        string RelativePath,
        string MimeType,
        long MaximumBytes);

    private sealed class BoundArtifactStagingDirectory : IDisposable
    {
        private const uint FileShareRead = 0x00000001;
        private const uint FileShareWrite = 0x00000002;
        private const uint OpenExisting = 3;
        private const uint FileFlagBackupSemantics = 0x02000000;
        private const uint FileFlagOpenReparsePoint = 0x00200000;

        private readonly string root;
        private readonly string attemptRoot;
        private readonly List<SafeFileHandle> pinnedDirectories;

        private BoundArtifactStagingDirectory(
            string root,
            string attemptRoot,
            List<SafeFileHandle> pinnedDirectories)
        {
            this.root = root;
            this.attemptRoot = attemptRoot;
            this.pinnedDirectories = pinnedDirectories;
        }

        internal static BoundArtifactStagingDirectory Acquire(
            string root,
            string attemptHandle,
            string markerDigest)
        {
            string canonicalRoot = Path.GetFullPath(root);
            string attemptDirectory = Path.Combine(canonicalRoot, attemptHandle);
            string canonicalAttemptRoot = Path.Combine(attemptDirectory, markerDigest);
            var pinned = new List<SafeFileHandle>();
            try
            {
                EnsureSafeDirectoryChain(canonicalRoot, pinned);
                EnsureSafeDirectory(attemptDirectory, pinned);
                EnsureSafeDirectory(canonicalAttemptRoot, pinned);
                return new BoundArtifactStagingDirectory(
                    canonicalRoot,
                    canonicalAttemptRoot,
                    pinned);
            }
            catch
            {
                foreach (SafeFileHandle handle in pinned)
                {
                    handle.Dispose();
                }
                throw;
            }
        }

        internal void VerifyMemberPath(string destination, string relativePath)
        {
            if (string.IsNullOrEmpty(relativePath)
                || relativePath != Path.GetFileName(relativePath)
                || relativePath.Contains(Path.DirectorySeparatorChar)
                || relativePath.Contains(Path.AltDirectorySeparatorChar))
            {
                throw new InvalidDataException(
                    "The artifact member path is not one fixed leaf name.");
            }
            string full = Path.GetFullPath(destination);
            string? parent = Path.GetDirectoryName(full);
            if (!PathEquals(parent, attemptRoot))
            {
                throw new InvalidDataException(
                    "The artifact destination escaped its bound attempt directory.");
            }
            VerifyStillBound();
        }

        internal void VerifyStillBound()
        {
            RejectReparsePoint(root);
            string attemptDirectory = Path.GetDirectoryName(attemptRoot)!;
            RejectReparsePoint(attemptDirectory);
            RejectReparsePoint(attemptRoot);
        }

        public void Dispose()
        {
            for (int index = pinnedDirectories.Count - 1; index >= 0; index--)
            {
                pinnedDirectories[index].Dispose();
            }
        }

        private static void EnsureSafeDirectoryChain(
            string target,
            List<SafeFileHandle> pinned)
        {
            string volumeRoot = Path.GetPathRoot(target)
                ?? throw new InvalidDataException(
                    "The artifact staging root has no filesystem root.");
            string current = volumeRoot;
            PinIfWindows(current, pinned);
            string relative = Path.GetRelativePath(volumeRoot, target);
            foreach (string component in relative.Split(
                [Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar],
                StringSplitOptions.RemoveEmptyEntries))
            {
                current = Path.Combine(current, component);
                EnsureSafeDirectory(current, pinned);
            }
        }

        private static void EnsureSafeDirectory(
            string path,
            List<SafeFileHandle> pinned)
        {
            if (Directory.Exists(path) || File.Exists(path))
            {
                RejectReparsePoint(path);
                if (!Directory.Exists(path))
                {
                    throw new InvalidDataException(
                        "The artifact staging path must contain only directories.");
                }
            }
            else
            {
                Directory.CreateDirectory(path);
                RejectReparsePoint(path);
            }
            PinIfWindows(path, pinned);
            RejectReparsePoint(path);
        }

        private static void PinIfWindows(
            string path,
            List<SafeFileHandle> pinned)
        {
            if (!OperatingSystem.IsWindows())
            {
                return;
            }
            SafeFileHandle handle = CreateFileW(
                path,
                0,
                FileShareRead | FileShareWrite,
                IntPtr.Zero,
                OpenExisting,
                FileFlagBackupSemantics | FileFlagOpenReparsePoint,
                IntPtr.Zero);
            if (handle.IsInvalid)
            {
                handle.Dispose();
                throw new InvalidDataException(
                    "The artifact staging directory could not be pinned safely.");
            }
            pinned.Add(handle);
        }

        private static bool PathEquals(string? left, string right) =>
            left is not null && string.Equals(
                Path.GetFullPath(left).TrimEnd(
                    Path.DirectorySeparatorChar,
                    Path.AltDirectorySeparatorChar),
                Path.GetFullPath(right).TrimEnd(
                    Path.DirectorySeparatorChar,
                    Path.AltDirectorySeparatorChar),
                OperatingSystem.IsWindows()
                    ? StringComparison.OrdinalIgnoreCase
                    : StringComparison.Ordinal);

        [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
        private static extern SafeFileHandle CreateFileW(
            string fileName,
            uint desiredAccess,
            uint shareMode,
            IntPtr securityAttributes,
            uint creationDisposition,
            uint flagsAndAttributes,
            IntPtr templateFile);
    }
}

internal static class StrictJson
{
    internal static JsonDocument Parse(
        byte[] encoded,
        int maximumDepth,
        int maximumEntries,
        string context)
    {
        if (encoded.Length == 0)
        {
            throw new InvalidDataException($"The {context} is empty.");
        }

        JsonDocument parsed;
        try
        {
            parsed = JsonDocument.Parse(
                encoded,
                new JsonDocumentOptions
                {
                    AllowTrailingCommas = false,
                    CommentHandling = JsonCommentHandling.Disallow,
                    MaxDepth = maximumDepth,
                });
        }
        catch (JsonException error)
        {
            throw new InvalidDataException(
                $"The {context} must contain one valid JSON document.",
                error);
        }

        try
        {
            int entries = 0;
            ValidateElement(
                parsed.RootElement,
                depth: 0,
                maximumDepth,
                maximumEntries,
                ref entries,
                context);
            return parsed;
        }
        catch
        {
            parsed.Dispose();
            throw;
        }
    }

    internal static void RequireExactProperties(
        JsonElement element,
        IReadOnlyCollection<string> expected,
        string context)
    {
        if (element.ValueKind != JsonValueKind.Object)
        {
            throw new InvalidDataException($"The {context} must be one object.");
        }

        var actual = new HashSet<string>(StringComparer.Ordinal);
        foreach (JsonProperty property in element.EnumerateObject())
        {
            actual.Add(property.Name);
        }

        if (actual.Count != expected.Count
            || expected.Any(property => !actual.Contains(property)))
        {
            throw new InvalidDataException(
                $"The {context} contains missing or unknown fields.");
        }
    }

    private static void ValidateElement(
        JsonElement element,
        int depth,
        int maximumDepth,
        int maximumEntries,
        ref int entries,
        string context)
    {
        if (depth > maximumDepth || ++entries > maximumEntries)
        {
            throw new InvalidDataException(
                $"The {context} exceeded its structural limit.");
        }

        if (element.ValueKind == JsonValueKind.Object)
        {
            var fields = new HashSet<string>(StringComparer.Ordinal);
            foreach (JsonProperty property in element.EnumerateObject())
            {
                if (!fields.Add(property.Name))
                {
                    throw new InvalidDataException(
                        $"The {context} contains a duplicate field.");
                }

                ValidateElement(
                    property.Value,
                    depth + 1,
                    maximumDepth,
                    maximumEntries,
                    ref entries,
                    context);
            }
        }
        else if (element.ValueKind == JsonValueKind.Array)
        {
            foreach (JsonElement child in element.EnumerateArray())
            {
                ValidateElement(
                    child,
                    depth + 1,
                    maximumDepth,
                    maximumEntries,
                    ref entries,
                    context);
            }
        }
    }
}
