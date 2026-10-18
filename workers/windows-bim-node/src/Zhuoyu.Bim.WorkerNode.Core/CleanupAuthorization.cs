namespace Zhuoyu.Bim.WorkerNode.Core;

public sealed record CleanupAuthorization
{
    private string authorizationId = string.Empty;
    private string credential = string.Empty;
    private AttemptBinding binding = null!;
    private string publicationId = string.Empty;
    private string batchHandle = string.Empty;
    private string artifactSetDigest = string.Empty;
    private DateTimeOffset issuedAt;
    private DateTimeOffset expiresAt;

    internal CleanupAuthorization(
        string authorizationId,
        string credential,
        AttemptBinding binding,
        string publicationId,
        string batchHandle,
        string artifactSetDigest,
        DateTimeOffset issuedAt,
        DateTimeOffset expiresAt)
    {
        AuthorizationId = authorizationId;
        Credential = credential;
        Binding = binding;
        PublicationId = publicationId;
        BatchHandle = batchHandle;
        ArtifactSetDigest = artifactSetDigest;
        IssuedAt = issuedAt;
        ExpiresAt = expiresAt;

        if (ExpiresAt <= IssuedAt)
        {
            throw new ArgumentException(
                "Cleanup authorization must expire after it is issued.",
                nameof(expiresAt));
        }
    }

    public string AuthorizationId
    {
        get => authorizationId;
        init => authorizationId = ContractValueValidation.RequireOpaqueHandle(
            value,
            "bimcleanupauth_",
            "authorizationId");
    }

    public string Credential
    {
        get => credential;
        init => credential = ContractValueValidation.RequireOpaqueHandle(
            value,
            "bimcleanup_",
            "credential");
    }

    public AttemptBinding Binding
    {
        get => binding;
        init => binding = value ?? throw new ArgumentNullException(
            "binding");
    }

    public string PublicationId
    {
        get => publicationId;
        init => publicationId = ContractValueValidation.RequireOpaqueHandle(
            value,
            "bimpublication_",
            "publicationId");
    }

    public string BatchHandle
    {
        get => batchHandle;
        init => batchHandle = ContractValueValidation.RequireOpaqueHandle(
            value,
            "bimbatch_",
            "batchHandle");
    }

    public string ArtifactSetDigest
    {
        get => artifactSetDigest;
        init => artifactSetDigest =
            ContractValueValidation.RequireLowercaseSha256(
            value,
            "artifactSetDigest");
    }

    public DateTimeOffset IssuedAt
    {
        get => issuedAt;
        init => issuedAt = value;
    }

    public DateTimeOffset ExpiresAt
    {
        get => expiresAt;
        init => expiresAt = value;
    }

    public bool IsValidAt(DateTimeOffset observedAt)
    {
        return observedAt >= IssuedAt && observedAt < ExpiresAt;
    }

    public override string ToString()
    {
        return $"CleanupAuthorization {{ AuthorizationId = {AuthorizationId}, "
            + "Credential = [REDACTED], "
            + $"Binding = {Binding}, PublicationId = {PublicationId}, "
            + $"BatchHandle = {BatchHandle}, "
            + $"ArtifactSetDigest = {ArtifactSetDigest}, "
            + $"IssuedAt = {IssuedAt:O}, ExpiresAt = {ExpiresAt:O} }}";
    }

}
