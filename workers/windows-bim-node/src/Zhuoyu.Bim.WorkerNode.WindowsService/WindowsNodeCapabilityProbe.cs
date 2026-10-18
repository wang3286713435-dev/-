using System.Diagnostics;
using System.Globalization;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Zhuoyu.Bim.WorkerNode.Protocol.V1;

namespace Zhuoyu.Bim.WorkerNode.WindowsService;

public sealed record CapabilityCommandResult(int ExitCode, string StandardOutput);

public interface IWindowsCapabilityEnvironment
{
    bool IsWindows { get; }

    bool FileExists(string path);

    bool IsReparsePoint(string path);

    string ComputeFileSha256(string path);

    bool IsWorkspaceRootSecure(string path, string serviceSid);

    double GetAvailablePhysicalMemoryFraction();

    double GetAvailableDiskFraction(string path);

    Task<CapabilityCommandResult> RunAsync(
        string fileName,
        IReadOnlyList<string> arguments,
        TimeSpan timeout,
        int maximumOutputBytes,
        CancellationToken cancellationToken);
}

public sealed record WindowsNodeCapabilityReport(
    IReadOnlyList<NodeCapability> Capabilities,
    bool RevitBridgeAvailable,
    bool Wsl2Available,
    bool DockerLinuxEngineAvailable,
    bool WorkspaceStorageSecure,
    bool ResourceHeadroomAvailable,
    bool IfcHelperVerified,
    bool IfcImageVerified,
    IReadOnlyList<string> FailureCodes);

