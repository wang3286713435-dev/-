using System.Text.Json.Serialization;

namespace Zhuoyu.Bim.WorkerNode.Protocol.V1;

public enum UploadSlot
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

public enum FinalizeState
{
    UPLOAD_COMPLETE,
    OUTCOME_UNKNOWN,
    REJECTED,
}

public sealed record UploadMember
{
    [JsonConstructor]
    public UploadMember(
        UploadSlot slot,
        long sizeBytes,
        string? contentSha256,
        string? mimeType)
    {
        Slot = Enum.IsDefined(slot)
            ? slot
            : throw new ArgumentOutOfRangeException(nameof(slot));
        if (sizeBytes < 1
            || sizeBytes > ProtocolValidation.MaxCrossLanguageSafeInteger)
        {
            throw new ArgumentOutOfRangeException(
                nameof(sizeBytes),
                sizeBytes,
                "sizeBytes must be a positive cross-language safe integer.");
        }

        SizeBytes = sizeBytes;
        ContentSha256 = ProtocolValidation.RequireDigest(
            contentSha256,
            nameof(contentSha256));
        string expectedMimeType = MimeTypeFor(slot);
        MimeType = StringComparer.Ordinal.Equals(mimeType, expectedMimeType)
            ? mimeType!
            : throw new ArgumentException(
                "mimeType must match the frozen upload slot.",
                nameof(mimeType));
    }

    [JsonInclude]
    [JsonRequired]
    public UploadSlot Slot { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public long SizeBytes { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string ContentSha256 { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string MimeType { get; private init; }

    private static string MimeTypeFor(UploadSlot slot)
    {
        return slot switch
        {
            UploadSlot.FRAGMENTS_MODEL => "application/octet-stream",
            UploadSlot.THUMBNAIL_IMAGE or UploadSlot.PREVIEW_IMAGE => "image/png",
            UploadSlot.PROPERTIES
                or UploadSlot.RELATIONS
                or UploadSlot.COMPONENT_INDEX
                or UploadSlot.MODEL_METADATA
                or UploadSlot.QUALITY_REPORT
                or UploadSlot.CANDIDATE_MANIFEST => "application/json",
            _ => throw new ArgumentOutOfRangeException(nameof(slot), slot, null),
        };
    }
}

public sealed record MultipartCreateRequest
{
    private static readonly UploadSlot[] CanonicalSlots =
        Enum.GetValues<UploadSlot>();

    [JsonConstructor]
    public MultipartCreateRequest(
        Metadata? metadata,
        WorkerBinding? binding,
        string? attemptCredential,
        string? commandHandle,
        string? packageSchemaVersion,
        IReadOnlyList<UploadMember>? members,
        string? inventoryDigest)
    {
        Metadata = metadata ?? throw new ArgumentNullException(nameof(metadata));
        Binding = binding ?? throw new ArgumentNullException(nameof(binding));
        AttemptCredential = ProtocolValidation.RequireCredential(
            attemptCredential,
            "bimcred_",
            nameof(attemptCredential));
        CommandHandle = ProtocolValidation.RequireHandle(
            commandHandle,
            "bimcmd_",
            nameof(commandHandle));
        if (!StringComparer.Ordinal.Equals(
            packageSchemaVersion,
            BimWorkerProtocolV1.ExactSourcePackageSchemaVersion))
        {
            throw new ArgumentException(
                "packageSchemaVersion must be the exact-source schema.",
                nameof(packageSchemaVersion));
        }

        UploadMember[] safeMembers = members?.ToArray()
            ?? throw new ArgumentNullException(nameof(members));
        if (!safeMembers.Select(member => member.Slot).SequenceEqual(CanonicalSlots))
        {
            throw new ArgumentException(
                "members must contain the canonical eight payloads plus candidate manifest.",
                nameof(members));
        }

        PackageSchemaVersion = packageSchemaVersion;
        Members = Array.AsReadOnly(safeMembers);
        InventoryDigest = ProtocolValidation.RequireDigest(
            inventoryDigest,
            nameof(inventoryDigest));
    }

    [JsonInclude]
    [JsonRequired]
    public Metadata Metadata { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public WorkerBinding Binding { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string AttemptCredential { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string CommandHandle { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string PackageSchemaVersion { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public IReadOnlyList<UploadMember> Members { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string InventoryDigest { get; private init; }

    public override string ToString()
    {
        return $"MultipartCreateRequest {{ Metadata = {Metadata}, Binding = {Binding}, "
            + "AttemptCredential = [REDACTED], "
            + $"CommandHandle = {CommandHandle}, "
            + $"PackageSchemaVersion = {PackageSchemaVersion}, "
            + $"Members = [{string.Join(", ", Members)}], "
            + $"InventoryDigest = {InventoryDigest} }}";
    }
}

public sealed record MultipartFinalizeResponse
{
    [JsonConstructor]
    public MultipartFinalizeResponse(
        Metadata? metadata,
        WorkerBinding? binding,
        string? batchHandle,
        string? commandHandle,
        FinalizeState state,
        string? inventoryDigest,
        bool idempotentReplay,
        DateTimeOffset serverTime)
    {
        Metadata = metadata ?? throw new ArgumentNullException(nameof(metadata));
        Binding = binding ?? throw new ArgumentNullException(nameof(binding));
        BatchHandle = ProtocolValidation.RequireHandle(
            batchHandle,
            "bimbatch_",
            nameof(batchHandle));
        CommandHandle = ProtocolValidation.RequireHandle(
            commandHandle,
            "bimcmd_",
            nameof(commandHandle));
        State = Enum.IsDefined(state)
            ? state
            : throw new ArgumentOutOfRangeException(nameof(state));
        InventoryDigest = ProtocolValidation.RequireDigest(
            inventoryDigest,
            nameof(inventoryDigest));
        IdempotentReplay = idempotentReplay;
        ServerTime = serverTime;
    }

    [JsonInclude]
    [JsonRequired]
    public Metadata Metadata { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public WorkerBinding Binding { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string BatchHandle { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string CommandHandle { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public FinalizeState State { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string InventoryDigest { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public bool IdempotentReplay { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public DateTimeOffset ServerTime { get; private init; }
}
