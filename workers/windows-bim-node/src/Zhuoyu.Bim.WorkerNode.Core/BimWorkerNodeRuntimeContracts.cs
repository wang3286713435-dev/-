namespace Zhuoyu.Bim.WorkerNode.Core;

public enum WorkerNodeCapability
{
    IFC_OPEN_SOURCE,
    REVIT_BRIDGE,
}

public enum WorkerSourceFormat
{
    IFC,
    RVT,
}

public enum WorkerBimProfile
{
    THUMBNAIL,
    QUICK_3D,
    BIM_VIEW,
    LEGACY_BIM,
}

public enum WorkerArtifactSlot
{
    FRAGMENTS_MODEL,
    PROPERTIES,
    RELATIONS,
    COMPONENT_INDEX,
    MODEL_METADATA,
    QUALITY_REPORT,
    THUMBNAIL_IMAGE,
    PREVIEW_IMAGE,
    CANDIDATE_MANIFEST,
}

public enum WorkerToolKind
{
    WORKER_AGENT,
    REVIT,
    IFC_OPEN_SHELL,
    BIM_FRAGMENTS,
    WSL,
}

public enum WorkerRegistrationDecision
{
    ACCEPTED,
    ROTATE_CERTIFICATE,
    UPGRADE_AGENT,
    REJECTED,
}

public enum WorkerHeartbeatDirective
{
    CONTINUE,
    DRAIN,
    ROTATE_CERTIFICATE,
    UPGRADE_AGENT,
}

public enum WorkerDrainReason
{
    OPERATOR_REQUEST,
    LOW_WORK_DISK,
    LOW_MEMORY,
    CERTIFICATE_ROTATION,
    SOFTWARE_UPDATE,
    HEALTH_CHECK_FAILED,
}

public enum WorkerWorkspaceLocation
{
    ACTIVE,
    QUARANTINED,
}

public enum WorkerCycleDisposition
{
    NO_WORK,
    DRAINED,
    COMPLETED,
    CANCELED,
    FAILED,
}

public enum WorkerAttemptFailureDisposition
{
    RETRYABLE,
    FINAL,
}

public sealed class WorkerAttemptExecutionException : Exception
{
    public WorkerAttemptExecutionException(
        WorkerAttemptFailureDisposition disposition,
        string failureCode,
        string failureSummary,
        Exception? innerException = null)
        : base("The worker attempt reached a classified terminal failure.",
            innerException)
    {
        if (!Enum.IsDefined(disposition))
        {
            throw new ArgumentOutOfRangeException(nameof(disposition));
        }
        if (string.IsNullOrWhiteSpace(failureCode)
            || failureCode.Length > 64
            || failureCode.Any(value => value != '_'
                && (value < 'A' || value > 'Z')
                && (value < '0' || value > '9')))
        {
            throw new ArgumentException(
                "Attempt failure code must be one stable uppercase code.",
                nameof(failureCode));
        }
        string safeSummary = failureSummary?.Trim()
            ?? throw new ArgumentNullException(nameof(failureSummary));
        if (safeSummary.Length is < 1 or > 512
            || safeSummary.Any(char.IsControl))
        {
            throw new ArgumentException(
                "Attempt failure summary must be bounded safe text.",
                nameof(failureSummary));
        }
        Disposition = disposition;
        FailureCode = failureCode;
        FailureSummary = safeSummary;
    }

    public WorkerAttemptFailureDisposition Disposition { get; }

    public string FailureCode { get; }

    public string FailureSummary { get; }
}

public enum WorkerRecoveryAction
{
    COMPLETED,
    RESUMED,
    QUARANTINED,
    CLEANED,
}

public enum WorkerCleanupOutcome
{
    DELETED,
    ALREADY_ABSENT,
}

public enum WorkerCleanupAuthorizationKind
{
    PUBLISHED_ARTIFACT,
    TERMINAL_ATTEMPT,
}

public enum WorkerTerminalAttemptStatus
{
    RETRYABLE_FAILED,
    FINAL_FAILED,
    CANCELED,
}

public sealed record BimWorkerNodeRuntimeOptions(
    string StateRoot,
    string WorkspaceRoot,
    string ServiceSid,
    string NodeId,
    string AgentBuildDigest,
    TimeSpan PublicationPollInterval);

public sealed record WorkerToolDescription(
    WorkerToolKind Tool,
    string Version,
    string BuildDigest);

public sealed record WorkerResourceCapacity(
    int CpuCores,
    int LogicalProcessors,
    long TotalMemoryBytes,
    long FreeMemoryBytes,
    long TotalWorkDiskBytes,
    long FreeWorkDiskBytes,
    int MaxRvtSlots,
    int MaxIfcSlots,
    int MaxDownloadSlots,
    int MaxUploadSlots);

public sealed record WorkerNodeCapabilityReport(
    string AgentVersion,
    string OperatingSystem,
    string OperatingSystemBuild,
    IReadOnlyList<WorkerNodeCapability> Capabilities,
    IReadOnlyList<WorkerToolDescription> Tools,
    WorkerResourceCapacity Resources,
    DateTimeOffset ObservedAt);

