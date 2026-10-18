using System.Text.RegularExpressions;

namespace Zhuoyu.Bim.WorkerNode.WindowsService;

public sealed partial class WorkerNodeOptions
{
    public string NodeId { get; init; } = string.Empty;

    public string WorkspaceRoot { get; init; } = string.Empty;

    public string QuarantineRoot { get; init; } = string.Empty;

    public int MaxConcurrentAttempts { get; init; } = 1;

    public string? RevitBridgeExecutablePath { get; init; }

    public string? WslExecutablePath { get; init; }

    public string? DockerExecutablePath { get; init; }

    public string? PowerShellExecutablePath { get; init; }

    public string? WindowsServiceSid { get; init; }

    public string? DedicatedWslDistribution { get; init; }

    public string? WslWorkspaceRoot { get; init; }

    public string? WslPythonExecutablePath { get; init; }

    public string? WslDockerExecutablePath { get; init; }

    public string? IfcHelperPath { get; init; }

    public string? IfcHelperSha256 { get; init; }

    public string? IfcContainerImage { get; init; }

    public string? IfcCanonicalConfigDirectory { get; init; }

    public string? IfcCanonicalConfigReleaseIdentity { get; init; }

    public string? RevitBridgeExecutableSha256 { get; init; }

    public string? RevitBridgeVersion { get; init; }

    public string? RevitExporterVersion { get; init; }

    public int CapabilityCommandTimeoutSeconds { get; init; } = 10;

    public int CapabilityMaximumOutputBytes { get; init; } = 32768;

    public int MinimumFreeResourcePercent { get; init; } = 20;

    public string? UnencryptedWorkspaceRiskAcceptanceId { get; init; }

    public WorkerNodeOptions Validate()
    {
        if (!NodeIdRegex().IsMatch(NodeId))
        {
            throw new ArgumentException(
                "NodeId must be an opaque bimnode_ handle.",
                nameof(NodeId));
        }

        _ = ValidateWorkspaceRoots(WorkspaceRoot, QuarantineRoot);

        if (MaxConcurrentAttempts is < 1 or > 32)
        {
            throw new ArgumentOutOfRangeException(
                nameof(MaxConcurrentAttempts),
                "MaxConcurrentAttempts must be between 1 and 32.");
        }

        RequireOptionalExecutablePath(
            RevitBridgeExecutablePath,
            nameof(RevitBridgeExecutablePath));
        RequireOptionalExecutablePath(
            WslExecutablePath,
            nameof(WslExecutablePath));
        RequireOptionalExecutablePath(
            DockerExecutablePath,
            nameof(DockerExecutablePath));
        RequireOptionalExecutablePath(
            PowerShellExecutablePath,
            nameof(PowerShellExecutablePath));

        if (CapabilityCommandTimeoutSeconds is < 1 or > 30)
        {
            throw new ArgumentOutOfRangeException(
                nameof(CapabilityCommandTimeoutSeconds),
                "Capability command timeout must be between 1 and 30 seconds.");
        }

        if (CapabilityMaximumOutputBytes is < 4096 or > 65536)
        {
            throw new ArgumentOutOfRangeException(
                nameof(CapabilityMaximumOutputBytes),
                "Capability command output limit must be between 4096 and 65536 bytes.");
        }

        if (MinimumFreeResourcePercent is < 20 or > 80)
        {
            throw new ArgumentOutOfRangeException(
                nameof(MinimumFreeResourcePercent),
                "Minimum free resource percentage must be between 20 and 80.");
        }

        if (UnencryptedWorkspaceRiskAcceptanceId is not null
            && !RiskAcceptanceIdRegex().IsMatch(
                UnencryptedWorkspaceRiskAcceptanceId))
        {
            throw new ArgumentException(
                "UnencryptedWorkspaceRiskAcceptanceId must be an explicit riskaccept_ identifier.",
                nameof(UnencryptedWorkspaceRiskAcceptanceId));
        }

        ValidateIfcConfiguration();
        ValidateRevitConfiguration();

        return this;
    }

