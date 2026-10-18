namespace Zhuoyu.Bim.WorkerNode.Core;

public enum LocalCleanupOutcome
{
    DELETED,
    ALREADY_ABSENT,
}

public sealed record LocalCleanupResult
{
    public LocalCleanupResult(
        string authorizationId,
        AttemptBinding binding,
        string publicationId,
        string batchHandle,
        string artifactSetDigest,
        LocalCleanupOutcome outcome,
        DateTimeOffset completedAt,
        string evidenceDigest)
    {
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
        Outcome = Enum.IsDefined(outcome)
            ? outcome
            : throw new ArgumentOutOfRangeException(
                nameof(outcome),
                outcome,
                "Cleanup outcome must be a known contract value.");
        CompletedAt = completedAt;
        EvidenceDigest = ContractValueValidation.RequireLowercaseSha256(
            evidenceDigest,
            nameof(evidenceDigest));
    }

    public string AuthorizationId { get; }

    public AttemptBinding Binding { get; }

    public string PublicationId { get; }

    public string BatchHandle { get; }

    public string ArtifactSetDigest { get; }

    public LocalCleanupOutcome Outcome { get; }

    public DateTimeOffset CompletedAt { get; }

    public string EvidenceDigest { get; }

}
