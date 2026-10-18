using System.Text.Json.Serialization;

namespace Zhuoyu.Bim.WorkerNode.Protocol.V1;

public enum ToolKind
{
    WORKER_AGENT,
    REVIT,
    IFC_OPEN_SHELL,
    BIM_FRAGMENTS,
    WSL,
}

public enum RegistrationDecision
{
    ACCEPTED,
    ROTATE_CERTIFICATE,
    UPGRADE_AGENT,
    REJECTED,
}

public enum NodeRuntimeState
{
    ACTIVE,
    DRAINING,
}

public enum DrainMode
{
    GRACEFUL,
    EMERGENCY,
}

public enum DrainReason
{
    OPERATOR_REQUEST,
    LOW_WORK_DISK,
    LOW_MEMORY,
    CERTIFICATE_ROTATION,
    SOFTWARE_UPDATE,
    HEALTH_CHECK_FAILED,
}

public enum LocalAttemptPhase
{
    CLAIMED,
    DOWNLOADING,
    CONVERTING,
    UPLOADING,
    AWAITING_PUBLICATION,
    CLEANING,
}

public enum HeartbeatDirective
{
    CONTINUE,
    DRAIN,
    ROTATE_CERTIFICATE,
    UPGRADE_AGENT,
}

public sealed record ToolIdentity
{
    [JsonConstructor]
    public ToolIdentity(ToolKind tool, string? version, string? buildDigest)
    {
        Tool = Enum.IsDefined(tool)
            ? tool
            : throw new ArgumentOutOfRangeException(nameof(tool));
        Version = ProtocolValidation.RequireSafeText(version, nameof(version), 96);
        BuildDigest = ProtocolValidation.RequireDigest(
            buildDigest,
            nameof(buildDigest));
    }

