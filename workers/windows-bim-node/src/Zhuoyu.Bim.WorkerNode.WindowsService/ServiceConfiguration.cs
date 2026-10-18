using System.Security.Cryptography.X509Certificates;
using Microsoft.Extensions.Configuration;
using Zhuoyu.Bim.WorkerNode.Core;

namespace Zhuoyu.Bim.WorkerNode.WindowsService;

public sealed record ServiceConfiguration(
    WorkerNodeOptions Node,
    string StateRoot,
    string AgentVersion,
    string AgentBuildDigest,
    WindowsBimWorkerClientOptions Client,
    WorkerSlotLimits Slots,
    TimeSpan PublicationPollInterval,
    TimeSpan EmptyClaimDelay,
    TimeSpan FailureBackoffMinimum,
    TimeSpan FailureBackoffMaximum,
    TimeSpan GracefulDrainTimeout)
{
    public bool Enabled { get; init; }

    public static ServiceConfiguration Load(IConfiguration configuration)
    {
        ArgumentNullException.ThrowIfNull(configuration);

        var node = new WorkerNodeOptions
        {
            NodeId = Require(configuration, nameof(WorkerNodeOptions.NodeId)),
            WorkspaceRoot = Require(
                configuration,
                nameof(WorkerNodeOptions.WorkspaceRoot)),
            QuarantineRoot = Require(
                configuration,
                nameof(WorkerNodeOptions.QuarantineRoot)),
            WindowsServiceSid = Require(
                configuration,
                nameof(WorkerNodeOptions.WindowsServiceSid)),
            MaxConcurrentAttempts = ReadInt(
                configuration,
                nameof(WorkerNodeOptions.MaxConcurrentAttempts),
                1),
            RevitBridgeExecutablePath = ReadOptional(
                configuration,
                nameof(WorkerNodeOptions.RevitBridgeExecutablePath)),
            WslExecutablePath = ReadOptional(
                configuration,
                nameof(WorkerNodeOptions.WslExecutablePath)),
            DockerExecutablePath = ReadOptional(
                configuration,
                nameof(WorkerNodeOptions.DockerExecutablePath)),
            PowerShellExecutablePath = ReadOptional(
                configuration,
                nameof(WorkerNodeOptions.PowerShellExecutablePath)),
            DedicatedWslDistribution = ReadOptional(
                configuration,
                nameof(WorkerNodeOptions.DedicatedWslDistribution)),
            WslWorkspaceRoot = ReadOptional(
                configuration,
                nameof(WorkerNodeOptions.WslWorkspaceRoot)),
            WslPythonExecutablePath = ReadOptional(
                configuration,
                nameof(WorkerNodeOptions.WslPythonExecutablePath)),
            WslDockerExecutablePath = ReadOptional(
                configuration,
                nameof(WorkerNodeOptions.WslDockerExecutablePath)),
            IfcHelperPath = ReadOptional(
                configuration,
                nameof(WorkerNodeOptions.IfcHelperPath)),
            IfcHelperSha256 = ReadOptional(
                configuration,
                nameof(WorkerNodeOptions.IfcHelperSha256)),
            IfcContainerImage = ReadOptional(
                configuration,
                nameof(WorkerNodeOptions.IfcContainerImage)),
            IfcCanonicalConfigDirectory = ReadOptional(
                configuration,
                nameof(WorkerNodeOptions.IfcCanonicalConfigDirectory)),
            IfcCanonicalConfigReleaseIdentity = ReadOptional(
                configuration,
                nameof(WorkerNodeOptions.IfcCanonicalConfigReleaseIdentity)),
            RevitBridgeExecutableSha256 = ReadOptional(
                configuration,
                nameof(WorkerNodeOptions.RevitBridgeExecutableSha256)),
            RevitBridgeVersion = ReadOptional(
                configuration,
                nameof(WorkerNodeOptions.RevitBridgeVersion)),
            RevitExporterVersion = ReadOptional(
                configuration,
                nameof(WorkerNodeOptions.RevitExporterVersion)),
            CapabilityCommandTimeoutSeconds = ReadInt(
                configuration,
                nameof(WorkerNodeOptions.CapabilityCommandTimeoutSeconds),
                10),
            CapabilityMaximumOutputBytes = ReadInt(
                configuration,
                nameof(WorkerNodeOptions.CapabilityMaximumOutputBytes),
                32768),
            MinimumFreeResourcePercent = ReadInt(
                configuration,
                nameof(WorkerNodeOptions.MinimumFreeResourcePercent),
                20),
            UnencryptedWorkspaceRiskAcceptanceId = ReadOptional(
                configuration,
                nameof(WorkerNodeOptions.UnencryptedWorkspaceRiskAcceptanceId)),
        }.Validate();

        string stateRoot = WorkerNodeOptions.RequireLocalAbsolutePath(
            Require(configuration, "StateRoot"),
            "StateRoot");
        string agentVersion = RequireSafeText(
            Require(configuration, "AgentVersion"),
            "AgentVersion",
            96);
        string agentBuildDigest = RequireDigest(
            Require(configuration, "AgentBuildDigest"),
            "AgentBuildDigest");
        string gateway = Require(configuration, "GatewayBaseAddress");
        if (!Uri.TryCreate(gateway, UriKind.Absolute, out Uri? gatewayUri))
        {
            throw MissingOrInvalid("GatewayBaseAddress");
        }

        var client = new WindowsBimWorkerClientOptions(
            gatewayUri,
            Require(configuration, "CertificateThumbprint"),
            X509StoreLocation(configuration["CertificateStoreLocation"]));
        bool enabled = ReadBool(configuration, "Enabled", false);
        int configuredRvtSlots = ReadInt(configuration, "MaxRvtSlots", 0);
        if (configuredRvtSlots != 0)
        {
            throw MissingOrInvalid("MaxRvtSlots");
        }

        var slots = new WorkerSlotLimits(
            RvtConversions: 0,
            IfcConversions: ReadInt(configuration, "MaxIfcSlots", 0),
            SourceDownloads: ReadInt(configuration, "MaxDownloadSlots", 1),
            ArtifactUploads: ReadInt(configuration, "MaxUploadSlots", 1))
            .Validate();
        if (!enabled && slots.IfcConversions != 0)
        {
            throw MissingOrInvalid("Enabled");
        }
        if (enabled && slots.IfcConversions == 0)
        {
            throw MissingOrInvalid("MaxIfcSlots");
        }
        if (slots.RvtConversions + slots.IfcConversions
            > node.MaxConcurrentAttempts)
        {
            throw new InvalidOperationException(
                "Configured conversion slots exceed MaxConcurrentAttempts.");
        }
        if (slots.IfcConversions > 0
            && string.IsNullOrWhiteSpace(node.WslExecutablePath))
        {
            throw new InvalidOperationException(
                "An enabled IFC slot requires the complete release-pinned IFC configuration.");
        }
        return new ServiceConfiguration(
            node,
            stateRoot,
            agentVersion,
            agentBuildDigest,
            client,
            slots,
            Seconds(configuration, "PublicationPollSeconds", 2, 1, 60),
            Seconds(configuration, "EmptyClaimDelaySeconds", 5, 1, 300),
            Seconds(configuration, "FailureBackoffMinimumSeconds", 2, 1, 300),
            Seconds(configuration, "FailureBackoffMaximumSeconds", 60, 2, 900),
            Seconds(configuration, "GracefulDrainTimeoutSeconds", 30, 5, 300))
        { Enabled = enabled }
            .ValidateIntervals();
    }

    public BimWorkerNodeRuntimeOptions ToRuntimeOptions() => new(
        StateRoot,
        Node.WorkspaceRoot,
        Node.WindowsServiceSid!,
        Node.NodeId,
        AgentBuildDigest,
        PublicationPollInterval);

    private ServiceConfiguration ValidateIntervals()
    {
        if (FailureBackoffMaximum < FailureBackoffMinimum)
        {
            throw new InvalidOperationException(
                "FailureBackoffMaximumSeconds must not be less than FailureBackoffMinimumSeconds.");
        }

        return this;
    }

    private static string Require(IConfiguration configuration, string name)
    {
        string? value = configuration[name];
        if (string.IsNullOrWhiteSpace(value))
        {
            throw MissingOrInvalid(name);
        }

        return value.Trim();
    }

    private static string? ReadOptional(
        IConfiguration configuration,
        string name)
    {
        string? value = configuration[name];
        return string.IsNullOrWhiteSpace(value) ? null : value.Trim();
    }

    private static int ReadInt(
        IConfiguration configuration,
        string name,
        int fallback)
    {
        string? raw = configuration[name];
        if (string.IsNullOrWhiteSpace(raw)) return fallback;
        return int.TryParse(
            raw,
            System.Globalization.NumberStyles.None,
            System.Globalization.CultureInfo.InvariantCulture,
            out int value)
            ? value
            : throw MissingOrInvalid(name);
    }

    private static bool ReadBool(
        IConfiguration configuration,
        string name,
        bool fallback)
    {
        string? raw = configuration[name];
        if (string.IsNullOrWhiteSpace(raw)) return fallback;
        return bool.TryParse(raw, out bool value)
            ? value
            : throw MissingOrInvalid(name);
    }

    private static TimeSpan Seconds(
        IConfiguration configuration,
        string name,
        int fallback,
        int minimum,
        int maximum)
    {
        int value = ReadInt(configuration, name, fallback);
        if (value < minimum || value > maximum)
        {
            throw MissingOrInvalid(name);
        }

        return TimeSpan.FromSeconds(value);
    }

    private static StoreLocation X509StoreLocation(string? raw) =>
        raw switch
        {
            null or "" or "LocalMachine" => StoreLocation.LocalMachine,
            _ => throw MissingOrInvalid("CertificateStoreLocation"),
        };

    private static string RequireSafeText(
        string value,
        string name,
        int maximumLength)
    {
        if (value.Length > maximumLength || value.Any(char.IsControl))
        {
            throw MissingOrInvalid(name);
        }

        return value;
    }

    private static string RequireDigest(string value, string name)
    {
        if (value.Length != 64
            || value.Any(character => character is not (
                >= '0' and <= '9' or >= 'a' and <= 'f')))
        {
            throw MissingOrInvalid(name);
        }

        return value;
    }

    private static InvalidOperationException MissingOrInvalid(string name) =>
        new($"Required worker configuration '{name}' is missing or invalid.");
}
