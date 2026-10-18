using Zhuoyu.Bim.WorkerNode.Protocol.V1;

namespace Zhuoyu.Bim.WorkerNode.Core;

public interface IAttemptClaimClient
{
    Task<AttemptClaimResponse> ClaimAsync(
        AttemptClaimRequest request,
        CancellationToken cancellationToken);
}

public sealed class DurableClaimCoordinator
{
    private readonly IClaimExchangeJournal journal;
    private readonly IAttemptClaimClient client;
    private readonly SemaphoreSlim singleFlight = new(1, 1);

    public DurableClaimCoordinator(
        IClaimExchangeJournal journal,
        IAttemptClaimClient client)
    {
        this.journal = journal ?? throw new ArgumentNullException(nameof(journal));
        this.client = client ?? throw new ArgumentNullException(nameof(client));
    }

    public async Task<AttemptClaimResponse> ClaimAsync(
        string nodeId,
        Func<AttemptClaimRequest> requestFactory,
        CancellationToken cancellationToken)
    {
        ArgumentNullException.ThrowIfNull(requestFactory);
        await singleFlight.WaitAsync(cancellationToken).ConfigureAwait(false);
        try
        {
            ClaimExchange? exchange = journal.Load(nodeId);
            if (exchange is null)
            {
                AttemptClaimRequest request = requestFactory();
                if (!StringComparer.Ordinal.Equals(request.NodeId, nodeId))
                {
                    throw new InvalidOperationException(
                        "Claim request factory returned another node identity.");
                }

                exchange = journal.Begin(request);
            }
            if (!StringComparer.Ordinal.Equals(
                    exchange.Request.NodeId,
                    nodeId))
            {
                throw new InvalidDataException(
                    "Persisted claim exchange belongs to another node.");
            }

            if (exchange.Response is not null)
            {
                return exchange.Response;
            }

            AttemptClaimResponse response = await client.ClaimAsync(
                exchange.Request,
                cancellationToken).ConfigureAwait(false);
            return journal.RecordResponse(
                nodeId,
                exchange.Request.Metadata.RequestId,
                response).Response!;
        }
        finally
        {
            singleFlight.Release();
        }
    }

    public void CompleteNonClaim(string nodeId, string requestId)
    {
        ClaimExchange exchange = journal.Load(nodeId)
            ?? throw new KeyNotFoundException(
                "Claim exchange does not exist for this node.");
        if (!StringComparer.Ordinal.Equals(
                exchange.Request.Metadata.RequestId,
                requestId)
            || exchange.Response is null)
        {
            throw new InvalidOperationException(
                "Claim exchange has not produced the expected response.");
        }

        journal.Complete(
            nodeId,
            requestId,
            ClaimAdoptionProof.ForNonClaim(exchange.Response));
    }

    public void CompleteClaimed(
        string nodeId,
        string requestId,
        VersionedAttemptSnapshot persistedAttempt)
    {
        ClaimExchange exchange = journal.Load(nodeId)
            ?? throw new KeyNotFoundException(
                "Claim exchange does not exist for this node.");
        if (!StringComparer.Ordinal.Equals(
                exchange.Request.Metadata.RequestId,
                requestId)
            || exchange.Response is null)
        {
            throw new InvalidOperationException(
                "Claim exchange has not produced the expected response.");
        }

        journal.Complete(
            nodeId,
            requestId,
            ClaimAdoptionProof.ForPersistedAttempt(
                exchange.Response,
                persistedAttempt));
    }
}