    [JsonInclude]
    [JsonRequired]
    public ToolKind Tool { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string Version { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string BuildDigest { get; private init; }
}

public sealed record ResourceCapacity
{
    [JsonConstructor]
    public ResourceCapacity(
        int cpuCores,
        int logicalProcessors,
        long totalMemoryBytes,
        long freeMemoryBytes,
        long totalWorkDiskBytes,
        long freeWorkDiskBytes,
        int maxRvtSlots,
        int maxIfcSlots,
        int maxDownloadSlots,
        int maxUploadSlots)
    {
        if (cpuCores < 1 || logicalProcessors < cpuCores)
        {
            throw new ArgumentException(
                "logicalProcessors must be at least cpuCores and both must be positive.");
        }
        if (totalMemoryBytes <= 0
            || freeMemoryBytes < 0
            || freeMemoryBytes > totalMemoryBytes)
        {
            throw new ArgumentException(
                "freeMemoryBytes must be between zero and totalMemoryBytes.");
        }
        if (totalWorkDiskBytes <= 0
            || freeWorkDiskBytes < 0
            || freeWorkDiskBytes > totalWorkDiskBytes)
        {
            throw new ArgumentException(
                "freeWorkDiskBytes must be between zero and totalWorkDiskBytes.");
        }
        if (maxRvtSlots < 0
            || maxIfcSlots < 0
            || maxDownloadSlots < 1
            || maxUploadSlots < 1)
        {
            throw new ArgumentException(
                "Conversion slots must be non-negative and transfer slots positive.");
        }

        CpuCores = cpuCores;
        LogicalProcessors = logicalProcessors;
        TotalMemoryBytes = totalMemoryBytes;
        FreeMemoryBytes = freeMemoryBytes;
        TotalWorkDiskBytes = totalWorkDiskBytes;
        FreeWorkDiskBytes = freeWorkDiskBytes;
        MaxRvtSlots = maxRvtSlots;
        MaxIfcSlots = maxIfcSlots;
        MaxDownloadSlots = maxDownloadSlots;
        MaxUploadSlots = maxUploadSlots;
    }

    [JsonInclude, JsonRequired]
    public int CpuCores { get; private init; }

    [JsonInclude, JsonRequired]
    public int LogicalProcessors { get; private init; }

    [JsonInclude, JsonRequired]
    public long TotalMemoryBytes { get; private init; }

    [JsonInclude, JsonRequired]
    public long FreeMemoryBytes { get; private init; }

    [JsonInclude, JsonRequired]
    public long TotalWorkDiskBytes { get; private init; }

    [JsonInclude, JsonRequired]
    public long FreeWorkDiskBytes { get; private init; }

    [JsonInclude, JsonRequired]
    public int MaxRvtSlots { get; private init; }

    [JsonInclude, JsonRequired]
    public int MaxIfcSlots { get; private init; }

    [JsonInclude, JsonRequired]
    public int MaxDownloadSlots { get; private init; }

    [JsonInclude, JsonRequired]
    public int MaxUploadSlots { get; private init; }
}

public sealed record CapabilityReport
{
    [JsonConstructor]
    public CapabilityReport(
        string? nodeId,
        string? agentVersion,
        string? agentBuildDigest,
        string? operatingSystem,
        string? operatingSystemBuild,
        IReadOnlyList<NodeCapability>? capabilities,
        IReadOnlyList<ToolIdentity>? tools,
        ResourceCapacity? resources,
        DateTimeOffset observedAt)
    {
        NodeId = ProtocolValidation.RequireHandle(nodeId, "bimnode_", nameof(nodeId));
        AgentVersion = ProtocolValidation.RequireSafeText(
            agentVersion,
            nameof(agentVersion),
            96);
        AgentBuildDigest = ProtocolValidation.RequireDigest(
            agentBuildDigest,
            nameof(agentBuildDigest));
        OperatingSystem = ProtocolValidation.RequireSafeText(
            operatingSystem,
            nameof(operatingSystem),
            128);
        OperatingSystemBuild = ProtocolValidation.RequireSafeText(
            operatingSystemBuild,
            nameof(operatingSystemBuild),
            128);

        NodeCapability[] suppliedCapabilities = capabilities?.ToArray()
            ?? throw new ArgumentNullException(nameof(capabilities));
        NodeCapability[] canonicalCapabilities = suppliedCapabilities
            .Distinct()
            .Order()
            .ToArray();
        if (!suppliedCapabilities.SequenceEqual(canonicalCapabilities))
        {
            throw new ArgumentException(
                "capabilities must be unique and in canonical order.",
                nameof(capabilities));
        }

        ToolIdentity[] suppliedTools = tools?.ToArray()
            ?? throw new ArgumentNullException(nameof(tools));
        ToolIdentity[] canonicalTools = suppliedTools
            .OrderBy(tool => tool.Tool)
            .ToArray();
        if (canonicalTools.Select(tool => tool.Tool).Distinct().Count()
            != canonicalTools.Length)
        {
            throw new ArgumentException(
                "tools cannot repeat a tool kind.",
                nameof(tools));
        }

        Resources = resources ?? throw new ArgumentNullException(nameof(resources));
        if (canonicalCapabilities.Contains(NodeCapability.IFC_OPEN_SOURCE)
            && Resources.MaxIfcSlots < 1)
        {
            throw new ArgumentException(
                "IFC_OPEN_SOURCE requires at least one IFC slot.",
                nameof(capabilities));
        }
        if (canonicalCapabilities.Contains(NodeCapability.REVIT_BRIDGE)
            && Resources.MaxRvtSlots < 1)
        {
            throw new ArgumentException(
                "REVIT_BRIDGE requires at least one RVT slot.",
                nameof(capabilities));
        }

        Capabilities = Array.AsReadOnly(canonicalCapabilities);
        Tools = Array.AsReadOnly(canonicalTools);
        ObservedAt = observedAt;
    }

    [JsonInclude, JsonRequired]
    public string NodeId { get; private init; }

    [JsonInclude, JsonRequired]
    public string AgentVersion { get; private init; }

    [JsonInclude, JsonRequired]
    public string AgentBuildDigest { get; private init; }

    [JsonInclude, JsonRequired]
    public string OperatingSystem { get; private init; }

    [JsonInclude, JsonRequired]
    public string OperatingSystemBuild { get; private init; }

    [JsonInclude, JsonRequired]
    public IReadOnlyList<NodeCapability> Capabilities { get; private init; }

    [JsonInclude, JsonRequired]
    public IReadOnlyList<ToolIdentity> Tools { get; private init; }

    [JsonInclude, JsonRequired]
    public ResourceCapacity Resources { get; private init; }

    [JsonInclude, JsonRequired]
    public DateTimeOffset ObservedAt { get; private init; }
}

public sealed record NodeRegistrationRequest
{
    [JsonConstructor]
    public NodeRegistrationRequest(Metadata? metadata, CapabilityReport? report)
    {
        Metadata = metadata ?? throw new ArgumentNullException(nameof(metadata));
        Report = report ?? throw new ArgumentNullException(nameof(report));
    }

    [JsonInclude, JsonRequired]
    public Metadata Metadata { get; private init; }

    [JsonInclude, JsonRequired]
    public CapabilityReport Report { get; private init; }
}

public sealed record NodeRegistrationResponse
{
    [JsonConstructor]
    public NodeRegistrationResponse(
        Metadata? metadata,
        string? nodeId,
        RegistrationDecision decision,
        DateTimeOffset? nextHeartbeatAt,
        DateTimeOffset serverTime)
    {
        Metadata = metadata ?? throw new ArgumentNullException(nameof(metadata));
        NodeId = ProtocolValidation.RequireHandle(nodeId, "bimnode_", nameof(nodeId));
        Decision = Enum.IsDefined(decision)
            ? decision
            : throw new ArgumentOutOfRangeException(nameof(decision));
        if (decision == RegistrationDecision.ACCEPTED)
        {
            if (nextHeartbeatAt is null || nextHeartbeatAt <= serverTime)
            {
                throw new ArgumentException(
                    "ACCEPTED requires a future nextHeartbeatAt.",
                    nameof(nextHeartbeatAt));
            }
        }
        else if (nextHeartbeatAt is not null)
        {
            throw new ArgumentException(
                "A non-accepted registration cannot schedule heartbeat.",
                nameof(nextHeartbeatAt));
        }

        NextHeartbeatAt = nextHeartbeatAt;
        ServerTime = serverTime;
    }

    [JsonInclude, JsonRequired]
    public Metadata Metadata { get; private init; }

    [JsonInclude, JsonRequired]
    public string NodeId { get; private init; }

    [JsonInclude, JsonRequired]
    public RegistrationDecision Decision { get; private init; }

    [JsonInclude, JsonRequired]
    public DateTimeOffset? NextHeartbeatAt { get; private init; }

    [JsonInclude, JsonRequired]
    public DateTimeOffset ServerTime { get; private init; }
}

public sealed record ActiveAttemptHeartbeat
{
    [JsonConstructor]
    public ActiveAttemptHeartbeat(
        WorkerBinding? binding,
        LocalAttemptPhase phase,
        int progressBasisPoints,
        DateTimeOffset observedAt)
    {
        Binding = binding ?? throw new ArgumentNullException(nameof(binding));
        Phase = Enum.IsDefined(phase)
            ? phase
            : throw new ArgumentOutOfRangeException(nameof(phase));
        if (progressBasisPoints is < 0 or > 10_000)
        {
            throw new ArgumentOutOfRangeException(
                nameof(progressBasisPoints),
                progressBasisPoints,
                "progressBasisPoints must be between zero and 10000.");
        }
        ProgressBasisPoints = progressBasisPoints;
        ObservedAt = observedAt;
    }

    [JsonInclude, JsonRequired]
    public WorkerBinding Binding { get; private init; }

    [JsonInclude, JsonRequired]
    public LocalAttemptPhase Phase { get; private init; }

    [JsonInclude, JsonRequired]
    public int ProgressBasisPoints { get; private init; }

    [JsonInclude, JsonRequired]
    public DateTimeOffset ObservedAt { get; private init; }
}

public sealed record NodeHeartbeatRequest
{
    [JsonConstructor]
    public NodeHeartbeatRequest(
        Metadata? metadata,
        string? nodeId,
        NodeRuntimeState state,
        IReadOnlyList<ActiveAttemptHeartbeat>? attempts,
        ResourceCapacity? resources)
    {
        Metadata = metadata ?? throw new ArgumentNullException(nameof(metadata));
        NodeId = ProtocolValidation.RequireHandle(nodeId, "bimnode_", nameof(nodeId));
        State = Enum.IsDefined(state)
            ? state
            : throw new ArgumentOutOfRangeException(nameof(state));
        ActiveAttemptHeartbeat[] supplied = attempts?.ToArray()
            ?? throw new ArgumentNullException(nameof(attempts));
        if (supplied.Any(attempt => !StringComparer.Ordinal.Equals(
                attempt.Binding.NodeId,
                NodeId)))
        {
            throw new ArgumentException(
                "Heartbeat attempts must belong to the reporting node.",
                nameof(attempts));
        }
        if (supplied.Select(attempt => attempt.Binding.AttemptHandle)
            .Distinct(StringComparer.Ordinal)
            .Count() != supplied.Length)
        {
            throw new ArgumentException(
                "Heartbeat cannot repeat an attempt handle.",
                nameof(attempts));
        }
        Attempts = Array.AsReadOnly(supplied);
        Resources = resources ?? throw new ArgumentNullException(nameof(resources));
    }

    [JsonInclude, JsonRequired]
    public Metadata Metadata { get; private init; }

    [JsonInclude, JsonRequired]
    public string NodeId { get; private init; }

    [JsonInclude, JsonRequired]
    public NodeRuntimeState State { get; private init; }

    [JsonInclude, JsonRequired]
    public IReadOnlyList<ActiveAttemptHeartbeat> Attempts { get; private init; }

    [JsonInclude, JsonRequired]
    public ResourceCapacity Resources { get; private init; }
}

public sealed record NodeHeartbeatResponse
{
    [JsonConstructor]
    public NodeHeartbeatResponse(
        Metadata? metadata,
        string? nodeId,
        HeartbeatDirective directive,
        DateTimeOffset nextHeartbeatAt,
        DateTimeOffset serverTime)
    {
        Metadata = metadata ?? throw new ArgumentNullException(nameof(metadata));
        NodeId = ProtocolValidation.RequireHandle(nodeId, "bimnode_", nameof(nodeId));
        Directive = Enum.IsDefined(directive)
            ? directive
            : throw new ArgumentOutOfRangeException(nameof(directive));
        if (nextHeartbeatAt <= serverTime)
        {
            throw new ArgumentException(
                "Heartbeat response requires a future nextHeartbeatAt.",
                nameof(nextHeartbeatAt));
        }
        NextHeartbeatAt = nextHeartbeatAt;
        ServerTime = serverTime;
    }

    [JsonInclude, JsonRequired]
    public Metadata Metadata { get; private init; }

    [JsonInclude, JsonRequired]
    public string NodeId { get; private init; }

    [JsonInclude, JsonRequired]
    public HeartbeatDirective Directive { get; private init; }

    [JsonInclude, JsonRequired]
    public DateTimeOffset NextHeartbeatAt { get; private init; }

    [JsonInclude, JsonRequired]
    public DateTimeOffset ServerTime { get; private init; }
}

public sealed record NodeDrainRequest
{
    [JsonConstructor]
    public NodeDrainRequest(
        Metadata? metadata,
        string? nodeId,
        DrainMode mode,
        DrainReason reason)
    {
        Metadata = metadata ?? throw new ArgumentNullException(nameof(metadata));
        NodeId = ProtocolValidation.RequireHandle(nodeId, "bimnode_", nameof(nodeId));
        Mode = Enum.IsDefined(mode)
            ? mode
            : throw new ArgumentOutOfRangeException(nameof(mode));
        Reason = Enum.IsDefined(reason)
            ? reason
            : throw new ArgumentOutOfRangeException(nameof(reason));
    }

    [JsonInclude, JsonRequired]
    public Metadata Metadata { get; private init; }

    [JsonInclude, JsonRequired]
    public string NodeId { get; private init; }

    [JsonInclude, JsonRequired]
    public DrainMode Mode { get; private init; }

    [JsonInclude, JsonRequired]
    public DrainReason Reason { get; private init; }
}

public sealed record NodeDrainResponse
{
    [JsonConstructor]
    public NodeDrainResponse(
        Metadata? metadata,
        string? nodeId,
        bool accepted,
        DateTimeOffset serverTime)
    {
        Metadata = metadata ?? throw new ArgumentNullException(nameof(metadata));
        NodeId = ProtocolValidation.RequireHandle(nodeId, "bimnode_", nameof(nodeId));
        Accepted = accepted;
        ServerTime = serverTime;
    }

    [JsonInclude, JsonRequired]
    public Metadata Metadata { get; private init; }

    [JsonInclude, JsonRequired]
    public string NodeId { get; private init; }

    [JsonInclude, JsonRequired]
    public bool Accepted { get; private init; }

    [JsonInclude, JsonRequired]
    public DateTimeOffset ServerTime { get; private init; }
}
