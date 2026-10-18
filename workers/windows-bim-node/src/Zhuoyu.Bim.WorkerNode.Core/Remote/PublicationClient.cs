using Zhuoyu.Bim.WorkerNode.Protocol.V1;
using WireCleanupAuthorization =
    Zhuoyu.Bim.WorkerNode.Protocol.V1.CleanupAuthorization;

namespace Zhuoyu.Bim.WorkerNode.Core;

public sealed partial class BimWorkerTrustedClient
{
    public async Task<PublicationStatusResponse> GetPublicationStatusAsync(
        WorkerAttemptContext attempt,
        string commandHandle,
        CancellationToken cancellationToken)
    {
        ArgumentNullException.ThrowIfNull(attempt);
        string safeCommand = ProtocolWireValidation.RequireHandle(
            commandHandle,
            "bimcmd_",
            nameof(commandHandle));
        var request = new PublicationStatusRequest(
            ProtocolWireValidation.NewMetadata(timeProvider),
            attempt.Binding);
        PublicationStatusResponse response = await PostJsonAsync<
            PublicationStatusRequest,
            PublicationStatusResponse>(
                BimWorkerRemoteRoutes.PublicationStatus(safeCommand),
                request,
                cancellationToken).ConfigureAwait(false);
        RequireResponseMetadata(response.Metadata, request.Metadata);
        RequireExactBinding(response.Binding, attempt.Binding);
        return response;
    }

    public async Task<PublicationStatusResponse> WaitForPublicationAsync(
        WorkerAttemptContext attempt,
        string commandHandle,
        TimeSpan pollInterval,
        CancellationToken cancellationToken)
    {
        if (pollInterval <= TimeSpan.Zero
            || pollInterval > TimeSpan.FromMinutes(1))
        {
            throw new ArgumentOutOfRangeException(
                nameof(pollInterval),
                pollInterval,
                "The publication poll interval must be at most one minute.");
        }

        while (true)
        {
            PublicationStatusResponse response =
                await GetPublicationStatusAsync(
                    attempt,
                    commandHandle,
                    cancellationToken).ConfigureAwait(false);
            if (response.State is
                PublicationState.CANDIDATE_PUBLISHED
                or PublicationState.READY_PUBLISHED
                or PublicationState.FAILED
                or PublicationState.CANCELED
                or PublicationState.SUPERSEDED)
            {
                return response;
            }
            await Task.Delay(pollInterval, cancellationToken)
                .ConfigureAwait(false);
        }
    }

    public async Task<WireCleanupAuthorization> GetCleanupAuthorizationAsync(
        WorkerAttemptContext attempt,
        CancellationToken cancellationToken)
    {
        ArgumentNullException.ThrowIfNull(attempt);
        var request = new PublicationStatusRequest(
            ProtocolWireValidation.NewMetadata(timeProvider),
            attempt.Binding);
        WireCleanupAuthorization response = await PostJsonAsync<
            PublicationStatusRequest,
            WireCleanupAuthorization>(
                BimWorkerRemoteRoutes.CleanupAuthorization(
                    attempt.Binding.AttemptHandle),
                request,
                cancellationToken).ConfigureAwait(false);
        RequireExactBinding(response.Binding, attempt.Binding);
        return response;
    }

    public async Task<CleanupAcknowledgementResponse> AcknowledgeCleanupAsync(
        CleanupAcknowledgementRequest request,
        CancellationToken cancellationToken)
    {
        ArgumentNullException.ThrowIfNull(request);
        for (int attempt = 1; attempt <= 3; attempt++)
        {
            try
            {
                CleanupAcknowledgementResponse response =
                    await PostJsonAsync<
                        CleanupAcknowledgementRequest,
                        CleanupAcknowledgementResponse>(
                            BimWorkerRemoteRoutes.CleanupAcknowledgements(
                                request.Binding.AttemptHandle),
                            request,
                            cancellationToken).ConfigureAwait(false);
                RequireCleanupAcknowledgement(response, request);
                return response;
            }
            catch (HttpRequestException)
            {
                cancellationToken.ThrowIfCancellationRequested();
                if (attempt == 3) break;
                // The exact persisted requestId and evidence are reused so the
                // server can return the original acknowledgement after a lost
                // response without recording a second cleanup event.
            }
        }
        throw new BimWorkerTrustedClientException(
            "CLEANUP_ACK_OUTCOME_UNKNOWN");
    }

    private static void RequireCleanupAcknowledgement(
        CleanupAcknowledgementResponse response,
        CleanupAcknowledgementRequest request)
    {
        RequireResponseMetadata(response.Metadata, request.Metadata);
        ProtocolWireValidation.RequireHandle(
            response.ReceiptHandle,
            "bimcleanupack_",
            "receiptHandle");
        if (!StringComparer.Ordinal.Equals(
                response.AuthorizationHandle,
                request.AuthorizationHandle)
            || response.Result != request.Result)
        {
            throw new BimWorkerTrustedClientException(
                "CLEANUP_ACK_MISMATCH");
        }
    }
}
