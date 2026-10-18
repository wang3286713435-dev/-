using System.Text.Json.Serialization;

namespace Zhuoyu.Bim.WorkerNode.Protocol.V1;

public enum LeaseDirective
{
    CONTINUE,
    CANCEL,
    DRAIN_AFTER_ATTEMPT,
}

public enum CancellationReason
{
    OPERATOR_CANCELED,
    SOURCE_SUPERSEDED,
    SOURCE_BINDING_CHANGED,
    PROJECT_ACCESS_REVOKED,
    NODE_CERTIFICATE_REVOKED,
    LEASE_LOST,
}

public enum AttemptCleanupResult
{
    DELETED,
    ALREADY_ABSENT,
    FAILED,
}

public enum RecoveryAction
{
    RESUME,
    STOP_AND_QUARANTINE,
    REQUEST_CLEANUP_AUTHORIZATION,
}

public sealed record AttemptLeaseRenewRequest
{
    [JsonConstructor]
    public AttemptLeaseRenewRequest(
        Metadata? metadata,
        WorkerBinding? binding,
        string? attemptCredential,
        LocalAttemptPhase phase,
        int progressBasisPoints,
        DateTimeOffset observedAt)
    {
        Metadata = metadata ?? throw new ArgumentNullException(nameof(metadata));
        Binding = binding ?? throw new ArgumentNullException(nameof(binding));
        AttemptCredential = ProtocolValidation.RequireCredential(
            attemptCredential,
            "bimcred_",
            nameof(attemptCredential));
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
    public Metadata Metadata { get; private init; }

    [JsonInclude, JsonRequired]
    public WorkerBinding Binding { get; private init; }

    [JsonInclude, JsonRequired]
    public string AttemptCredential { get; private init; }

    [JsonInclude, JsonRequired]
    public LocalAttemptPhase Phase { get; private init; }

    [JsonInclude, JsonRequired]
    public int ProgressBasisPoints { get; private init; }

    [JsonInclude, JsonRequired]
    public DateTimeOffset ObservedAt { get; private init; }

    public override string ToString() =>
        $"AttemptLeaseRenewRequest {{ Metadata = {Metadata}, Binding = {Binding}, "
        + $"AttemptCredential = [REDACTED], Phase = {Phase}, "
        + $"ProgressBasisPoints = {ProgressBasisPoints}, ObservedAt = {ObservedAt:O} }}";
}

public sealed record AttemptLeaseRenewResponse
{
    [JsonConstructor]
    public AttemptLeaseRenewResponse(
        Metadata? metadata,
        LeaseDirective directive,
        WorkerBinding? binding,
        DateTimeOffset leaseExpiresAt,
        CancellationReason? cancellationReason)
    {
        Metadata = metadata ?? throw new ArgumentNullException(nameof(metadata));
        Directive = Enum.IsDefined(directive)
            ? directive
            : throw new ArgumentOutOfRangeException(nameof(directive));
        Binding = binding ?? throw new ArgumentNullException(nameof(binding));
        if (leaseExpiresAt <= Metadata.SentAt)
        {
            throw new ArgumentException(
                "leaseExpiresAt must be after the response timestamp.",
                nameof(leaseExpiresAt));
        }
        if ((directive == LeaseDirective.CANCEL) != (cancellationReason is not null))
        {
            throw new ArgumentException(
                "Only CANCEL requires a cancellationReason.",
                nameof(cancellationReason));
        }
        if (cancellationReason is not null && !Enum.IsDefined(cancellationReason.Value))
        {
            throw new ArgumentOutOfRangeException(nameof(cancellationReason));
        }
        LeaseExpiresAt = leaseExpiresAt;
        CancellationReason = cancellationReason;
    }

    [JsonInclude, JsonRequired]
    public Metadata Metadata { get; private init; }

    [JsonInclude, JsonRequired]
    public LeaseDirective Directive { get; private init; }

    [JsonInclude, JsonRequired]
    public WorkerBinding Binding { get; private init; }

    [JsonInclude, JsonRequired]
    public DateTimeOffset LeaseExpiresAt { get; private init; }

