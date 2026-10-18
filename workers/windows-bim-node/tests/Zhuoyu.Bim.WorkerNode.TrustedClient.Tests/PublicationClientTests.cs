using System.Net;
using System.Text.Json;
using Xunit;
using Zhuoyu.Bim.WorkerNode.Protocol.V1;
using Zhuoyu.Bim.WorkerNode.Core;
using WireCleanupAuthorization =
    Zhuoyu.Bim.WorkerNode.Protocol.V1.CleanupAuthorization;

namespace Zhuoyu.Bim.WorkerNode.TrustedClient.Tests;

public sealed class PublicationClientTests : IDisposable
{
    private readonly string root = Path.Combine(
        Path.GetTempPath(),
        "zhuoyu-publication-client-" + Guid.NewGuid().ToString("N"));

    [Fact]
    public async Task PollsReadyPublicationThenAcknowledgesExactCleanup()
    {
        Directory.CreateDirectory(root);
        WorkerAttemptContext attempt = TestProtocol.Attempt();
        string command = TestProtocol.Handle("bimcmd_", 'a');
        var handler = new PublicationHandler(attempt, command);
        using var client = new BimWorkerTrustedClient(
            TestProtocol.Client(handler),
            root);

        PublicationStatusResponse status = await client.GetPublicationStatusAsync(
            attempt,
            command,
            CancellationToken.None);
        WireCleanupAuthorization directlyAuthorized =
            await client.GetCleanupAuthorizationAsync(
                attempt,
                CancellationToken.None);
        WireCleanupAuthorization authorization =
            Assert.IsType<WireCleanupAuthorization>(
                status.CleanupAuthorization);
        CleanupAcknowledgementRequest acknowledgement =
            handler.CreateAcknowledgement(authorization);
        CleanupAcknowledgementResponse response =
            await client.AcknowledgeCleanupAsync(
                acknowledgement,
                CancellationToken.None);

        Assert.Equal(PublicationState.READY_PUBLISHED, status.State);
        Assert.Equal(authorization, directlyAuthorized);
        Assert.Equal(1, handler.PublicationStatusCalls);
        Assert.Equal(1, handler.CleanupAuthorizationCalls);
        Assert.Equal(authorization.AuthorizationHandle, response.AuthorizationHandle);
        Assert.Equal(2, handler.AcknowledgementCalls);
        Assert.Single(handler.AcknowledgementRequestIds.Distinct());
    }

    [Fact]
    public async Task ExhaustedCleanupResponseLossReturnsOnlySafeOutcomeCode()
    {
        Directory.CreateDirectory(root);
        WorkerAttemptContext attempt = TestProtocol.Attempt();
        string command = TestProtocol.Handle("bimcmd_", 'a');
        var handler = new PublicationHandler(
            attempt,
            command,
            failEveryAcknowledgement: true);
        using var client = new BimWorkerTrustedClient(
            TestProtocol.Client(handler),
            root);
        PublicationStatusResponse status = await client.GetPublicationStatusAsync(
            attempt,
            command,
            CancellationToken.None);
        CleanupAcknowledgementRequest acknowledgement =
            handler.CreateAcknowledgement(
                Assert.IsType<WireCleanupAuthorization>(
                    status.CleanupAuthorization));

        BimWorkerTrustedClientException error = await Assert.ThrowsAsync<
            BimWorkerTrustedClientException>(() =>
                client.AcknowledgeCleanupAsync(
                    acknowledgement,
                    CancellationToken.None));

        Assert.Equal("CLEANUP_ACK_OUTCOME_UNKNOWN", error.Code);
        Assert.DoesNotContain("private-network-detail", error.ToString());
        Assert.Equal(3, handler.AcknowledgementCalls);
    }

    public void Dispose()
    {
        if (Directory.Exists(root)) Directory.Delete(root, recursive: true);
    }