public sealed partial class ProcessWindowsCapabilityEnvironment
    : IWindowsCapabilityEnvironment
{
    public bool IsWindows => OperatingSystem.IsWindows();

    public bool FileExists(string path) => File.Exists(path);

    public bool IsReparsePoint(string path) =>
        (File.GetAttributes(path) & FileAttributes.ReparsePoint) != 0;

    public string ComputeFileSha256(string path)
    {
        using FileStream stream = File.OpenRead(path);
        return Convert.ToHexString(SHA256.HashData(stream)).ToLowerInvariant();
    }

    public bool IsWorkspaceRootSecure(string path, string serviceSid)
    {
        if (!OperatingSystem.IsWindows() || !Directory.Exists(path))
        {
            return false;
        }

        try
        {
            var security = new WindowsNtfsAttemptWorkspaceSecurity(serviceSid);
            security.Validate(path, path, AttemptWorkspacePathKind.Root);
            return true;
        }
        catch (Exception error) when (
            error is ArgumentException
                or InvalidDataException
                or IOException
                or UnauthorizedAccessException)
        {
            return false;
        }
    }

    public double GetAvailablePhysicalMemoryFraction()
    {
        if (!OperatingSystem.IsWindows())
        {
            return 0;
        }

        var status = new MemoryStatus
        {
            Length = checked((uint)Marshal.SizeOf<MemoryStatus>()),
        };
        if (!NativeMethods.GlobalMemoryStatusEx(ref status)
            || status.TotalPhysical == 0)
        {
            return 0;
        }

        return Math.Clamp(
            (double)status.AvailablePhysical / status.TotalPhysical,
            0,
            1);
    }

    public double GetAvailableDiskFraction(string path)
    {
        try
        {
            string root = Path.GetPathRoot(Path.GetFullPath(path))
                ?? string.Empty;
            var drive = new DriveInfo(root);
            if (!drive.IsReady || drive.TotalSize <= 0)
            {
                return 0;
            }

            return Math.Clamp(
                (double)drive.AvailableFreeSpace / drive.TotalSize,
                0,
                1);
        }
        catch (Exception error) when (
            error is ArgumentException
                or IOException
                or UnauthorizedAccessException)
        {
            return 0;
        }
    }

    public async Task<CapabilityCommandResult> RunAsync(
        string fileName,
        IReadOnlyList<string> arguments,
        TimeSpan timeout,
        int maximumOutputBytes,
        CancellationToken cancellationToken)
    {
        if (timeout <= TimeSpan.Zero)
        {
            throw new ArgumentOutOfRangeException(nameof(timeout));
        }

        if (maximumOutputBytes is < 1 or > 65536)
        {
            throw new ArgumentOutOfRangeException(nameof(maximumOutputBytes));
        }

        var startInfo = new ProcessStartInfo
        {
            FileName = fileName,
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardOutput = true,
            RedirectStandardError = true,
        };
        foreach (string argument in arguments)
        {
            if (argument is null || argument.Any(char.IsControl))
            {
                throw new ArgumentException(
                    "Capability command arguments contain unsupported control characters.",
                    nameof(arguments));
            }

            startInfo.ArgumentList.Add(argument);
        }

        using var process = new Process { StartInfo = startInfo };
        if (!process.Start())
        {
            return new CapabilityCommandResult(-1, string.Empty);
        }

        using var timeoutSource = new CancellationTokenSource(timeout);
        using var linked = CancellationTokenSource.CreateLinkedTokenSource(
            cancellationToken,
            timeoutSource.Token);
        Task<string> standardOutput = ReadBoundedUtf8Async(
            process.StandardOutput.BaseStream,
            maximumOutputBytes,
            linked.Token);
        Task<string> standardError = ReadBoundedUtf8Async(
            process.StandardError.BaseStream,
            maximumOutputBytes,
            linked.Token);
        try
        {
            await process.WaitForExitAsync(linked.Token).ConfigureAwait(false);
            string output = await standardOutput.ConfigureAwait(false);
            _ = await standardError.ConfigureAwait(false);
            return new CapabilityCommandResult(process.ExitCode, output);
        }
        catch (OperationCanceledException) when (!cancellationToken.IsCancellationRequested)
        {
            if (!process.HasExited)
            {
                process.Kill(entireProcessTree: true);
            }

            throw new TimeoutException(
                "Capability command exceeded its fixed timeout.");
        }
        catch
        {
            if (!process.HasExited)
            {
                process.Kill(entireProcessTree: true);
            }

            throw;
        }
    }

    private static async Task<string> ReadBoundedUtf8Async(
        Stream stream,
        int maximumOutputBytes,
        CancellationToken cancellationToken)
    {
        using var output = new MemoryStream(
            capacity: Math.Min(maximumOutputBytes, 4096));
        var buffer = new byte[4096];
        while (true)
        {
            int read = await stream.ReadAsync(
                buffer.AsMemory(),
                cancellationToken).ConfigureAwait(false);
            if (read == 0)
            {
                return DecodeCommandOutput(output.ToArray());
            }

            if (output.Length + read > maximumOutputBytes)
            {
                throw new InvalidDataException(
                    "Capability command exceeded its output limit.");
            }

            output.Write(buffer, 0, read);
        }
    }

    internal static string DecodeCommandOutput(byte[] encoded)
    {
        ArgumentNullException.ThrowIfNull(encoded);
        ReadOnlySpan<byte> value = encoded;
        if (value.Length >= 2 && value[0] == 0xff && value[1] == 0xfe)
        {
            return new UnicodeEncoding(
                bigEndian: false,
                byteOrderMark: false,
                throwOnInvalidBytes: true).GetString(value[2..]);
        }
        if (value.Length >= 2 && value[0] == 0xfe && value[1] == 0xff)
        {
            return new UnicodeEncoding(
                bigEndian: true,
                byteOrderMark: false,
                throwOnInvalidBytes: true).GetString(value[2..]);
        }

        int pairs = Math.Min(value.Length / 2, 128);
        int oddNulls = 0;
        for (int index = 0; index < pairs; index++)
        {
            if (value[(index * 2) + 1] == 0) oddNulls++;
        }
        if (value.Length % 2 == 0
            && pairs >= 2
            && oddNulls * 4 >= pairs * 3)
        {
            return new UnicodeEncoding(
                bigEndian: false,
                byteOrderMark: false,
                throwOnInvalidBytes: true).GetString(value);
        }

        return Encoding.UTF8.GetString(value);
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct MemoryStatus
    {
        internal uint Length;
        internal uint MemoryLoad;
        internal ulong TotalPhysical;
        internal ulong AvailablePhysical;
        internal ulong TotalPageFile;
        internal ulong AvailablePageFile;
        internal ulong TotalVirtual;
        internal ulong AvailableVirtual;
        internal ulong AvailableExtendedVirtual;
    }

    private static partial class NativeMethods
    {
        [LibraryImport("kernel32.dll", SetLastError = true)]
        [return: MarshalAs(UnmanagedType.Bool)]
        internal static partial bool GlobalMemoryStatusEx(ref MemoryStatus status);
    }
}

public sealed class WindowsNodeCapabilityProbe
{
    private const string Ext4FileSystemType = "ext2/ext3";

    private readonly WorkerNodeOptions options;
    private readonly IWindowsCapabilityEnvironment environment;

    public WindowsNodeCapabilityProbe(WorkerNodeOptions options)
        : this(options, new ProcessWindowsCapabilityEnvironment())
    {
    }

    public WindowsNodeCapabilityProbe(
        WorkerNodeOptions options,
        IWindowsCapabilityEnvironment environment)
    {
        this.options = options ?? throw new ArgumentNullException(nameof(options));
        this.environment = environment
            ?? throw new ArgumentNullException(nameof(environment));
    }

    public async Task<WindowsNodeCapabilityReport> ProbeAsync(
        CancellationToken cancellationToken)
    {
        cancellationToken.ThrowIfCancellationRequested();
        var failures = new List<string>();
        if (!environment.IsWindows)
        {
            return EmptyReport("NOT_WINDOWS");
        }

        TimeSpan timeout = TimeSpan.FromSeconds(
            options.CapabilityCommandTimeoutSeconds);
        int outputLimit = options.CapabilityMaximumOutputBytes;
        double minimumFraction = options.MinimumFreeResourcePercent / 100d;

        bool workspaceStorageSecure = ProbeWorkspaceStorage(failures);
        bool resourceHeadroomAvailable = ProbeResourceHeadroom(
            minimumFraction,
            failures);
        bool volumeEncrypted = await ProbeVolumeEncryptionAsync(
            timeout,
            outputLimit,
            cancellationToken,
            failures).ConfigureAwait(false);

        bool wsl2Available = false;
        bool ifcWorkspaceFileSystemVerified = false;
        bool ifcHelperDigestVerified = false;
        bool ifcHelperVerified = false;
        bool ifcImageVerified = false;
        bool ifcProbeFailed = false;
        if (workspaceStorageSecure
            && resourceHeadroomAvailable
            && volumeEncrypted
            && HasCompleteIfcConfiguration())
        {
            try
            {
                CapabilityCommandResult wsl = await RunAsync(
                    options.WslExecutablePath!,
                    ["--list", "--verbose"],
                    timeout,
                    outputLimit,
                    cancellationToken).ConfigureAwait(false);
                wsl2Available = wsl.ExitCode == 0
                    && ContainsDedicatedWsl2Distribution(
                        wsl.StandardOutput,
                        options.DedicatedWslDistribution!);
                if (wsl2Available)
                {
                    CapabilityCommandResult fileSystem = await RunWslAsync(
                        [
                            "/usr/bin/stat",
                            "--file-system",
                            "--format=%T",
                            options.WslWorkspaceRoot!,
                        ],
                        timeout,
                        outputLimit,
                        cancellationToken).ConfigureAwait(false);
                    ifcWorkspaceFileSystemVerified = fileSystem.ExitCode == 0
                        && StringComparer.Ordinal.Equals(
                            fileSystem.StandardOutput.Trim(),
                            Ext4FileSystemType);
                    CapabilityCommandResult helper = await RunWslAsync(
                        ["/usr/bin/sha256sum", options.IfcHelperPath!],
                        timeout,
                        outputLimit,
                        cancellationToken).ConfigureAwait(false);
                    ifcHelperDigestVerified = helper.ExitCode == 0
                        && OutputStartsWithDigest(
                            helper.StandardOutput,
                            options.IfcHelperSha256!);
                    ifcHelperVerified = ifcWorkspaceFileSystemVerified
                        && ifcHelperDigestVerified;
                    CapabilityCommandResult image = await RunWslAsync(
                        [
                            options.WslDockerExecutablePath!,
                            "image",
                            "inspect",
                            "--format={{json .RepoDigests}}",
                            options.IfcContainerImage!,
                        ],
                        timeout,
                        outputLimit,
                        cancellationToken).ConfigureAwait(false);
                    ifcImageVerified = image.ExitCode == 0
                        && RepoDigestsContainPinnedImage(
                            image.StandardOutput,
                            options.IfcContainerImage!);
                }
            }
            catch (Exception error) when (
                error is IOException
                    or InvalidDataException
                    or TimeoutException
                    or UnauthorizedAccessException)
            {
                failures.Add("IFC_PROBE_FAILED");
                ifcProbeFailed = true;
            }

            if (!ifcProbeFailed && !wsl2Available)
            {
                failures.Add("WSL2_DEDICATED_DISTRO_UNAVAILABLE");
            }
            else if (!ifcProbeFailed && !ifcWorkspaceFileSystemVerified)
            {
                failures.Add("IFC_WORKSPACE_FILESYSTEM_UNTRUSTED");
            }
            else if (!ifcProbeFailed && !ifcHelperDigestVerified)
            {
                failures.Add("IFC_HELPER_DIGEST_MISMATCH");
            }
            else if (!ifcProbeFailed && !ifcImageVerified)
            {
                failures.Add("IFC_IMAGE_UNTRUSTED");
            }
        }

        bool revitBridgeAvailable = false;
        if (workspaceStorageSecure
            && resourceHeadroomAvailable
            && volumeEncrypted
            && HasCompleteRevitConfiguration())
        {
            revitBridgeAvailable = await ProbeRevitBridgeAsync(
                timeout,
                outputLimit,
                cancellationToken,
                failures).ConfigureAwait(false);
        }

        var capabilities = new List<NodeCapability>();
        if (wsl2Available && ifcHelperVerified && ifcImageVerified)
        {
            capabilities.Add(NodeCapability.IFC_OPEN_SOURCE);
        }

        if (revitBridgeAvailable)
        {
            capabilities.Add(NodeCapability.REVIT_BRIDGE);
        }

        if (capabilities.Count == 0 && failures.Count == 0)
        {
            failures.Add("NO_ADMISSIBLE_CAPABILITY");
        }

        return new WindowsNodeCapabilityReport(
            capabilities.AsReadOnly(),
            revitBridgeAvailable,
            wsl2Available,
            ifcImageVerified,
            workspaceStorageSecure,
            resourceHeadroomAvailable,
            ifcHelperVerified,
            ifcImageVerified,
            failures.AsReadOnly());
    }

    private bool ProbeWorkspaceStorage(List<string> failures)
    {
        if (string.IsNullOrWhiteSpace(options.WindowsServiceSid)
            || string.IsNullOrWhiteSpace(options.WorkspaceRoot)
            || string.IsNullOrWhiteSpace(options.QuarantineRoot))
        {
            failures.Add("WORKSPACE_SECURITY_NOT_CONFIGURED");
            return false;
        }

        bool secure = environment.IsWorkspaceRootSecure(
                options.WorkspaceRoot,
                options.WindowsServiceSid)
            && environment.IsWorkspaceRootSecure(
                options.QuarantineRoot,
                options.WindowsServiceSid);
        if (!secure)
        {
            failures.Add("WORKSPACE_SECURITY_FAILED");
        }

        return secure;
    }

    private bool ProbeResourceHeadroom(
        double minimumFraction,
        List<string> failures)
    {
        double memory = environment.GetAvailablePhysicalMemoryFraction();
        double activeDisk = environment.GetAvailableDiskFraction(
            options.WorkspaceRoot);
        double quarantineDisk = environment.GetAvailableDiskFraction(
            options.QuarantineRoot);
        bool available = memory >= minimumFraction
            && activeDisk >= minimumFraction
            && quarantineDisk >= minimumFraction;
        if (!available)
        {
            failures.Add("RESOURCE_HEADROOM_LOW_OR_UNKNOWN");
        }

        return available;
    }

    private async Task<bool> ProbeVolumeEncryptionAsync(
        TimeSpan timeout,
        int outputLimit,
        CancellationToken cancellationToken,
        List<string> failures)
    {
        if (options.UnencryptedWorkspaceRiskAcceptanceId is not null)
        {
            return true;
        }

        if (!IsConfiguredFile(options.PowerShellExecutablePath))
        {
            failures.Add("BITLOCKER_PROBE_NOT_CONFIGURED");
            return false;
        }

        string mountPoint = Path.GetPathRoot(
            Path.GetFullPath(options.WorkspaceRoot)) ?? string.Empty;
        string escapedMountPoint = mountPoint.Replace("'", "''", StringComparison.Ordinal);
        string command =
            "$v=Get-BitLockerVolume -MountPoint '"
            + escapedMountPoint
            + "'; [int]$v.ProtectionStatus";
        try
        {
            CapabilityCommandResult result = await RunAsync(
                options.PowerShellExecutablePath!,
                ["-NoLogo", "-NoProfile", "-NonInteractive", "-Command", command],
                timeout,
                outputLimit,
                cancellationToken).ConfigureAwait(false);
            bool encrypted = result.ExitCode == 0
                && StringComparer.Ordinal.Equals(result.StandardOutput.Trim(), "1");
            if (!encrypted)
            {
                failures.Add("BITLOCKER_NOT_PROTECTED");
            }

            return encrypted;
        }
        catch (Exception error) when (
            error is IOException
                or InvalidDataException
                or TimeoutException
                or UnauthorizedAccessException)
        {
            failures.Add("BITLOCKER_PROBE_FAILED");
            return false;
        }
    }

    private async Task<bool> ProbeRevitBridgeAsync(
        TimeSpan timeout,
        int outputLimit,
        CancellationToken cancellationToken,
        List<string> failures)
    {
        try
        {
            if (!IsConfiguredFile(options.RevitBridgeExecutablePath)
                || !StringComparer.Ordinal.Equals(
                    environment.ComputeFileSha256(
                        options.RevitBridgeExecutablePath!),
                    options.RevitBridgeExecutableSha256))
            {
                failures.Add("REVIT_BRIDGE_BINARY_UNTRUSTED");
                return false;
            }

            CapabilityCommandResult result = await RunAsync(
                options.RevitBridgeExecutablePath!,
                ["--health-json"],
                timeout,
                outputLimit,
                cancellationToken).ConfigureAwait(false);
            if (result.ExitCode != 0)
            {
                failures.Add("REVIT_BRIDGE_HEALTH_FAILED");
                return false;
            }

            using JsonDocument json = JsonDocument.Parse(result.StandardOutput);
            JsonElement root = json.RootElement;
            bool ready = root.TryGetProperty("ready", out JsonElement readyValue)
                && readyValue.ValueKind == JsonValueKind.True;
            bool authenticated = root.TryGetProperty(
                    "authenticated",
                    out JsonElement authenticatedValue)
                && authenticatedValue.ValueKind == JsonValueKind.True;
            bool licensed = root.TryGetProperty("licensed", out JsonElement licensedValue)
                && licensedValue.ValueKind == JsonValueKind.True;
            bool versionsMatch = StringComparer.Ordinal.Equals(
                    root.GetProperty("bridgeVersion").GetString(),
                    options.RevitBridgeVersion)
                && StringComparer.Ordinal.Equals(
                    root.GetProperty("exporterVersion").GetString(),
                    options.RevitExporterVersion);
            if (!ready || !authenticated || !licensed || !versionsMatch)
            {
                failures.Add("REVIT_BRIDGE_NOT_READY");
                return false;
            }

            return true;
        }
        catch (Exception error) when (
            error is IOException
                or InvalidDataException
                or JsonException
                or KeyNotFoundException
                or TimeoutException
                or UnauthorizedAccessException)
        {
            failures.Add("REVIT_BRIDGE_PROBE_FAILED");
            return false;
        }
    }

    private bool HasCompleteIfcConfiguration() =>
        IsConfiguredFile(options.WslExecutablePath)
        && !string.IsNullOrWhiteSpace(options.DedicatedWslDistribution)
        && !string.IsNullOrWhiteSpace(options.WslWorkspaceRoot)
        && !string.IsNullOrWhiteSpace(options.WslPythonExecutablePath)
        && !string.IsNullOrWhiteSpace(options.WslDockerExecutablePath)
        && !string.IsNullOrWhiteSpace(options.IfcHelperPath)
        && IsDigest(options.IfcHelperSha256)
        && IsDigestPinnedImage(options.IfcContainerImage);

    private bool HasCompleteRevitConfiguration() =>
        IsConfiguredFile(options.RevitBridgeExecutablePath)
        && IsDigest(options.RevitBridgeExecutableSha256)
        && !string.IsNullOrWhiteSpace(options.RevitBridgeVersion)
        && !string.IsNullOrWhiteSpace(options.RevitExporterVersion);

    private bool IsConfiguredFile(string? path) =>
        path is not null
        && Path.IsPathFullyQualified(path)
        && !path.StartsWith(@"\\", StringComparison.Ordinal)
        && !path.StartsWith("//", StringComparison.Ordinal)
        && environment.FileExists(path)
        && !environment.IsReparsePoint(path);

    private Task<CapabilityCommandResult> RunWslAsync(
        IReadOnlyList<string> command,
        TimeSpan timeout,
        int outputLimit,
        CancellationToken cancellationToken)
    {
        var arguments = new List<string>(command.Count + 4)
        {
            "--distribution",
            options.DedicatedWslDistribution!,
            "--exec",
        };
        arguments.AddRange(command);
        return RunAsync(
            options.WslExecutablePath!,
            arguments,
            timeout,
            outputLimit,
            cancellationToken);
    }

    private Task<CapabilityCommandResult> RunAsync(
        string fileName,
        IReadOnlyList<string> arguments,
        TimeSpan timeout,
        int outputLimit,
        CancellationToken cancellationToken) =>
        environment.RunAsync(
            fileName,
            arguments,
            timeout,
            outputLimit,
            cancellationToken);

    private static bool ContainsDedicatedWsl2Distribution(
        string output,
        string distribution)
    {
        foreach (string line in output.Split(['\r', '\n']))
        {
            string trimmed = line.TrimStart('*', ' ');
            string[] columns = trimmed.Split(
                (char[]?)null,
                StringSplitOptions.RemoveEmptyEntries);
            if (columns.Length >= 3
                && StringComparer.Ordinal.Equals(columns[0], distribution)
                && StringComparer.Ordinal.Equals(columns[^1], "2"))
            {
                return true;
            }
        }

        return false;
    }

    internal static bool OutputStartsWithDigest(string output, string digest)
    {
        string normalized = output
            .Replace("\0", string.Empty, StringComparison.Ordinal)
            .TrimStart('\ufeff');
        return normalized.Length > digest.Length
            && normalized.StartsWith(digest, StringComparison.Ordinal)
            && char.IsWhiteSpace(normalized[digest.Length]);
    }

    private static bool RepoDigestsContainPinnedImage(
        string output,
        string pinnedImage)
    {
        try
        {
            using JsonDocument document = JsonDocument.Parse(output);
            if (document.RootElement.ValueKind != JsonValueKind.Array)
            {
                return false;
            }

            foreach (JsonElement repositoryDigest in document.RootElement.EnumerateArray())
            {
                if (repositoryDigest.ValueKind == JsonValueKind.String
                    && StringComparer.Ordinal.Equals(
                        repositoryDigest.GetString(),
                        pinnedImage))
                {
                    return true;
                }
            }

            return false;
        }
        catch (JsonException)
        {
            return false;
        }
    }

    private static bool IsDigest(string? value) =>
        value is not null
        && value.Length == 64
        && value.All(character =>
            character is >= '0' and <= '9' or >= 'a' and <= 'f');

    private static bool IsDigestPinnedImage(string? value) =>
        value is not null
        && value.Contains("@sha256:", StringComparison.Ordinal)
        && IsDigest(value[(value.LastIndexOf("@sha256:", StringComparison.Ordinal)
            + "@sha256:".Length)..]);

    private static WindowsNodeCapabilityReport EmptyReport(string failureCode) =>
        new(
            Array.Empty<NodeCapability>(),
            RevitBridgeAvailable: false,
            Wsl2Available: false,
            DockerLinuxEngineAvailable: false,
            WorkspaceStorageSecure: false,
            ResourceHeadroomAvailable: false,
            IfcHelperVerified: false,
            IfcImageVerified: false,
            [failureCode]);
}