    [JsonInclude, JsonRequired]
    public CancellationReason? CancellationReason { get; private init; }
}

public sealed record AttemptFinalReport
{
    [JsonConstructor]
    public AttemptFinalReport(
        Metadata? metadata,
        WorkerBinding? binding,
        string? attemptCredential,
        ServerAttemptStatus status,
        string? failureCode,
        string? failureSummary,
        string? evidenceDigest,
        DateTimeOffset finishedAt)
    {
        Metadata = metadata ?? throw new ArgumentNullException(nameof(metadata));
        Binding = binding ?? throw new ArgumentNullException(nameof(binding));
        AttemptCredential = ProtocolValidation.RequireCredential(
            attemptCredential,
            "bimcred_",
            nameof(attemptCredential));
        Status = RequireTerminal(status);
        if (status == ServerAttemptStatus.SUCCEEDED)
        {
            if (failureCode is not null || failureSummary is not null)
            {
                throw new ArgumentException(
                    "SUCCEEDED cannot carry failure details.");
            }
            FailureCode = null;
            FailureSummary = null;
        }
        else
        {
            FailureCode = ProtocolValidation.RequireFailureCode(
                failureCode,
                nameof(failureCode));
            FailureSummary = ProtocolValidation.RequireSafeText(
                failureSummary,
                nameof(failureSummary),
                512);
        }
        EvidenceDigest = ProtocolValidation.RequireDigest(
            evidenceDigest,
            nameof(evidenceDigest));
        FinishedAt = finishedAt;
    }

    [JsonInclude, JsonRequired]
    public Metadata Metadata { get; private init; }

    [JsonInclude, JsonRequired]
    public WorkerBinding Binding { get; private init; }

    [JsonInclude, JsonRequired]
    public string AttemptCredential { get; private init; }

    [JsonInclude, JsonRequired]
    public ServerAttemptStatus Status { get; private init; }

    [JsonInclude, JsonRequired]
    public string? FailureCode { get; private init; }

    [JsonInclude, JsonRequired]
    public string? FailureSummary { get; private init; }

    [JsonInclude, JsonRequired]
    public string EvidenceDigest { get; private init; }

    [JsonInclude, JsonRequired]
    public DateTimeOffset FinishedAt { get; private init; }

    public override string ToString() =>
        $"AttemptFinalReport {{ Metadata = {Metadata}, Binding = {Binding}, "
        + $"AttemptCredential = [REDACTED], Status = {Status}, "
        + $"FailureCode = {FailureCode}, FailureSummary = {FailureSummary}, "
        + $"EvidenceDigest = {EvidenceDigest}, FinishedAt = {FinishedAt:O} }}";

    private static ServerAttemptStatus RequireTerminal(ServerAttemptStatus status)
    {
        if (!Enum.IsDefined(status)
            || (int)status < (int)ServerAttemptStatus.SUCCEEDED)
        {
            throw new ArgumentOutOfRangeException(
                nameof(status),
                status,
                "A final report requires a terminal server status.");
        }
        return status;
    }
}

public sealed record AttemptFinalResponse
{
    [JsonConstructor]
    public AttemptFinalResponse(
        Metadata? metadata,
        string? attemptHandle,
        ServerAttemptStatus serverStatus,
        bool accepted,
        DateTimeOffset serverTime)
    {
        Metadata = metadata ?? throw new ArgumentNullException(nameof(metadata));
        AttemptHandle = ProtocolValidation.RequireHandle(
            attemptHandle,
            "bimattempt_",
            nameof(attemptHandle));
        if (!Enum.IsDefined(serverStatus)
            || (int)serverStatus < (int)ServerAttemptStatus.SUCCEEDED)
        {
            throw new ArgumentOutOfRangeException(
                nameof(serverStatus),
                serverStatus,
                "A final response requires a terminal server status.");
        }
        ServerStatus = serverStatus;
        Accepted = accepted;
        ServerTime = serverTime;
    }

    [JsonInclude, JsonRequired]
    public Metadata Metadata { get; private init; }