    private void ValidateIfcConfiguration()
    {
        string?[] values =
        [
            WslExecutablePath,
            DedicatedWslDistribution,
            WslWorkspaceRoot,
            WslPythonExecutablePath,
            WslDockerExecutablePath,
            IfcHelperPath,
            IfcHelperSha256,
            IfcContainerImage,
            IfcCanonicalConfigDirectory,
            IfcCanonicalConfigReleaseIdentity,
        ];
        if (values.All(value => value is null))
        {
            return;
        }

        if (values.Any(string.IsNullOrWhiteSpace))
        {
            throw new ArgumentException(
                "IFC capability configuration must provide the complete dedicated WSL, helper, image, service SID, and encryption probe set.");
        }

        if (string.IsNullOrWhiteSpace(PowerShellExecutablePath)
            || string.IsNullOrWhiteSpace(WindowsServiceSid))
        {
            throw new ArgumentException(
                "IFC capability configuration requires the service SID and encryption probe executable.");
        }

        _ = WindowsNtfsAttemptWorkspaceSecurity.RequireWindowsServiceSid(
            WindowsServiceSid!);
        RequireSafeName(
            DedicatedWslDistribution!,
            nameof(DedicatedWslDistribution));
        RequireLinuxAbsolutePath(WslWorkspaceRoot!, nameof(WslWorkspaceRoot));
        RequireLinuxAbsolutePath(
            WslPythonExecutablePath!,
            nameof(WslPythonExecutablePath));
        RequireLinuxAbsolutePath(
            WslDockerExecutablePath!,
            nameof(WslDockerExecutablePath));
        RequireLinuxAbsolutePath(IfcHelperPath!, nameof(IfcHelperPath));
        RequireDigest(IfcHelperSha256!, nameof(IfcHelperSha256));
        RequireDigestPinnedImage(IfcContainerImage!, nameof(IfcContainerImage));
        _ = RequireLocalAbsolutePath(
            IfcCanonicalConfigDirectory,
            nameof(IfcCanonicalConfigDirectory));
        RequireSafeVersion(
            IfcCanonicalConfigReleaseIdentity!,
            nameof(IfcCanonicalConfigReleaseIdentity));
    }

    private void ValidateRevitConfiguration()
    {
        string?[] values =
        [
            RevitBridgeExecutablePath,
            RevitBridgeExecutableSha256,
            RevitBridgeVersion,
            RevitExporterVersion,
        ];
        if (values.All(value => value is null))
        {
            return;
        }

        if (values.Any(string.IsNullOrWhiteSpace))
        {
            throw new ArgumentException(
                "Revit capability configuration must provide the executable, digest, bridge version, and exporter version together.");
        }

        RequireDigest(
            RevitBridgeExecutableSha256!,
            nameof(RevitBridgeExecutableSha256));
        RequireSafeVersion(RevitBridgeVersion!, nameof(RevitBridgeVersion));
        RequireSafeVersion(RevitExporterVersion!, nameof(RevitExporterVersion));
    }

    internal static (string Workspace, string Quarantine) ValidateWorkspaceRoots(
        string workspaceRoot,
        string quarantineRoot)
    {
        string workspace = RequireLocalAbsolutePath(
            workspaceRoot,
            nameof(WorkspaceRoot));
        string quarantine = RequireLocalAbsolutePath(
            quarantineRoot,
            nameof(QuarantineRoot));
        if (!StringComparer.OrdinalIgnoreCase.Equals(
                Path.GetPathRoot(workspace),
                Path.GetPathRoot(quarantine)))
        {
            throw new ArgumentException(
                "WorkspaceRoot and QuarantineRoot must be on the same local volume.");
        }

        if (IsSameOrDescendant(workspace, quarantine)
            || IsSameOrDescendant(quarantine, workspace))
        {
            throw new ArgumentException(
                "WorkspaceRoot and QuarantineRoot must not overlap.");
        }

        return (workspace, quarantine);
    }

