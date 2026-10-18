namespace Zhuoyu.Bim.WorkerNode.Core;

public enum ServerCleanupOutcome
{
    DELETED,
    ALREADY_ABSENT,
    FAILED,
}

internal sealed record CleanupAcknowledgementRequestEvidence
{
    internal CleanupAcknowledgementRequestEvidence(
        string requestId,
        AttemptBinding binding,
        string authorizationId,
        string publicationId,
        string batchHandle,
        string artifactSetDigest,
        LocalCleanupOutcome outcome,
        string cleanupEvidenceDigest,
        DateTimeOffset completedAt)
    {
        RequestId = ContractValueValidation.RequireOpaqueHandle(
            requestId,
            "bimrequest_",
            nameof(requestId));
        Binding = binding ?? throw new ArgumentNullException(nameof(binding));
        AuthorizationId = ContractValueValidation.RequireOpaqueHandle(
            authorizationId,
            "bimcleanupauth_",
            nameof(authorizationId));
        PublicationId = ContractValueValidation.RequireOpaqueHandle(
            publicationId,
            "bimpublication_",
            nameof(publicationId));
        BatchHandle = ContractValueValidation.RequireOpaqueHandle(
            batchHandle,
            "bimbatch_",
            nameof(batchHandle));
        ArtifactSetDigest = ContractValueValidation.RequireLowercaseSha256(
            artifactSetDigest,
            nameof(artifactSetDigest));
        Outcome = Enum.IsDefined(outcome)
            ? outcome
            : throw new ArgumentOutOfRangeException(nameof(outcome));
        CleanupEvidenceDigest = ContractValueValidation.RequireLowercaseSha256(
            cleanupEvidenceDigest,
            nameof(cleanupEvidenceDigest));
        CompletedAt = completedAt;
    }

    public string RequestId { get; }

    public AttemptBinding Binding { get; }

    public string AuthorizationId { get; }

    public string PublicationId { get; }

    public string BatchHandle { get; }

    public string ArtifactSetDigest { get; }

    public LocalCleanupOutcome Outcome { get; }

    public string CleanupEvidenceDigest { get; }

    public DateTimeOffset CompletedAt { get; }
}

internal sealed record CleanupAcknowledgementResponseEvidence
{
    internal CleanupAcknowledgementResponseEvidence(
        string requestId,
        string authorizationId,
        string receiptId,
        ServerCleanupOutcome outcome,
        DateTimeOffset serverTime)
    {
        RequestId = ContractValueValidation.RequireOpaqueHandle(
            requestId,
            "bimrequest_",
            nameof(requestId));
        AuthorizationId = ContractValueValidation.RequireOpaqueHandle(
            authorizationId,
            "bimcleanupauth_",
            nameof(authorizationId));
        ReceiptId = ContractValueValidation.RequireOpaqueHandle(
            receiptId,
            "bimcleanupack_",
            nameof(receiptId));
        Outcome = Enum.IsDefined(outcome)
            ? outcome
            : throw new ArgumentOutOfRangeException(nameof(outcome));
        ServerTime = serverTime;
    }

    public string RequestId { get; }

    public string AuthorizationId { get; }

    public string ReceiptId { get; }

    public ServerCleanupOutcome Outcome { get; }

    public DateTimeOffset ServerTime { get; }
}

internal static class CleanupAcknowledgementVerifier
{
    public static CleanupAcknowledgement Verify(
        AttemptSnapshot current,
        AttemptBinding binding,
        CleanupAcknowledgementRequestEvidence request,
        CleanupAcknowledgementResponseEvidence response)
    {
        ArgumentNullException.ThrowIfNull(current);
        ArgumentNullException.ThrowIfNull(binding);
        ArgumentNullException.ThrowIfNull(request);
        ArgumentNullException.ThrowIfNull(response);

        if (current.State is not AttemptState.AWAITING_CLEANUP_ACK
            and not AttemptState.COMPLETED)
        {
            throw new InvalidOperationException(
                "Cleanup acknowledgement can only be verified while "
                + "AWAITING_CLEANUP_ACK or as an identical COMPLETED replay.");
        }

        AttemptBinding expectedBinding = current.Binding
            ?? throw new InvalidOperationException(
                "Cleanup acknowledgement requires an active attempt binding.");
        PublicationReceipt publication = current.Publication
            ?? throw new InvalidOperationException(
                "Cleanup acknowledgement requires a READY publication.");
        CleanupAuthorization authorization = current.CleanupAuthorization
            ?? throw new InvalidOperationException(
                "Cleanup acknowledgement requires cleanup authorization.");
        LocalCleanupResult localResult = current.CleanupResult
            ?? throw new InvalidOperationException(
                "Cleanup acknowledgement requires a local cleanup result.");
        string registeredRequestId = current.CleanupAcknowledgementRequestId
            ?? throw new InvalidOperationException(
                "Cleanup acknowledgement request must be registered before send.");

        if (expectedBinding != binding
            || request.Binding != binding
            || !string.Equals(
                request.RequestId,
                registeredRequestId,
                StringComparison.Ordinal)
            || !string.Equals(
                request.AuthorizationId,
                authorization.AuthorizationId,
                StringComparison.Ordinal)
            || !string.Equals(
                request.PublicationId,
                publication.PublicationId,
                StringComparison.Ordinal)
            || !string.Equals(
                request.BatchHandle,
                publication.BatchHandle,
                StringComparison.Ordinal)
            || !string.Equals(
                request.ArtifactSetDigest,
                publication.ArtifactSetDigest,
                StringComparison.Ordinal)
            || request.Outcome != localResult.Outcome
            || !string.Equals(
                request.CleanupEvidenceDigest,
                localResult.EvidenceDigest,
                StringComparison.Ordinal)
            || request.CompletedAt != localResult.CompletedAt)
        {
            throw new InvalidOperationException(
                "Cleanup acknowledgement request does not match local state.");
        }

        ServerCleanupOutcome expectedOutcome = localResult.Outcome switch
        {
            LocalCleanupOutcome.DELETED => ServerCleanupOutcome.DELETED,
            LocalCleanupOutcome.ALREADY_ABSENT =>
                ServerCleanupOutcome.ALREADY_ABSENT,
            _ => throw new InvalidOperationException(
                "Local cleanup outcome cannot be acknowledged."),
        };
        if (!string.Equals(
                response.RequestId,
                registeredRequestId,
                StringComparison.Ordinal)
            || !string.Equals(
                response.AuthorizationId,
                authorization.AuthorizationId,
                StringComparison.Ordinal)
            || response.Outcome == ServerCleanupOutcome.FAILED
            || response.Outcome != expectedOutcome
            || !CleanupAcknowledgementTiming.IsAcceptedAfterCompletion(
                response.ServerTime,
                localResult.CompletedAt))
        {
            throw new InvalidOperationException(
                "Server cleanup acknowledgement does not match the sent request.");
        }

        return new CleanupAcknowledgement(
            response.ReceiptId,
            response.RequestId,
            authorization.AuthorizationId,
            binding,
            publication.PublicationId,
            publication.BatchHandle,
            publication.ArtifactSetDigest,
            localResult.EvidenceDigest,
            response.ServerTime);
    }
}