    [JsonInclude, JsonRequired]
    public string AttemptHandle { get; private init; }

    [JsonInclude, JsonRequired]
    public ServerAttemptStatus ServerStatus { get; private init; }

    [JsonInclude, JsonRequired]
    public bool Accepted { get; private init; }

    [JsonInclude, JsonRequired]
    public DateTimeOffset ServerTime { get; private init; }
}

public sealed record AttemptCancelAcknowledgement
{
    [JsonConstructor]
    public AttemptCancelAcknowledgement(
        Metadata? metadata,
        WorkerBinding? binding,
        string? attemptCredential,
        CancellationReason reason,
        LocalAttemptPhase interruptedPhase,
        DateTimeOffset acknowledgedAt)
    {
        Metadata = metadata ?? throw new ArgumentNullException(nameof(metadata));
        Binding = binding ?? throw new ArgumentNullException(nameof(binding));
        AttemptCredential = ProtocolValidation.RequireCredential(
            attemptCredential,
            "bimcred_",
            nameof(attemptCredential));
        Reason = Enum.IsDefined(reason)
            ? reason
            : throw new ArgumentOutOfRangeException(nameof(reason));
        InterruptedPhase = Enum.IsDefined(interruptedPhase)
            ? interruptedPhase
            : throw new ArgumentOutOfRangeException(nameof(interruptedPhase));
        AcknowledgedAt = acknowledgedAt;
    }

    [JsonInclude, JsonRequired]
    public Metadata Metadata { get; private init; }

    [JsonInclude, JsonRequired]
    public WorkerBinding Binding { get; private init; }

    [JsonInclude, JsonRequired]
    public string AttemptCredential { get; private init; }

    [JsonInclude, JsonRequired]
    public CancellationReason Reason { get; private init; }

    [JsonInclude, JsonRequired]
    public LocalAttemptPhase InterruptedPhase { get; private init; }

    [JsonInclude, JsonRequired]
    public DateTimeOffset AcknowledgedAt { get; private init; }

    public override string ToString() =>
        $"AttemptCancelAcknowledgement {{ Metadata = {Metadata}, Binding = {Binding}, "
        + $"AttemptCredential = [REDACTED], Reason = {Reason}, "
        + $"InterruptedPhase = {InterruptedPhase}, AcknowledgedAt = {AcknowledgedAt:O} }}";
}

public sealed record AttemptCancelAcknowledgementResponse
{
    [JsonConstructor]
    public AttemptCancelAcknowledgementResponse(
        Metadata? metadata,
        WorkerBinding? binding,
        string? receiptHandle,
        ServerAttemptStatus serverStatus,
        bool accepted,
        DateTimeOffset serverTime)
    {
        Metadata = metadata ?? throw new ArgumentNullException(nameof(metadata));
        Binding = binding ?? throw new ArgumentNullException(nameof(binding));
        ReceiptHandle = ProtocolValidation.RequireHandle(
            receiptHandle,
            "bimcancelack_",
            nameof(receiptHandle));
        ServerStatus = serverStatus == ServerAttemptStatus.CANCELED
            ? serverStatus
            : throw new ArgumentException(
                "Cancel acknowledgement requires CANCELED server status.",
                nameof(serverStatus));
        Accepted = accepted;
        ServerTime = serverTime;
    }

    [JsonInclude, JsonRequired]
    public Metadata Metadata { get; private init; }

    [JsonInclude, JsonRequired]
    public WorkerBinding Binding { get; private init; }

    [JsonInclude, JsonRequired]
    public string ReceiptHandle { get; private init; }

    [JsonInclude, JsonRequired]
    public ServerAttemptStatus ServerStatus { get; private init; }

    [JsonInclude, JsonRequired]
    public bool Accepted { get; private init; }

    [JsonInclude, JsonRequired]
    public DateTimeOffset ServerTime { get; private init; }
}

public sealed record AttemptTerminalCleanupAuthorizationRequest
{
    [JsonConstructor]
    public AttemptTerminalCleanupAuthorizationRequest(
        Metadata? metadata,
        WorkerBinding? binding,
        string? attemptCredential)
    {
        Metadata = metadata ?? throw new ArgumentNullException(nameof(metadata));
        Binding = binding ?? throw new ArgumentNullException(nameof(binding));
        AttemptCredential = ProtocolValidation.RequireCredential(
            attemptCredential,
            "bimcred_",
            nameof(attemptCredential));
    }

