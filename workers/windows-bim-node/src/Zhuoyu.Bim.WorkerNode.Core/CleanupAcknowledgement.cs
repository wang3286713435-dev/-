namespace Zhuoyu.Bim.WorkerNode.Core;

internal static class CleanupAcknowledgementTiming
{
    internal static readonly TimeSpan MaximumCrossMachineClockSkew =
        TimeSpan.FromSeconds(5);

    internal static bool IsAcceptedAfterCompletion(
        DateTimeOffset acceptedAt,
        DateTimeOffset completedAt) =>
        acceptedAt >= completedAt - MaximumCrossMachineClockSkew;
}

public sealed record CleanupAcknowledgement
{
    internal CleanupAcknowledgement(
        string acknowledgementId,
        string requestId,
        string authorizationId,
        AttemptBinding binding,
        string publicationId,
        string batchHandle,
        string artifactSetDigest,
        string cleanupEvidenceDigest,
        DateTimeOffset acceptedAt)
    {
        AcknowledgementId = ContractValueValidation.RequireOpaqueHandle(
            acknowledgementId,
            "bimcleanupack_",
            nameof(acknowledgementId));
        RequestId = ContractValueValidation.RequireOpaqueHandle(
            requestId,
            "bimrequest_",
            nameof(requestId));
        AuthorizationId = ContractValueValidation.RequireOpaqueHandle(
            authorizationId,
            "bimcleanupauth_",
            nameof(authorizationId));
        Binding = binding ?? throw new ArgumentNullException(nameof(binding));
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
        CleanupEvidenceDigest = ContractValueValidation.RequireLowercaseSha256(
            cleanupEvidenceDigest,
            nameof(cleanupEvidenceDigest));
        AcceptedAt = acceptedAt;
    }

    public string AcknowledgementId { get; }

    public string RequestId { get; }

    public string AuthorizationId { get; }

    public AttemptBinding Binding { get; }

    public string PublicationId { get; }

    public string BatchHandle { get; }

    public string ArtifactSetDigest { get; }

    public string CleanupEvidenceDigest { get; }

    public DateTimeOffset AcceptedAt { get; }

}
