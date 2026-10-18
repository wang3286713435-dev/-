using System.Text.Json.Serialization;

namespace Zhuoyu.Bim.WorkerNode.Protocol.V1;

public enum PublicationState
{
    UPLOAD_COMPLETE,
    VERIFYING,
    ARTIFACT_SET_VERIFIED,
    PUBLISHING,
    CANDIDATE_PUBLISHED,
    READY_PUBLISHED,
    OUTCOME_UNKNOWN,
    FAILED,
    CANCELED,
    SUPERSEDED,
}

public enum CleanupResult
{
    DELETED,
    ALREADY_ABSENT,
    FAILED,
}

public enum PublicationDisposition
{
    RETRY,
    RECONCILE,
    STOP,
}

public sealed record PublicationStatusRequest
{
    [JsonConstructor]
    public PublicationStatusRequest(
        Metadata? metadata,
        WorkerBinding? binding)
    {
        Metadata = metadata ?? throw new ArgumentNullException(nameof(metadata));
        Binding = binding ?? throw new ArgumentNullException(nameof(binding));
    }

    [JsonInclude]
    [JsonRequired]
    public Metadata Metadata { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public WorkerBinding Binding { get; private init; }
}

public sealed record PublicationProblem
{
    [JsonConstructor]
    public PublicationProblem(
        string? rawCode,
        string? message,
        PublicationDisposition disposition,
        bool ownershipLost,
        bool outcomeUnknown)
    {
        RawCode = ProtocolValidation.RequireFailureCode(rawCode, nameof(rawCode));
        Message = ProtocolValidation.RequireSafeText(message, nameof(message), 512);
        Disposition = Enum.IsDefined(disposition)
            ? disposition
            : throw new ArgumentOutOfRangeException(nameof(disposition));
        if (outcomeUnknown != (disposition == PublicationDisposition.RECONCILE))
        {
            throw new ArgumentException(
                "outcomeUnknown requires the RECONCILE disposition.",
                nameof(outcomeUnknown));
        }

        if (ownershipLost && disposition != PublicationDisposition.STOP)
        {
            throw new ArgumentException(
                "ownershipLost requires the STOP disposition.",
                nameof(ownershipLost));
        }

        OwnershipLost = ownershipLost;
        OutcomeUnknown = outcomeUnknown;
    }