    [JsonInclude, JsonRequired]
    public Metadata Metadata { get; private init; }

    [JsonInclude, JsonRequired]
    public WorkerBinding Binding { get; private init; }

    [JsonInclude, JsonRequired]
    public string AttemptCredential { get; private init; }

    public override string ToString() =>
        $"AttemptTerminalCleanupAuthorizationRequest {{ Metadata = {Metadata}, "
        + $"Binding = {Binding}, AttemptCredential = [REDACTED] }}";
}

public sealed record AttemptTerminalCleanupAuthorizationResponse
{
    [JsonConstructor]
    public AttemptTerminalCleanupAuthorizationResponse(
        Metadata? metadata,
        WorkerBinding? binding,
        string? authorizationHandle,
        string? cleanupCredential,
        ServerAttemptStatus terminalStatus,
        DateTimeOffset issuedAt,
        DateTimeOffset expiresAt)
    {
        Metadata = metadata ?? throw new ArgumentNullException(nameof(metadata));
        Binding = binding ?? throw new ArgumentNullException(nameof(binding));
        AuthorizationHandle = ProtocolValidation.RequireHandle(
            authorizationHandle,
            "bimattemptcleanupauth_",
            nameof(authorizationHandle));
        CleanupCredential = ProtocolValidation.RequireCredential(
            cleanupCredential,
            "bimattemptcleanup_",
            nameof(cleanupCredential));
        TerminalStatus = terminalStatus is
            ServerAttemptStatus.RETRYABLE_FAILED
            or ServerAttemptStatus.FINAL_FAILED
            or ServerAttemptStatus.CANCELED
                ? terminalStatus
                : throw new ArgumentException(
                    "Terminal cleanup requires a failed or canceled attempt.",
                    nameof(terminalStatus));
        IssuedAt = issuedAt;
        ExpiresAt = expiresAt > issuedAt
            ? expiresAt
            : throw new ArgumentException(
                "Terminal cleanup authorization must expire after issue.",
                nameof(expiresAt));
    }

    [JsonInclude, JsonRequired]
    public Metadata Metadata { get; private init; }

    [JsonInclude, JsonRequired]
    public WorkerBinding Binding { get; private init; }

    [JsonInclude, JsonRequired]
    public string AuthorizationHandle { get; private init; }

    [JsonInclude, JsonRequired]
    public string CleanupCredential { get; private init; }

    [JsonInclude, JsonRequired]
    public ServerAttemptStatus TerminalStatus { get; private init; }

    [JsonInclude, JsonRequired]
    public DateTimeOffset IssuedAt { get; private init; }

    [JsonInclude, JsonRequired]
    public DateTimeOffset ExpiresAt { get; private init; }

