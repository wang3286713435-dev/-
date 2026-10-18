using System.Net;
using System.Text;
using Zhuoyu.Bim.WorkerNode.Protocol.V1;
using Zhuoyu.Bim.WorkerNode.Core;

namespace Zhuoyu.Bim.WorkerNode.TrustedClient.Tests;

internal static class TestProtocol
{
    internal static string Handle(string prefix, char value) =>
        prefix + new string(value, 64);

    internal static string Digest(char value) => new(value, 64);

    internal static WorkerAttemptContext Attempt() => new(
        new WorkerBinding(
            Handle("bimnode_", '1'),
            Handle("bimattempt_", '2'),
            7,
            Digest('3')),
        Handle("bimcred_", '4'));

    internal static ClaimedAttempt ClaimedAttempt()
    {
        WorkerAttemptContext attempt = Attempt();
        DateTimeOffset issuedAt = DateTimeOffset.Parse("2026-08-08T01:00:00Z");
        return new ClaimedAttempt(
            attempt.AttemptCredential,
            attempt.Binding.NodeId,
            Handle("bimjob_", '5'),
            attempt.Binding.AttemptHandle,
            NodeCapability.IFC_OPEN_SOURCE,
            attempt.Binding.LeaseEpoch,
            attempt.Binding.FencingTokenDigest,
            issuedAt,
            issuedAt.AddMinutes(10),
            new SourceDescriptor(
                Handle("bimsource_", '6'),
                Handle("bimproject_", '7'),
                Handle("bimmodel_", '8'),
                Handle("bimfile_", '9'),
                Handle("bimrevision_", 'a'),
                Digest('b'),
                SourceFormat.IFC,
                1_024,
                Digest('c'),
                "application/ifc"));
    }

    internal static AttemptExecutionDescriptor Execution() => new(
        1,
        BimProfile.BIM_VIEW,
        "IFC_OPEN_SOURCE",
        Digest('d'),
        new ArtifactPackagePlan(
            BimWorkerProtocolV1.ExactSourcePackageSchemaVersion,
            Enum.GetValues<BimArtifactPayloadSlot>(),
            Digest('e')));

    internal static HttpResponseMessage Json(
        HttpStatusCode status,
        string json)
    {
        return new HttpResponseMessage(status)
        {
            Content = new StringContent(
                json,
                Encoding.UTF8,
                "application/json"),
        };
    }

    internal static HttpClient Client(HttpMessageHandler handler) => new(handler)
    {
        BaseAddress = new Uri("https://datahub.internal/"),
    };
}

internal sealed class QueueHttpHandler(
    params Func<HttpRequestMessage, HttpResponseMessage>[] responses)
    : HttpMessageHandler
{
    private readonly Queue<Func<HttpRequestMessage, HttpResponseMessage>> queue =
        new(responses);

    internal List<HttpRequestMessage> Requests { get; } = [];

    internal List<string?> RequestBodies { get; } = [];

    protected override async Task<HttpResponseMessage> SendAsync(
        HttpRequestMessage request,
        CancellationToken cancellationToken)
    {
        Requests.Add(request);
        RequestBodies.Add(request.Content is null
            ? null
            : await request.Content.ReadAsStringAsync(cancellationToken));
        if (queue.Count == 0)
        {
            throw new InvalidOperationException("Unexpected HTTP request.");
        }

        return queue.Dequeue()(request);
    }
}