    [JsonInclude]
    [JsonRequired]
    public string RawCode { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string Message { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public PublicationDisposition Disposition { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public bool OwnershipLost { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public bool OutcomeUnknown { get; private init; }
}

public sealed record CleanupAuthorization
{
    [JsonConstructor]
    public CleanupAuthorization(
        string? authorizationHandle,
        string? cleanupCredential,
        WorkerBinding? binding,
        string? publicationHandle,
        string? batchHandle,
        string? artifactSetDigest,
        DateTimeOffset issuedAt,
        DateTimeOffset expiresAt)
    {
        AuthorizationHandle = ProtocolValidation.RequireHandle(
            authorizationHandle,
            "bimcleanupauth_",
            nameof(authorizationHandle));
        CleanupCredential = ProtocolValidation.RequireCredential(
            cleanupCredential,
            "bimcleanup_",
            nameof(cleanupCredential));
        Binding = binding ?? throw new ArgumentNullException(nameof(binding));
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
        IssuedAt = issuedAt;
        ExpiresAt = expiresAt > issuedAt
            ? expiresAt
            : throw new ArgumentException(
                "Cleanup authorization must expire after issue.",
                nameof(expiresAt));
    }

    [JsonInclude]
    [JsonRequired]
    public string AuthorizationHandle { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string CleanupCredential { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public WorkerBinding Binding { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string PublicationHandle { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string BatchHandle { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string ArtifactSetDigest { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public DateTimeOffset IssuedAt { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public DateTimeOffset ExpiresAt { get; private init; }

    public override string ToString()
    {
        return $"CleanupAuthorization {{ AuthorizationHandle = {AuthorizationHandle}, "
            + "CleanupCredential = [REDACTED], "
            + $"Binding = {Binding}, PublicationHandle = {PublicationHandle}, "
            + $"BatchHandle = {BatchHandle}, ArtifactSetDigest = {ArtifactSetDigest}, "
            + $"IssuedAt = {IssuedAt:O}, ExpiresAt = {ExpiresAt:O} }}";
    }
}

public sealed record PublicationStatusResponse
{
    [JsonConstructor]
    public PublicationStatusResponse(
        Metadata? metadata,
        WorkerBinding? binding,
        PublicationState state,
        string? publicationHandle,
        string? batchHandle,
        string? artifactSetDigest,
        PublicationProblem? problem,
        CleanupAuthorization? cleanupAuthorization,
        DateTimeOffset serverTime)
    {
        Metadata = metadata ?? throw new ArgumentNullException(nameof(metadata));
        Binding = binding ?? throw new ArgumentNullException(nameof(binding));
        State = Enum.IsDefined(state)
            ? state
            : throw new ArgumentOutOfRangeException(nameof(state));

        bool publicationIdentityRequired = state is
            PublicationState.CANDIDATE_PUBLISHED
            or PublicationState.READY_PUBLISHED
            or PublicationState.PUBLISHING
            or PublicationState.OUTCOME_UNKNOWN;
        if (publicationIdentityRequired)
        {
            PublicationHandle = ProtocolValidation.RequireHandle(
                publicationHandle,
                "bimpublication_",
                nameof(publicationHandle));
        }
        else
        {
            PublicationHandle = publicationHandle is null
                ? null
                : throw new ArgumentException(
                    "publicationHandle is only available after publication starts.",
                    nameof(publicationHandle));
        }

        BatchHandle = ProtocolValidation.RequireHandle(
            batchHandle,
            "bimbatch_",
            nameof(batchHandle));
        ArtifactSetDigest = ProtocolValidation.RequireDigest(
            artifactSetDigest,
            nameof(artifactSetDigest));
        ServerTime = serverTime;

        bool requiresProblem = state is
            PublicationState.FAILED or PublicationState.OUTCOME_UNKNOWN;
        if (requiresProblem != (problem is not null))
        {
            throw new ArgumentException(
                "Only FAILED and OUTCOME_UNKNOWN require a publication problem.",
                nameof(problem));
        }

        if (problem is not null
            && (state == PublicationState.OUTCOME_UNKNOWN) != problem.OutcomeUnknown)
        {
            throw new ArgumentException(
                "Publication problem outcome must match publication state.",
                nameof(problem));
        }

        Problem = problem;
        if (cleanupAuthorization is not null)
        {
            if (state is not PublicationState.CANDIDATE_PUBLISHED
                and not PublicationState.READY_PUBLISHED)
            {
                throw new ArgumentException(
                    "Cleanup authorization requires a published state.",
                    nameof(cleanupAuthorization));
            }

            if (binding != cleanupAuthorization.Binding
                || !StringComparer.Ordinal.Equals(
                    PublicationHandle,
                    cleanupAuthorization.PublicationHandle)
                || !StringComparer.Ordinal.Equals(
                    BatchHandle,
                    cleanupAuthorization.BatchHandle)
                || !StringComparer.Ordinal.Equals(
                    ArtifactSetDigest,
                    cleanupAuthorization.ArtifactSetDigest))
            {
                throw new ArgumentException(
                    "Cleanup authorization must match publication identity.",
                    nameof(cleanupAuthorization));
            }

            if (cleanupAuthorization.ExpiresAt <= serverTime)
            {
                throw new ArgumentException(
                    "Cleanup authorization must be valid at serverTime.",
                    nameof(cleanupAuthorization));
            }
        }

        CleanupAuthorization = cleanupAuthorization;
    }

    [JsonInclude]
    [JsonRequired]
    public Metadata Metadata { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public WorkerBinding Binding { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public PublicationState State { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string? PublicationHandle { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string BatchHandle { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string ArtifactSetDigest { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public PublicationProblem? Problem { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public CleanupAuthorization? CleanupAuthorization { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public DateTimeOffset ServerTime { get; private init; }
}

public sealed record CleanupAcknowledgementRequest
{
    [JsonConstructor]
    public CleanupAcknowledgementRequest(
        Metadata? metadata,
        WorkerBinding? binding,
        string? authorizationHandle,
        string? cleanupCredential,
        string? publicationHandle,
        string? batchHandle,
        string? artifactSetDigest,
        CleanupResult result,
        string? failureCode,
        string? failureSummary,
        string? cleanupEvidenceDigest,
        DateTimeOffset completedAt)
    {
        Metadata = metadata ?? throw new ArgumentNullException(nameof(metadata));
        Binding = binding ?? throw new ArgumentNullException(nameof(binding));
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
        Result = Enum.IsDefined(result)
            ? result
            : throw new ArgumentOutOfRangeException(nameof(result));

        if (result == CleanupResult.FAILED)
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

        CleanupEvidenceDigest = ProtocolValidation.RequireDigest(
            cleanupEvidenceDigest,
            nameof(cleanupEvidenceDigest));
        CompletedAt = completedAt;
    }

    [JsonInclude]
    [JsonRequired]
    public Metadata Metadata { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public WorkerBinding Binding { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string AuthorizationHandle { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string CleanupCredential { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string PublicationHandle { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string BatchHandle { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string ArtifactSetDigest { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public CleanupResult Result { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string? FailureCode { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string? FailureSummary { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string CleanupEvidenceDigest { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public DateTimeOffset CompletedAt { get; private init; }

    public override string ToString()
    {
        return $"CleanupAcknowledgementRequest {{ Metadata = {Metadata}, "
            + $"Binding = {Binding}, AuthorizationHandle = {AuthorizationHandle}, "
            + "CleanupCredential = [REDACTED], "
            + $"PublicationHandle = {PublicationHandle}, BatchHandle = {BatchHandle}, "
            + $"ArtifactSetDigest = {ArtifactSetDigest}, Result = {Result}, "
            + $"FailureCode = {FailureCode}, FailureSummary = {FailureSummary}, "
            + $"CleanupEvidenceDigest = {CleanupEvidenceDigest}, "
            + $"CompletedAt = {CompletedAt:O} }}";
    }

}

public sealed record CleanupAcknowledgementResponse
{
    [JsonConstructor]
    public CleanupAcknowledgementResponse(
        Metadata? metadata,
        string? authorizationHandle,
        string? receiptHandle,
        CleanupResult result,
        DateTimeOffset serverTime)
    {
        Metadata = metadata ?? throw new ArgumentNullException(nameof(metadata));
        AuthorizationHandle = ProtocolValidation.RequireHandle(
            authorizationHandle,
            "bimcleanupauth_",
            nameof(authorizationHandle));
        ReceiptHandle = ProtocolValidation.RequireHandle(
            receiptHandle,
            "bimcleanupack_",
            nameof(receiptHandle));
        Result = Enum.IsDefined(result)
            ? result
            : throw new ArgumentOutOfRangeException(nameof(result));
        ServerTime = serverTime;
    }

    [JsonInclude]
    [JsonRequired]
    public Metadata Metadata { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string AuthorizationHandle { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string ReceiptHandle { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public CleanupResult Result { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public DateTimeOffset ServerTime { get; private init; }

}