    public override string ToString() =>
        $"AttemptTerminalCleanupAuthorizationResponse {{ Metadata = {Metadata}, "
        + $"Binding = {Binding}, AuthorizationHandle = {AuthorizationHandle}, "
        + $"CleanupCredential = [REDACTED], TerminalStatus = {TerminalStatus}, "
        + $"IssuedAt = {IssuedAt:O}, ExpiresAt = {ExpiresAt:O} }}";
}

public sealed record AttemptTerminalCleanupAcknowledgement
{
    [JsonConstructor]
    public AttemptTerminalCleanupAcknowledgement(
        Metadata? metadata,
        WorkerBinding? binding,
        string? authorizationHandle,
        string? cleanupCredential,
        AttemptCleanupResult result,
        string? failureCode,
        string? failureSummary,
        string? evidenceDigest,
        DateTimeOffset completedAt)
    {
        Metadata = metadata ?? throw new ArgumentNullException(nameof(metadata));
        Binding = binding ?? throw new ArgumentNullException(nameof(binding));
        AuthorizationHandle = ProtocolValidation.RequireHandle(
            authorizationHandle,
            "bimattemptcleanupauth_",
            nameof(authorizationHandle));
        CleanupCredential = ProtocolValidation.RequireCredential(
            cleanupCredential,
            "bimattemptcleanup_",
            nameof(cleanupCredential));
        Result = Enum.IsDefined(result)
            ? result
            : throw new ArgumentOutOfRangeException(nameof(result));
        if (result == AttemptCleanupResult.FAILED)
        {
            FailureCode = ProtocolValidation.RequireFailureCode(
                failureCode,
                nameof(failureCode));
            FailureSummary = ProtocolValidation.RequireSafeText(
                failureSummary,
                nameof(failureSummary),
                512);
        }
        else
        {
            if (failureCode is not null || failureSummary is not null)
            {
                throw new ArgumentException(
                    "Successful cleanup cannot carry failure details.");
            }
            FailureCode = null;
            FailureSummary = null;
        }
        EvidenceDigest = ProtocolValidation.RequireDigest(
            evidenceDigest,
            nameof(evidenceDigest));
        CompletedAt = completedAt;
    }

    [JsonInclude, JsonRequired]
    public Metadata Metadata { get; private init; }

    [JsonInclude, JsonRequired]
    public WorkerBinding Binding { get; private init; }

    [JsonInclude, JsonRequired]
    public string AuthorizationHandle { get; private init; }

    [JsonInclude, JsonRequired]
    public string CleanupCredential { get; private init; }

    [JsonInclude, JsonRequired]
    public AttemptCleanupResult Result { get; private init; }

    [JsonInclude, JsonRequired]
    public string? FailureCode { get; private init; }

    [JsonInclude, JsonRequired]
    public string? FailureSummary { get; private init; }

    [JsonInclude, JsonRequired]
    public string EvidenceDigest { get; private init; }

    [JsonInclude, JsonRequired]
    public DateTimeOffset CompletedAt { get; private init; }

    public override string ToString() =>
        $"AttemptTerminalCleanupAcknowledgement {{ Metadata = {Metadata}, "
        + $"Binding = {Binding}, AuthorizationHandle = {AuthorizationHandle}, "
        + $"CleanupCredential = [REDACTED], Result = {Result}, "
        + $"FailureCode = {FailureCode}, FailureSummary = {FailureSummary}, "
        + $"EvidenceDigest = {EvidenceDigest}, CompletedAt = {CompletedAt:O} }}";
}

public sealed record AttemptTerminalCleanupAcknowledgementResponse
{
    [JsonConstructor]
    public AttemptTerminalCleanupAcknowledgementResponse(
        Metadata? metadata,
        WorkerBinding? binding,
        string? authorizationHandle,
        string? receiptHandle,
        AttemptCleanupResult result,
        bool accepted,
        DateTimeOffset serverTime)
    {
        Metadata = metadata ?? throw new ArgumentNullException(nameof(metadata));
        Binding = binding ?? throw new ArgumentNullException(nameof(binding));
        AuthorizationHandle = ProtocolValidation.RequireHandle(
            authorizationHandle,
            "bimattemptcleanupauth_",
            nameof(authorizationHandle));
        ReceiptHandle = ProtocolValidation.RequireHandle(
            receiptHandle,
            "bimattemptcleanupack_",
            nameof(receiptHandle));
        Result = Enum.IsDefined(result)
            ? result
            : throw new ArgumentOutOfRangeException(nameof(result));
        Accepted = accepted;
        ServerTime = serverTime;
    }

    [JsonInclude, JsonRequired]
    public Metadata Metadata { get; private init; }

    [JsonInclude, JsonRequired]
    public WorkerBinding Binding { get; private init; }

    [JsonInclude, JsonRequired]
    public string AuthorizationHandle { get; private init; }

    [JsonInclude, JsonRequired]
    public string ReceiptHandle { get; private init; }

    [JsonInclude, JsonRequired]
    public AttemptCleanupResult Result { get; private init; }

    [JsonInclude, JsonRequired]
    public bool Accepted { get; private init; }

