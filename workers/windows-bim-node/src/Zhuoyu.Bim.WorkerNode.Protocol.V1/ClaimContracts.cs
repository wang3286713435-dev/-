using System.Text.Json.Serialization;

namespace Zhuoyu.Bim.WorkerNode.Protocol.V1;

public enum NodeCapability
{
    IFC_OPEN_SOURCE,
    REVIT_BRIDGE,
}

public enum SourceFormat
{
    IFC,
    RVT,
}

public enum ClaimDisposition
{
    CLAIMED,
    NO_WORK,
    DRAINED,
}

public sealed record AttemptClaimRequest
{
    [JsonConstructor]
    public AttemptClaimRequest(
        Metadata? metadata,
        string? nodeId,
        string? agentBuildDigest,
        IReadOnlyList<NodeCapability>? capabilities,
        int availableRvtSlots,
        int availableIfcSlots)
    {
        Metadata = metadata ?? throw new ArgumentNullException(nameof(metadata));
        NodeId = ProtocolValidation.RequireHandle(
            nodeId,
            "bimnode_",
            nameof(nodeId));
        AgentBuildDigest = ProtocolValidation.RequireDigest(
            agentBuildDigest,
            nameof(agentBuildDigest));
        NodeCapability[] supplied = capabilities?.ToArray()
            ?? throw new ArgumentNullException(nameof(capabilities));
        NodeCapability[] canonical = supplied.Distinct().Order().ToArray();
        if (supplied.Length == 0 || !supplied.SequenceEqual(canonical))
        {
            throw new ArgumentException(
                "capabilities must be unique and in canonical order.",
                nameof(capabilities));
        }

        if (availableRvtSlots < 0 || availableIfcSlots < 0)
        {
            throw new ArgumentOutOfRangeException(
                nameof(availableRvtSlots),
                "available conversion slots must be non-negative.");
        }

        if (supplied.Contains(NodeCapability.REVIT_BRIDGE)
            && availableRvtSlots < 1)
        {
            throw new ArgumentException(
                "REVIT_BRIDGE claim requires an available RVT slot.",
                nameof(availableRvtSlots));
        }

        if (supplied.Contains(NodeCapability.IFC_OPEN_SOURCE)
            && availableIfcSlots < 1)
        {
            throw new ArgumentException(
                "IFC_OPEN_SOURCE claim requires an available IFC slot.",
                nameof(availableIfcSlots));
        }

        Capabilities = Array.AsReadOnly(supplied);
        AvailableRvtSlots = availableRvtSlots;
        AvailableIfcSlots = availableIfcSlots;
    }

