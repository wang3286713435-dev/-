using Zhuoyu.Bim.WorkerNode.Protocol.V1;

namespace Zhuoyu.Bim.WorkerNode.Core;

internal sealed record UploadObjectTarget(
    UploadSlot Slot,
    string ObjectHandle);

internal sealed record MultipartCreateResponse(
    Metadata Metadata,
    WorkerBinding Binding,
    string BatchHandle,
    string SessionHandle,
    string UploadCredential,
    int PartSizeBytes,
    IReadOnlyList<UploadObjectTarget> Targets,
    bool RequiresUpload,
    DateTimeOffset ExpiresAt)
{
    public override string ToString() =>
        $"MultipartCreateResponse {{ Metadata = {Metadata}, Binding = {Binding}, BatchHandle = {BatchHandle}, SessionHandle = {SessionHandle}, UploadCredential = [REDACTED], PartSizeBytes = {PartSizeBytes} }}";
}

internal sealed record PartUploadRequest(
    Metadata Metadata,
    WorkerBinding Binding,
    string SessionHandle,
    string UploadCredential,
    UploadSlot Slot,
    string ObjectHandle,
    int PartNumber,
    long Offset,
    int Length,
    string ContentSha256,
    bool FinalPart)
{
    public override string ToString() =>
        $"PartUploadRequest {{ Metadata = {Metadata}, Binding = {Binding}, SessionHandle = {SessionHandle}, UploadCredential = [REDACTED], Slot = {Slot}, ObjectHandle = {ObjectHandle}, PartNumber = {PartNumber}, Offset = {Offset}, Length = {Length}, ContentSha256 = {ContentSha256}, FinalPart = {FinalPart} }}";
}

internal sealed record PartUploadResponse(
    Metadata Metadata,
    WorkerBinding Binding,
    string SessionHandle,
    UploadSlot Slot,
    string ObjectHandle,
    int PartNumber,
    string PartReceiptHandle,
    long NextOffset,
    DateTimeOffset ServerTime);

internal sealed record MultipartFinalizeRequest(
    Metadata Metadata,
    WorkerBinding Binding,
    string AttemptCredential,
    string SessionHandle,
    string UploadCredential,
    string BatchHandle,
    string CommandHandle,
    string InventoryDigest)
{
    public override string ToString() =>
        $"MultipartFinalizeRequest {{ Metadata = {Metadata}, Binding = {Binding}, AttemptCredential = [REDACTED], SessionHandle = {SessionHandle}, UploadCredential = [REDACTED], BatchHandle = {BatchHandle}, CommandHandle = {CommandHandle}, InventoryDigest = {InventoryDigest} }}";
}