    [JsonInclude, JsonRequired]
    public DateTimeOffset ServerTime { get; private init; }
}

public sealed record RecoveryCleanupAuthorization
{
    [JsonConstructor]
    public RecoveryCleanupAuthorization(
        WorkerBinding? binding,
        string? authorizationHandle,
        string? cleanupCredential,
        ServerAttemptStatus terminalStatus,
        string? publicationHandle,
        string? batchHandle,
        string? artifactSetDigest,
        DateTimeOffset issuedAt,
        DateTimeOffset expiresAt)
    {
        Binding = binding ?? throw new ArgumentNullException(nameof(binding));
        TerminalStatus = Enum.IsDefined(terminalStatus)
            ? terminalStatus
            : throw new ArgumentOutOfRangeException(nameof(terminalStatus));
        bool published = terminalStatus == ServerAttemptStatus.SUCCEEDED;
        if (published)
        {
            AuthorizationHandle = ProtocolValidation.RequireHandle(
                authorizationHandle,
                "bimcleanupauth_",
                nameof(authorizationHandle));
            CleanupCredential = ProtocolValidation.RequireCredential(
                cleanupCredential,
                "bimcleanup_",
                nameof(cleanupCredential));
            PublicationHandle = ProtocolValidation.RequireHandle(
                publicationHandle,
                "bimpublication_",
                nameof(publicationHandle));
            BatchHandle = ProtocolValidation.RequireHandle(
                batchHandle,
                "bimbatch_",
                nameof(batchHandle));
            ArtifactSetDigest = ProtocolValidation.RequireDigest(
                artifactSetDigest,
                nameof(artifactSetDigest));
        }
        else
        {
            if (terminalStatus is not ServerAttemptStatus.RETRYABLE_FAILED
                and not ServerAttemptStatus.FINAL_FAILED
                and not ServerAttemptStatus.CANCELED)
            {
                throw new ArgumentException(
                    "Recovery cleanup requires a safely cleanable terminal status.",
                    nameof(terminalStatus));
            }
            AuthorizationHandle = ProtocolValidation.RequireHandle(
                authorizationHandle,
                "bimattemptcleanupauth_",
                nameof(authorizationHandle));
            CleanupCredential = ProtocolValidation.RequireCredential(
                cleanupCredential,
                "bimattemptcleanup_",
                nameof(cleanupCredential));
            if (publicationHandle is not null
                || batchHandle is not null
                || artifactSetDigest is not null)
            {
                throw new ArgumentException(
                    "Terminal-attempt cleanup cannot carry publication identity.");
            }
            PublicationHandle = null;
            BatchHandle = null;
            ArtifactSetDigest = null;
        }
        IssuedAt = issuedAt;
        ExpiresAt = expiresAt > issuedAt
            ? expiresAt
            : throw new ArgumentException(
                "Recovery cleanup authorization must expire after issue.",
                nameof(expiresAt));
    }

    [JsonInclude, JsonRequired]
    public WorkerBinding Binding { get; private init; }

    [JsonInclude, JsonRequired]
    public string AuthorizationHandle { get; private init; }

    [JsonInclude, JsonRequired]
    public string CleanupCredential { get; private init; }

    [JsonInclude, JsonRequired]
    public ServerAttemptStatus TerminalStatus { get; private init; }

    [JsonInclude, JsonRequired]
    public string? PublicationHandle { get; private init; }

    [JsonInclude, JsonRequired]
    public string? BatchHandle { get; private init; }

    [JsonInclude, JsonRequired]
    public string? ArtifactSetDigest { get; private init; }

    [JsonInclude, JsonRequired]
    public DateTimeOffset IssuedAt { get; private init; }

    [JsonInclude, JsonRequired]
    public DateTimeOffset ExpiresAt { get; private init; }