public sealed record WorkerClaimCapacity(
    IReadOnlyList<WorkerNodeCapability> Capabilities,
    int AvailableRvtSlots,
    int AvailableIfcSlots);

public sealed record WorkerRegistrationResult(
    WorkerRegistrationDecision Decision,
    DateTimeOffset? NextHeartbeatAt,
    DateTimeOffset ServerTime);

public sealed record WorkerHeartbeatResult(
    WorkerHeartbeatDirective Directive,
    DateTimeOffset NextHeartbeatAt,
    DateTimeOffset ServerTime);

public sealed record WorkerWorkspaceObservation(
    string AttemptHandle,
    string JobHandle,
    WorkerWorkspaceLocation Location,
    string LocalStateDigest,
    DateTimeOffset ObservedAt,
    bool PlatformCleanupAcknowledgementPersisted = false);

public sealed record WorkerAttemptDescription(
    string NodeId,
    string AttemptHandle,
    string JobHandle,
    long LeaseEpoch,
    string FencingTokenDigest,
    string SourceHandle,
    string SourceBindingDigest,
    WorkerNodeCapability Capability,
    string ProjectHandle,
    string ModelHandle,
    string FileHandle,
    string RevisionHandle,
    WorkerSourceFormat SourceFormat,
    long SourceSizeBytes,
    string SourceContentSha256,
    WorkerBimProfile DesiredProfile,
    string ProviderId,
    string ConfigDigest,
    string PackagePlanDigest,
    string PackageSchemaVersion);

public sealed record WorkerPreparedWorkspace(
    string SourceRelativePath,
    string ArtifactRelativeDirectory);

public sealed record WorkerAttemptProgress(
    int BasisPoints,
    string Phase);

public sealed record WorkerArtifactMember(
    WorkerArtifactSlot Slot,
    string RelativePath,
    long SizeBytes,
    string ContentSha256,
    string MimeType);

public sealed record WorkerArtifactPackage(
    string InventoryDigest,
    IReadOnlyList<WorkerArtifactMember> Members);

public sealed record WorkerCleanupRequest(
    string AttemptHandle,
    string JobHandle,
    string NodeId,
    long LeaseEpoch,
    string FencingTokenDigest,
    WorkerCleanupAuthorizationKind AuthorizationKind,
    string AuthorizationHandle,
    WorkerTerminalAttemptStatus? TerminalStatus,
    string? PublicationHandle,
    string? BatchHandle,
    string? ArtifactSetDigest,
    string AuthorizationDigest,
    DateTimeOffset AuthorizationIssuedAt,
    DateTimeOffset AuthorizationExpiresAt);

public sealed record WorkerCleanupAcknowledgement(
    string AttemptHandle,
    string JobHandle,
    string NodeId,
    long LeaseEpoch,
    string FencingTokenDigest,
    WorkerCleanupAuthorizationKind AuthorizationKind,
    string AuthorizationHandle,
    string AuthorizationDigest,
    string LocalEvidenceDigest,
    string DataHubAcknowledgementDigest,
    DateTimeOffset AcknowledgedAt);

public sealed record WorkerCleanupResult(
    WorkerCleanupOutcome Outcome,
    string EvidenceDigest,
    DateTimeOffset CompletedAt);

public sealed record WorkerQuarantineRequest(
    string AttemptHandle,
    string Reason);

public sealed record WorkerCycleResult(
    WorkerCycleDisposition Disposition,
    string? AttemptHandle,
    string? JobHandle,
    DateTimeOffset? RetryAfter,
    bool DrainAfterAttempt = false);

public sealed record WorkerRecoveryResult(
    string AttemptHandle,
    WorkerRecoveryAction Action);

public interface IWorkerAttemptHost
{
    Task<IReadOnlyList<WorkerWorkspaceObservation>> DiscoverWorkspacesAsync(
        CancellationToken cancellationToken);

    Task<WorkerPreparedWorkspace> PrepareWorkspaceAsync(
        WorkerAttemptDescription attempt,
        CancellationToken cancellationToken);

    Task<WorkerArtifactPackage> ExecuteAsync(
        WorkerAttemptDescription attempt,
        string exactSourcePath,
        string artifactOutputPath,
        IProgress<WorkerAttemptProgress> progress,
        CancellationToken cancellationToken);

    Task<WorkerCleanupResult> CleanupAsync(
        WorkerCleanupRequest request,
        CancellationToken cancellationToken);

    Task ConfirmCleanupAcknowledgedAsync(
        WorkerCleanupAcknowledgement acknowledgement,
        CancellationToken cancellationToken);

    Task FinalizeCompletedAsync(
        string attemptHandle,
        CancellationToken cancellationToken);

    Task StopAndQuarantineAsync(
        WorkerQuarantineRequest request,
        CancellationToken cancellationToken);
}
