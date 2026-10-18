namespace Zhuoyu.Bim.WorkerNode.Core;

public sealed record PublicationReceipt
{
    internal PublicationReceipt(
        AttemptBinding binding,
        string publicationId,
        string batchHandle,
        string artifactSetDigest,
        DateTimeOffset publishedAt)
    {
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
        PublishedAt = publishedAt;
    }

    public AttemptBinding Binding { get; }

    public string PublicationId { get; }

    public string BatchHandle { get; }

    public string ArtifactSetDigest { get; }

    public DateTimeOffset PublishedAt { get; }

}