    public override string ToString() =>
        $"RecoveryCleanupAuthorization {{ Binding = {Binding}, "
        + $"AuthorizationHandle = {AuthorizationHandle}, "
        + "CleanupCredential = [REDACTED], "
        + $"TerminalStatus = {TerminalStatus}, "
        + $"PublicationHandle = {PublicationHandle}, BatchHandle = {BatchHandle}, "
        + $"ArtifactSetDigest = {ArtifactSetDigest}, "
        + $"IssuedAt = {IssuedAt:O}, ExpiresAt = {ExpiresAt:O} }}";
}

public sealed record RecoveryDecision
{
    public RecoveryDecision(
        string? attemptHandle,
        RecoveryAction action,
        ClaimedAttempt? refreshedAttempt,
        AttemptExecutionDescriptor? execution)
        : this(attemptHandle, action, refreshedAttempt, execution, null)
    {
    }

    [JsonConstructor]
    public RecoveryDecision(
        string? attemptHandle,
        RecoveryAction action,
        ClaimedAttempt? refreshedAttempt,
        AttemptExecutionDescriptor? execution,
        RecoveryCleanupAuthorization? cleanupAuthorization)
    {
        AttemptHandle = ProtocolValidation.RequireHandle(
            attemptHandle,
            "bimattempt_",
            nameof(attemptHandle));
        Action = Enum.IsDefined(action)
            ? action
            : throw new ArgumentOutOfRangeException(nameof(action));
        bool resumed = action == RecoveryAction.RESUME;
        if (resumed != (refreshedAttempt is not null)
            || resumed != (execution is not null))
        {
            throw new ArgumentException(
                "Only RESUME requires a refreshedAttempt and execution descriptor.");
        }
        if (refreshedAttempt is not null
            && !StringComparer.Ordinal.Equals(
                AttemptHandle,
                refreshedAttempt.AttemptHandle))
        {
            throw new ArgumentException(
                "refreshedAttempt must match attemptHandle.",
                nameof(refreshedAttempt));
        }
        if (resumed && cleanupAuthorization is not null)
        {
            throw new ArgumentException(
                "RESUME cannot carry cleanup authorization.",
                nameof(cleanupAuthorization));
        }
        if (action == RecoveryAction.REQUEST_CLEANUP_AUTHORIZATION
            && (cleanupAuthorization is null
                || cleanupAuthorization.TerminalStatus
                    != ServerAttemptStatus.SUCCEEDED))
        {
            throw new ArgumentException(
                "Published recovery requires cleanup authorization.",
                nameof(cleanupAuthorization));
        }
        if (action == RecoveryAction.STOP_AND_QUARANTINE
            && cleanupAuthorization?.TerminalStatus
                == ServerAttemptStatus.SUCCEEDED)
        {
            throw new ArgumentException(
                "Quarantine cleanup cannot carry published authorization.",
                nameof(cleanupAuthorization));
        }
        if (cleanupAuthorization is not null
            && !StringComparer.Ordinal.Equals(
                AttemptHandle,
                cleanupAuthorization.Binding.AttemptHandle))
        {
            throw new ArgumentException(
                "Cleanup authorization must match attemptHandle.",
                nameof(cleanupAuthorization));
        }
        RefreshedAttempt = refreshedAttempt;
        Execution = execution;
        CleanupAuthorization = cleanupAuthorization;
    }

    [JsonInclude, JsonRequired]
    public string AttemptHandle { get; private init; }

    [JsonInclude, JsonRequired]
    public RecoveryAction Action { get; private init; }

    [JsonInclude, JsonRequired]
    public ClaimedAttempt? RefreshedAttempt { get; private init; }

    [JsonInclude, JsonRequired]
    public AttemptExecutionDescriptor? Execution { get; private init; }

    [JsonInclude, JsonRequired]
    public RecoveryCleanupAuthorization? CleanupAuthorization { get; private init; }
}

public sealed record RecoveryCandidate
{
    [JsonConstructor]
    public RecoveryCandidate(
        WorkerBinding? binding,
        LocalAttemptPhase localPhase,
        string? localStateDigest,
        DateTimeOffset observedAt)
    {
        Binding = binding ?? throw new ArgumentNullException(nameof(binding));
        LocalPhase = Enum.IsDefined(localPhase)
            ? localPhase
            : throw new ArgumentOutOfRangeException(nameof(localPhase));
        LocalStateDigest = ProtocolValidation.RequireDigest(
            localStateDigest,
            nameof(localStateDigest));
        ObservedAt = observedAt;
    }

