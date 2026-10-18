using Wire = Zhuoyu.Bim.WorkerNode.Protocol.V1;

namespace Zhuoyu.Bim.WorkerNode.Core;

internal static class ProtocolStateMapping
{
    internal static AttemptBinding ToCoreBinding(
        this Wire.WorkerBinding binding) => new(
            binding.NodeId,
            binding.AttemptHandle,
            binding.LeaseEpoch,
            binding.FencingTokenDigest);

    internal static PublicationReceipt ToCorePublicationReceipt(
        this Wire.PublicationStatusResponse response)
    {
        if (response.State != Wire.PublicationState.READY_PUBLISHED
            || response.PublicationHandle is null)
        {
            throw new InvalidOperationException(
                "Only READY_PUBLISHED can become trusted publication state.");
        }

        return new PublicationReceipt(
            response.Binding.ToCoreBinding(),
            response.PublicationHandle,
            response.BatchHandle,
            response.ArtifactSetDigest,
            response.ServerTime);
    }

    internal static CleanupAuthorization ToCoreAuthorization(
        this Wire.CleanupAuthorization authorization) => new(
            authorization.AuthorizationHandle,
            authorization.CleanupCredential,
            authorization.Binding.ToCoreBinding(),
            authorization.PublicationHandle,
            authorization.BatchHandle,
            authorization.ArtifactSetDigest,
            authorization.IssuedAt,
            authorization.ExpiresAt);

    internal static CleanupAcknowledgementRequestEvidence ToCoreEvidence(
        this Wire.CleanupAcknowledgementRequest request)
    {
        LocalCleanupOutcome outcome = request.Result switch
        {
            Wire.CleanupResult.DELETED => LocalCleanupOutcome.DELETED,
            Wire.CleanupResult.ALREADY_ABSENT =>
                LocalCleanupOutcome.ALREADY_ABSENT,
            _ => throw new InvalidOperationException(
                "A failed cleanup request cannot become completion evidence."),
        };
        return new CleanupAcknowledgementRequestEvidence(
            request.Metadata.RequestId,
            request.Binding.ToCoreBinding(),
            request.AuthorizationHandle,
            request.PublicationHandle,
            request.BatchHandle,
            request.ArtifactSetDigest,
            outcome,
            request.CleanupEvidenceDigest,
            request.CompletedAt);
    }

    internal static CleanupAcknowledgementResponseEvidence ToCoreEvidence(
        this Wire.CleanupAcknowledgementResponse response)
    {
        ServerCleanupOutcome outcome = response.Result switch
        {
            Wire.CleanupResult.DELETED => ServerCleanupOutcome.DELETED,
            Wire.CleanupResult.ALREADY_ABSENT =>
                ServerCleanupOutcome.ALREADY_ABSENT,
            Wire.CleanupResult.FAILED => ServerCleanupOutcome.FAILED,
            _ => throw new InvalidOperationException(
                "Cleanup acknowledgement response has an unknown result."),
        };
        return new CleanupAcknowledgementResponseEvidence(
            response.Metadata.RequestId,
            response.AuthorizationHandle,
            response.ReceiptHandle,
            outcome,
            response.ServerTime);
    }
}
