using Zhuoyu.Bim.WorkerNode.Protocol.V1;

namespace Zhuoyu.Bim.WorkerNode.Core;

internal enum TransferAction
{
    MODEL_SOURCE_READ,
}

internal sealed record ExportTicketRequest(
    Metadata Metadata,
    WorkerBinding Binding,
    string AttemptCredential)
{
    public override string ToString() =>
        $"ExportTicketRequest {{ Metadata = {Metadata}, Binding = {Binding}, AttemptCredential = [REDACTED] }}";
}

internal sealed record ExportTicket(
    string TicketCredential,
    string IssuerInstanceHandle,
    string NodeId,
    string AttemptHandle,
    TransferAction Action,
    string SourceHandle,
    string SourceBindingDigest,
    long MaxBytes,
    long LeaseEpoch,
    string FencingTokenDigest,
    DateTimeOffset IssuedAt,
    DateTimeOffset ExpiresAt)
{
    public override string ToString() =>
        $"ExportTicket {{ TicketCredential = [REDACTED], IssuerInstanceHandle = {IssuerInstanceHandle}, NodeId = {NodeId}, AttemptHandle = {AttemptHandle}, SourceHandle = {SourceHandle} }}";
}

internal sealed record TicketExchangeRequest(
    string TicketCredential,
    string IssuerInstanceHandle,
    string AttemptCredential,
    string NodeId,
    string AttemptHandle,
    long LeaseEpoch,
    string FencingTokenDigest)
{
    public override string ToString() =>
        $"TicketExchangeRequest {{ TicketCredential = [REDACTED], IssuerInstanceHandle = {IssuerInstanceHandle}, AttemptCredential = [REDACTED], NodeId = {NodeId}, AttemptHandle = {AttemptHandle} }}";
}

internal sealed record TransferSession(
    string SessionCredential,
    string IssuerInstanceHandle,
    string NodeId,
    string AttemptHandle,
    string SourceHandle,
    long LeaseEpoch,
    string FencingTokenDigest,
    string SourceBindingDigest,
    long SourceSizeBytes,
    string SourceSha256,
    int MaxRangeBytes,
    long NextOffset,
    DateTimeOffset IssuedAt,
    DateTimeOffset ExpiresAt)
{
    public override string ToString() =>
        $"TransferSession {{ SessionCredential = [REDACTED], IssuerInstanceHandle = {IssuerInstanceHandle}, NodeId = {NodeId}, AttemptHandle = {AttemptHandle}, SourceHandle = {SourceHandle}, SourceSizeBytes = {SourceSizeBytes} }}";
}

internal sealed record RangeRequest(
    string SessionCredential,
    string IssuerInstanceHandle,
    string AttemptCredential,
    string NodeId,
    string AttemptHandle,
    long LeaseEpoch,
    string FencingTokenDigest,
    long Offset,
    int Length)
{
    public override string ToString() =>
        $"RangeRequest {{ SessionCredential = [REDACTED], IssuerInstanceHandle = {IssuerInstanceHandle}, AttemptCredential = [REDACTED], NodeId = {NodeId}, AttemptHandle = {AttemptHandle}, Offset = {Offset}, Length = {Length} }}";
}
