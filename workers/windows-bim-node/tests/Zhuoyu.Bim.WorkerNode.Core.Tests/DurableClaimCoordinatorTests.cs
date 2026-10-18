using Xunit;
using Zhuoyu.Bim.WorkerNode.Protocol.V1;

namespace Zhuoyu.Bim.WorkerNode.Core.Tests;

public sealed class DurableClaimCoordinatorTests
{
    [Fact]
    public async Task ReplaysThePersistedRequestAfterAnAmbiguousNetworkFailure()
    {
        AttemptClaimRequest request = Request('1');
        var journal = new MemoryJournal();
        var client = new QueueClaimClient(
            _ => throw new HttpRequestException("connection reset"),
            sent => Response(sent));
        var coordinator = new DurableClaimCoordinator(journal, client);

        await Assert.ThrowsAsync<HttpRequestException>(() => coordinator.ClaimAsync(
            request.NodeId,
            () => request,
            CancellationToken.None));
        AttemptClaimResponse response = await coordinator.ClaimAsync(
            request.NodeId,
            () => Request('2'),
            CancellationToken.None);

        Assert.Equal(2, client.Requests.Count);
        Assert.All(
            client.Requests,
            sent => Assert.Equal(
                request.Metadata.RequestId,
                sent.Metadata.RequestId));
        Assert.Equal(request.Metadata.RequestId, response.Metadata.RequestId);
        Assert.NotNull(journal.Exchange?.Response);
    }

    [Fact]
    public async Task ReturnsAPersistedResponseWithoutRepeatingTheNetworkCall()
    {
        AttemptClaimRequest request = Request('3');
        var journal = new MemoryJournal
        {
            Exchange = new ClaimExchange(request, Response(request)),
        };
        var client = new QueueClaimClient(
            _ => throw new InvalidOperationException("must not call network"));
        var coordinator = new DurableClaimCoordinator(journal, client);

        AttemptClaimResponse response = await coordinator.ClaimAsync(
            request.NodeId,
            () => Request('4'),
            CancellationToken.None);

        Assert.Equal(request.Metadata.RequestId, response.Metadata.RequestId);
        Assert.Empty(client.Requests);
    }

    [Fact]
    public async Task PersistsTheRequestBeforeCallingTheRemoteGateway()
    {
        AttemptClaimRequest request = Request('5');
        var events = new List<string>();
        var journal = new MemoryJournal(events);
        var client = new QueueClaimClient(
            sent =>
            {
                events.Add("remote");
                return Response(sent);
            });
        var coordinator = new DurableClaimCoordinator(journal, client);

        await coordinator.ClaimAsync(
            request.NodeId,
            () => request,
            CancellationToken.None);

        Assert.Equal(["persist-request", "remote", "persist-response"], events);
    }

    [Fact]
    public async Task RejectsAFactoryForAnotherNodeBeforePersistingIt()
    {
        AttemptClaimRequest expectedNode = Request('6');
        AttemptClaimRequest otherNode = new(
            expectedNode.Metadata,
            Handle("bimnode_", 'c'),
            expectedNode.AgentBuildDigest,
            expectedNode.Capabilities,
            expectedNode.AvailableRvtSlots,
            expectedNode.AvailableIfcSlots);
        var journal = new MemoryJournal();
        var coordinator = new DurableClaimCoordinator(
            journal,
            new QueueClaimClient(_ => Response(otherNode)));

        await Assert.ThrowsAsync<InvalidOperationException>(() =>
            coordinator.ClaimAsync(
                expectedNode.NodeId,
                () => otherNode,
                CancellationToken.None));

        Assert.Null(journal.Exchange);
    }

    private static AttemptClaimRequest Request(char value) => new(
        new Metadata(
            BimWorkerProtocolV1.Version,
            Handle("bimrequest_", value),
            DateTimeOffset.Parse("2026-08-08T02:30:00Z")),
        Handle("bimnode_", 'a'),
        Digest('b'),
        [NodeCapability.IFC_OPEN_SOURCE],
        availableRvtSlots: 0,
        availableIfcSlots: 1);

    private static AttemptClaimResponse Response(AttemptClaimRequest request) => new(
        request.Metadata,
        ClaimDisposition.NO_WORK,
        null,
        null,
        request.Metadata.SentAt.AddSeconds(30));

    private static string Handle(string prefix, char value) =>
        prefix + new string(value, 64);

    private static string Digest(char value) => new(value, 64);

    private sealed class QueueClaimClient(
        params Func<AttemptClaimRequest, AttemptClaimResponse>[] responses)
        : IAttemptClaimClient
    {
        private readonly Queue<Func<AttemptClaimRequest, AttemptClaimResponse>>
            queue = new(responses);

        internal List<AttemptClaimRequest> Requests { get; } = [];

        public Task<AttemptClaimResponse> ClaimAsync(
            AttemptClaimRequest request,
            CancellationToken cancellationToken)
        {
            Requests.Add(request);
            return Task.FromResult(queue.Dequeue()(request));
        }
    }

    private sealed class MemoryJournal(List<string>? events = null)
        : IClaimExchangeJournal
    {
        public ClaimExchange? Exchange { get; set; }

        public ClaimExchange Begin(AttemptClaimRequest request)
        {
            if (Exchange is not null) return Exchange;
            events?.Add("persist-request");
            return Exchange = new ClaimExchange(request, null);
        }

        public ClaimExchange? Load(string nodeId) => Exchange;

        public ClaimExchange RecordResponse(
            string nodeId,
            string requestId,
            AttemptClaimResponse response)
        {
            events?.Add("persist-response");
            return Exchange = new ClaimExchange(Exchange!.Request, response);
        }

        public void Complete(
            string nodeId,
            string requestId,
            ClaimAdoptionProof proof) => Exchange = null;
    }
}