    internal static string RequireLocalAbsolutePath(
        string? value,
        string parameterName)
    {
        if (string.IsNullOrWhiteSpace(value)
            || !Path.IsPathFullyQualified(value)
            || value.StartsWith(@"\\", StringComparison.Ordinal)
            || value.StartsWith("//", StringComparison.Ordinal))
        {
            throw new ArgumentException(
                $"{parameterName} must be an absolute path on a local volume.",
                parameterName);
        }

        return Path.TrimEndingDirectorySeparator(Path.GetFullPath(value));
    }

    private static void RequireOptionalExecutablePath(
        string? value,
        string parameterName)
    {
        if (value is null)
        {
            return;
        }

        RequireLocalAbsolutePath(value, parameterName);
    }

    private static void RequireLinuxAbsolutePath(
        string value,
        string parameterName)
    {
        if (!value.StartsWith("/", StringComparison.Ordinal)
            || value.StartsWith("/mnt/", StringComparison.Ordinal)
            || value.Contains("..", StringComparison.Ordinal)
            || value.Any(char.IsControl)
            || value.Any(char.IsWhiteSpace))
        {
            throw new ArgumentException(
                $"{parameterName} must be a fixed absolute WSL path outside /mnt.",
                parameterName);
        }
    }

    private static void RequireSafeName(string value, string parameterName)
    {
        if (!SafeNameRegex().IsMatch(value))
        {
            throw new ArgumentException(
                $"{parameterName} contains unsupported characters.",
                parameterName);
        }
    }

    private static void RequireSafeVersion(string value, string parameterName)
    {
        if (!SafeVersionRegex().IsMatch(value))
        {
            throw new ArgumentException(
                $"{parameterName} contains unsupported characters.",
                parameterName);
        }
    }

    private static void RequireDigest(string value, string parameterName)
    {
        if (!DigestRegex().IsMatch(value))
        {
            throw new ArgumentException(
                $"{parameterName} must be a lowercase SHA-256 digest.",
                parameterName);
        }
    }

    private static void RequireDigestPinnedImage(
        string value,
        string parameterName)
    {
        int separator = value.LastIndexOf("@sha256:", StringComparison.Ordinal);
        if (separator <= 0
            || !DigestRegex().IsMatch(value[(separator + "@sha256:".Length)..])
            || value.Any(char.IsControl)
            || value.Any(char.IsWhiteSpace))
        {
            throw new ArgumentException(
                $"{parameterName} must be pinned by an exact sha256 digest.",
                parameterName);
        }
    }

    private static bool IsSameOrDescendant(string candidate, string root)
    {
        if (StringComparer.OrdinalIgnoreCase.Equals(candidate, root))
        {
            return true;
        }

        string prefix = root + Path.DirectorySeparatorChar;
        return candidate.StartsWith(prefix, StringComparison.OrdinalIgnoreCase);
    }

    [GeneratedRegex("^bimnode_[0-9a-f]{64}$", RegexOptions.CultureInvariant)]
    private static partial Regex NodeIdRegex();

    [GeneratedRegex("^[A-Za-z0-9._-]{1,64}$", RegexOptions.CultureInvariant)]
    private static partial Regex SafeNameRegex();

    [GeneratedRegex("^[A-Za-z0-9._+-]{1,96}$", RegexOptions.CultureInvariant)]
    private static partial Regex SafeVersionRegex();

    [GeneratedRegex("^[0-9a-f]{64}$", RegexOptions.CultureInvariant)]
    private static partial Regex DigestRegex();

    [GeneratedRegex(
        "^riskaccept_[0-9A-Za-z._-]{8,96}$",
        RegexOptions.CultureInvariant)]
    private static partial Regex RiskAcceptanceIdRegex();
}