    [JsonInclude, JsonRequired]
    public WorkerBinding Binding { get; private init; }

    [JsonInclude, JsonRequired]
    public LocalAttemptPhase LocalPhase { get; private init; }

    [JsonInclude, JsonRequired]
    public string LocalStateDigest { get; private init; }

    [JsonInclude, JsonRequired]
    public DateTimeOffset ObservedAt { get; private init; }
}

public sealed record AttemptRecoveryRequest
{
    [JsonConstructor]
    public AttemptRecoveryRequest(
        Metadata? metadata,
        string? nodeId,
        IReadOnlyList<RecoveryCandidate>? candidates)
    {
        Metadata = metadata ?? throw new ArgumentNullException(nameof(metadata));
        NodeId = ProtocolValidation.RequireHandle(nodeId, "bimnode_", nameof(nodeId));
        RecoveryCandidate[] supplied = candidates?.ToArray()
            ?? throw new ArgumentNullException(nameof(candidates));
        if (supplied.Any(candidate => !StringComparer.Ordinal.Equals(
                candidate.Binding.NodeId,
                NodeId)))
        {
            throw new ArgumentException(
                "Recovery candidates must belong to the reporting node.",
                nameof(candidates));
        }
        if (supplied.Select(candidate => candidate.Binding.AttemptHandle)
            .Distinct(StringComparer.Ordinal)
            .Count() != supplied.Length)
        {
            throw new ArgumentException(
                "Recovery request cannot repeat an attempt handle.",
                nameof(candidates));
        }
        Candidates = Array.AsReadOnly(supplied);
    }

    [JsonInclude, JsonRequired]
    public Metadata Metadata { get; private init; }

    [JsonInclude, JsonRequired]
    public string NodeId { get; private init; }

    [JsonInclude, JsonRequired]
    public IReadOnlyList<RecoveryCandidate> Candidates { get; private init; }
}

public sealed record AttemptRecoveryResponse
{
    [JsonConstructor]
    public AttemptRecoveryResponse(
        Metadata? metadata,
        string? nodeId,
        IReadOnlyList<RecoveryDecision>? decisions,
        DateTimeOffset serverTime)
    {
        Metadata = metadata ?? throw new ArgumentNullException(nameof(metadata));
        NodeId = ProtocolValidation.RequireHandle(nodeId, "bimnode_", nameof(nodeId));
        RecoveryDecision[] supplied = decisions?.ToArray()
            ?? throw new ArgumentNullException(nameof(decisions));
        if (supplied.Select(decision => decision.AttemptHandle)
            .Distinct(StringComparer.Ordinal)
            .Count() != supplied.Length)
        {
            throw new ArgumentException(
                "Recovery response cannot repeat an attempt handle.",
                nameof(decisions));
        }
        if (supplied.Any(decision => decision.RefreshedAttempt is not null
            && !StringComparer.Ordinal.Equals(
                decision.RefreshedAttempt.NodeId,
                NodeId)))
        {
            throw new ArgumentException(
                "Resumed attempts must belong to the responding node.",
                nameof(decisions));
        }
        if (supplied.Any(decision => decision.CleanupAuthorization is not null
            && !StringComparer.Ordinal.Equals(
                decision.CleanupAuthorization.Binding.NodeId,
                NodeId)))
        {
            throw new ArgumentException(
                "Cleanup authorizations must belong to the responding node.",
                nameof(decisions));
        }
        Decisions = Array.AsReadOnly(supplied);
        ServerTime = serverTime;
    }

    [JsonInclude, JsonRequired]
    public Metadata Metadata { get; private init; }

    [JsonInclude, JsonRequired]
    public string NodeId { get; private init; }

    [JsonInclude, JsonRequired]
    public IReadOnlyList<RecoveryDecision> Decisions { get; private init; }

    [JsonInclude, JsonRequired]
    public DateTimeOffset ServerTime { get; private init; }
}