    private sealed class PublicationHandler(
        WorkerAttemptContext attempt,
        string commandHandle,
        bool failEveryAcknowledgement = false) : HttpMessageHandler
    {
        private readonly string publication =
            TestProtocol.Handle("bimpublication_", 'b');
        private readonly string batch = TestProtocol.Handle("bimbatch_", 'c');
        private readonly string artifactDigest = TestProtocol.Digest('d');
        private readonly string authorization =
            TestProtocol.Handle("bimcleanupauth_", 'e');
        private readonly string cleanupCredential =
            TestProtocol.Handle("bimcleanup_", 'f');

        internal int AcknowledgementCalls { get; private set; }

        internal int PublicationStatusCalls { get; private set; }

        internal int CleanupAuthorizationCalls { get; private set; }

        internal List<string> AcknowledgementRequestIds { get; } = [];

        internal CleanupAcknowledgementRequest CreateAcknowledgement(
            WireCleanupAuthorization cleanup) => new(
                new Metadata(
                    BimWorkerProtocolV1.Version,
                    TestProtocol.Handle("bimrequest_", '0'),
                    DateTimeOffset.Parse("2026-08-08T00:02:00Z")),
                attempt.Binding,
                cleanup.AuthorizationHandle,
                cleanup.CleanupCredential,
                cleanup.PublicationHandle,
                cleanup.BatchHandle,
                cleanup.ArtifactSetDigest,
                CleanupResult.DELETED,
                null,
                null,
                TestProtocol.Digest('1'),
                DateTimeOffset.Parse("2026-08-08T00:02:00Z"));

        protected override async Task<HttpResponseMessage> SendAsync(
            HttpRequestMessage request,
            CancellationToken cancellationToken)
        {
            string path = request.RequestUri!.AbsolutePath;
            if (path.EndsWith("/publications/" + commandHandle,
                    StringComparison.Ordinal))
            {
                Assert.Equal(HttpMethod.Post, request.Method);
                string requestId = await RequirePublicationStatusRequestAsync(
                    request,
                    cancellationToken);
                PublicationStatusCalls++;
                return TestProtocol.Json(HttpStatusCode.OK, $$"""
                    {
                      "metadata":{{MetadataJson(requestId)}},
                      "binding":{{BindingJson()}},
                      "state":"READY_PUBLISHED",
                      "publicationHandle":"{{publication}}",
                      "batchHandle":"{{batch}}",
                      "artifactSetDigest":"{{artifactDigest}}",
                      "problem":null,
                      "cleanupAuthorization":{
                        "authorizationHandle":"{{authorization}}",
                        "cleanupCredential":"{{cleanupCredential}}",
                        "binding":{{BindingJson()}},
                        "publicationHandle":"{{publication}}",
                        "batchHandle":"{{batch}}",
                        "artifactSetDigest":"{{artifactDigest}}",
                        "issuedAt":"2026-08-08T00:01:00Z",
                        "expiresAt":"2026-08-08T00:10:00Z"
                      },
                      "serverTime":"2026-08-08T00:01:01Z"
                    }
                    """);
            }
            if (path.EndsWith(
                "/cleanup-authorization",
                StringComparison.Ordinal))
            {
                Assert.Equal(HttpMethod.Post, request.Method);
                _ = await RequirePublicationStatusRequestAsync(
                    request,
                    cancellationToken);
                CleanupAuthorizationCalls++;
                return TestProtocol.Json(HttpStatusCode.OK, $$"""
                    {
                      "authorizationHandle":"{{authorization}}",
                      "cleanupCredential":"{{cleanupCredential}}",
                      "binding":{{BindingJson()}},
                      "publicationHandle":"{{publication}}",
                      "batchHandle":"{{batch}}",
                      "artifactSetDigest":"{{artifactDigest}}",
                      "issuedAt":"2026-08-08T00:01:00Z",
                      "expiresAt":"2026-08-08T00:10:00Z"
                    }
                    """);
            }
            if (request.Method == HttpMethod.Post
                && path.EndsWith("/cleanup-acknowledgements",
                    StringComparison.Ordinal))
            {
                string json = await request.Content!.ReadAsStringAsync(
                    cancellationToken);
                using JsonDocument document = JsonDocument.Parse(json);
                string requestId = document.RootElement.GetProperty("metadata")
                    .GetProperty("requestId").GetString()!;
                AcknowledgementCalls++;
                AcknowledgementRequestIds.Add(requestId);
                if (AcknowledgementCalls == 1 || failEveryAcknowledgement)
                {
                    throw new HttpRequestException("private-network-detail");
                }
                return TestProtocol.Json(HttpStatusCode.OK, $$"""
                    {
                      "metadata":{{MetadataJson(requestId)}},
                      "authorizationHandle":"{{authorization}}",
                      "receiptHandle":"{{TestProtocol.Handle("bimcleanupack_", '3')}}",
                      "result":"DELETED",
                      "serverTime":"2026-08-08T00:02:01Z"
                    }
                    """);
            }

            throw new InvalidOperationException("Unexpected publication route.");
        }

        private async Task<string> RequirePublicationStatusRequestAsync(
            HttpRequestMessage request,
            CancellationToken cancellationToken)
        {
            Assert.NotNull(request.Content);
            string json = await request.Content.ReadAsStringAsync(
                cancellationToken);
            using JsonDocument document = JsonDocument.Parse(json);
            JsonElement root = document.RootElement;
            Assert.Equal(
                attempt.Binding.NodeId,
                root.GetProperty("binding").GetProperty("nodeId").GetString());
            Assert.Equal(
                attempt.Binding.AttemptHandle,
                root.GetProperty("binding").GetProperty("attemptHandle")
                    .GetString());
            string requestId = Assert.IsType<string>(
                root.GetProperty("metadata").GetProperty("requestId")
                    .GetString());
            Assert.StartsWith(
                "bimrequest_",
                requestId,
                StringComparison.Ordinal);
            Assert.Equal(2, root.EnumerateObject().Count());
            return requestId;
        }

        private string BindingJson() => $$"""
            {
              "nodeId":"{{attempt.Binding.NodeId}}",
              "attemptHandle":"{{attempt.Binding.AttemptHandle}}",
              "leaseEpoch":{{attempt.Binding.LeaseEpoch}},
              "fencingTokenDigest":"{{attempt.Binding.FencingTokenDigest}}"
            }
            """;

        private static string MetadataJson(string requestId) => $$"""
            {
              "contractVersion":"bim-worker-control/1",
              "requestId":"{{requestId}}",
              "sentAt":"2026-08-08T00:00:00Z"
            }
            """;
    }
}