    [JsonInclude]
    [JsonRequired]
    public Metadata Metadata { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string NodeId { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string AgentBuildDigest { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public IReadOnlyList<NodeCapability> Capabilities { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public int AvailableRvtSlots { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public int AvailableIfcSlots { get; private init; }
}

public enum BimProfile
{
    THUMBNAIL,
    QUICK_3D,
    BIM_VIEW,
    LEGACY_BIM,
}

public enum BimArtifactPayloadSlot
{
    FRAGMENTS_MODEL,
    PROPERTIES,
    RELATIONS,
    COMPONENT_INDEX,
    MODEL_METADATA,
    QUALITY_REPORT,
    THUMBNAIL_IMAGE,
    PREVIEW_IMAGE,
}

public sealed record SourceDescriptor
{
    [JsonConstructor]
    public SourceDescriptor(
        string? sourceHandle,
        string? projectHandle,
        string? modelHandle,
        string? fileHandle,
        string? revisionHandle,
        string? sourceBindingDigest,
        SourceFormat format,
        long sizeBytes,
        string? contentSha256,
        string? contentType)
    {
        SourceHandle = ProtocolValidation.RequireHandle(
            sourceHandle,
            "bimsource_",
            nameof(sourceHandle));
        ProjectHandle = ProtocolValidation.RequireHandle(
            projectHandle,
            "bimproject_",
            nameof(projectHandle));
        ModelHandle = ProtocolValidation.RequireHandle(
            modelHandle,
            "bimmodel_",
            nameof(modelHandle));
        FileHandle = ProtocolValidation.RequireHandle(
            fileHandle,
            "bimfile_",
            nameof(fileHandle));
        RevisionHandle = ProtocolValidation.RequireHandle(
            revisionHandle,
            "bimrevision_",
            nameof(revisionHandle));
        SourceBindingDigest = ProtocolValidation.RequireDigest(
            sourceBindingDigest,
            nameof(sourceBindingDigest));
        Format = Enum.IsDefined(format)
            ? format
            : throw new ArgumentOutOfRangeException(nameof(format));
        SizeBytes = ProtocolValidation.RequirePositive(sizeBytes, nameof(sizeBytes));
        ContentSha256 = ProtocolValidation.RequireDigest(
            contentSha256,
            nameof(contentSha256));

        bool supportedContentType = format switch
        {
            SourceFormat.IFC => contentType is
                "application/ifc" or "application/x-step" or "model/ifc",
            SourceFormat.RVT => contentType is "application/vnd.autodesk.revit",
            _ => false,
        };
        ContentType = supportedContentType
            ? contentType!
            : throw new ArgumentException(
                $"contentType does not match {format} source format.",
                nameof(contentType));
    }

    [JsonInclude]
    [JsonRequired]
    public string SourceHandle { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string ProjectHandle { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string ModelHandle { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string FileHandle { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string RevisionHandle { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string SourceBindingDigest { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public SourceFormat Format { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public long SizeBytes { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string ContentSha256 { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string ContentType { get; private init; }
}

public sealed record ClaimedAttempt
{
    [JsonConstructor]
    public ClaimedAttempt(
        string? attemptCredential,
        string? nodeId,
        string? jobHandle,
        string? attemptHandle,
        NodeCapability capability,
        long leaseEpoch,
        string? fencingTokenDigest,
        DateTimeOffset leaseIssuedAt,
        DateTimeOffset leaseExpiresAt,
        SourceDescriptor? source)
    {
        AttemptCredential = ProtocolValidation.RequireCredential(
            attemptCredential,
            "bimcred_",
            nameof(attemptCredential));
        NodeId = ProtocolValidation.RequireHandle(nodeId, "bimnode_", nameof(nodeId));
        JobHandle = ProtocolValidation.RequireHandle(
            jobHandle,
            "bimjob_",
            nameof(jobHandle));
        AttemptHandle = ProtocolValidation.RequireHandle(
            attemptHandle,
            "bimattempt_",
            nameof(attemptHandle));
        Capability = Enum.IsDefined(capability)
            ? capability
            : throw new ArgumentOutOfRangeException(nameof(capability));
        LeaseEpoch = ProtocolValidation.RequirePositive(leaseEpoch, nameof(leaseEpoch));
        FencingTokenDigest = ProtocolValidation.RequireDigest(
            fencingTokenDigest,
            nameof(fencingTokenDigest));
        LeaseIssuedAt = leaseIssuedAt;
        LeaseExpiresAt = leaseExpiresAt > leaseIssuedAt
            ? leaseExpiresAt
            : throw new ArgumentException(
                "Lease must expire after issue.",
                nameof(leaseExpiresAt));
        Source = source ?? throw new ArgumentNullException(nameof(source));

        bool supported = (capability, source.Format) switch
        {
            (NodeCapability.IFC_OPEN_SOURCE, SourceFormat.IFC) => true,
            (NodeCapability.REVIT_BRIDGE, SourceFormat.RVT) => true,
            _ => false,
        };
        if (!supported)
        {
            throw new ArgumentException(
                "Capability does not support the claimed source format.",
                nameof(capability));
        }
    }

    [JsonInclude]
    [JsonRequired]
    public string AttemptCredential { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string NodeId { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string JobHandle { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string AttemptHandle { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public NodeCapability Capability { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public long LeaseEpoch { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string FencingTokenDigest { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public DateTimeOffset LeaseIssuedAt { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public DateTimeOffset LeaseExpiresAt { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public SourceDescriptor Source { get; private init; }

    public override string ToString()
    {
        return $"ClaimedAttempt {{ AttemptCredential = [REDACTED], NodeId = {NodeId}, "
            + $"JobHandle = {JobHandle}, AttemptHandle = {AttemptHandle}, "
            + $"Capability = {Capability}, LeaseEpoch = {LeaseEpoch}, "
            + $"FencingTokenDigest = {FencingTokenDigest}, "
            + $"LeaseIssuedAt = {LeaseIssuedAt:O}, "
            + $"LeaseExpiresAt = {LeaseExpiresAt:O}, Source = {Source} }}";
    }
}

public sealed record ArtifactPackagePlan
{
    private static readonly BimArtifactPayloadSlot[] CanonicalSlots =
        Enum.GetValues<BimArtifactPayloadSlot>();

    [JsonConstructor]
    public ArtifactPackagePlan(
        string? packageSchemaVersion,
        IReadOnlyList<BimArtifactPayloadSlot>? requiredSlots,
        string? planDigest)
    {
        if (!StringComparer.Ordinal.Equals(
            packageSchemaVersion,
            BimWorkerProtocolV1.ExactSourcePackageSchemaVersion))
        {
            throw new ArgumentException(
                "packageSchemaVersion must be the exact-source schema.",
                nameof(packageSchemaVersion));
        }

        BimArtifactPayloadSlot[] slots = requiredSlots?.ToArray()
            ?? throw new ArgumentNullException(nameof(requiredSlots));
        if (!slots.SequenceEqual(CanonicalSlots))
        {
            throw new ArgumentException(
                "requiredSlots must contain the canonical eight slots.",
                nameof(requiredSlots));
        }

        PackageSchemaVersion = packageSchemaVersion;
        RequiredSlots = Array.AsReadOnly(slots);
        PlanDigest = ProtocolValidation.RequireDigest(planDigest, nameof(planDigest));
    }

    [JsonInclude]
    [JsonRequired]
    public string PackageSchemaVersion { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public IReadOnlyList<BimArtifactPayloadSlot> RequiredSlots { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string PlanDigest { get; private init; }
}

public sealed record AttemptExecutionDescriptor
{
    [JsonConstructor]
    public AttemptExecutionDescriptor(
        int attemptNumber,
        BimProfile desiredProfile,
        string? providerId,
        string? configDigest,
        ArtifactPackagePlan? packagePlan)
    {
        AttemptNumber = checked((int)ProtocolValidation.RequirePositive(
            attemptNumber,
            nameof(attemptNumber)));
        DesiredProfile = Enum.IsDefined(desiredProfile)
            ? desiredProfile
            : throw new ArgumentOutOfRangeException(nameof(desiredProfile));
        ProviderId = ProtocolValidation.RequireProviderId(
            providerId,
            nameof(providerId));
        ConfigDigest = ProtocolValidation.RequireDigest(
            configDigest,
            nameof(configDigest));
        PackagePlan = packagePlan ?? throw new ArgumentNullException(nameof(packagePlan));
    }

    [JsonInclude]
    [JsonRequired]
    public int AttemptNumber { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public BimProfile DesiredProfile { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string ProviderId { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string ConfigDigest { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public ArtifactPackagePlan PackagePlan { get; private init; }
}

public sealed record AttemptClaimResponse
{
    [JsonConstructor]
    public AttemptClaimResponse(
        Metadata? metadata,
        ClaimDisposition disposition,
        ClaimedAttempt? claimedAttempt,
        AttemptExecutionDescriptor? execution,
        DateTimeOffset? retryAfter)
    {
        Metadata = metadata ?? throw new ArgumentNullException(nameof(metadata));
        Disposition = Enum.IsDefined(disposition)
            ? disposition
            : throw new ArgumentOutOfRangeException(nameof(disposition));

        if (disposition == ClaimDisposition.CLAIMED)
        {
            ClaimedAttempt = claimedAttempt
                ?? throw new ArgumentException(
                    "CLAIMED requires an attempt.",
                    nameof(claimedAttempt));
            Execution = execution
                ?? throw new ArgumentException(
                    "CLAIMED requires an execution descriptor.",
                    nameof(execution));
            RetryAfter = retryAfter is null
                ? null
                : throw new ArgumentException(
                    "CLAIMED cannot carry retryAfter.",
                    nameof(retryAfter));
        }
        else
        {
            if (claimedAttempt is not null || execution is not null)
            {
                throw new ArgumentException(
                    "A non-claim response cannot carry attempt data.");
            }

            if (retryAfter is null || retryAfter <= metadata.SentAt)
            {
                throw new ArgumentException(
                    "A non-claim response requires a future retryAfter.",
                    nameof(retryAfter));
            }

            ClaimedAttempt = null;
            Execution = null;
            RetryAfter = retryAfter;
        }
    }

    [JsonInclude]
    [JsonRequired]
    public Metadata Metadata { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public ClaimDisposition Disposition { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public ClaimedAttempt? ClaimedAttempt { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public AttemptExecutionDescriptor? Execution { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public DateTimeOffset? RetryAfter { get; private init; }
}
