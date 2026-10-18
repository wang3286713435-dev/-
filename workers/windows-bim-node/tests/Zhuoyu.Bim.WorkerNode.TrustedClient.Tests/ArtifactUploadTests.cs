using System.Net;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Xunit;
using Zhuoyu.Bim.WorkerNode.Protocol.V1;
using Zhuoyu.Bim.WorkerNode.Core;

namespace Zhuoyu.Bim.WorkerNode.TrustedClient.Tests;

public sealed class ArtifactUploadTests : IDisposable
{
    private readonly string root = Path.Combine(
        Path.GetTempPath(),
        "zhuoyu-upload-client-" + Guid.NewGuid().ToString("N"));

    [Fact]
    public async Task UploadsCanonicalEightPlusOnePackageAndFinalizesIt()
    {
        ArtifactUploadCommand command = CreateCommand();
        var handler = new CanonicalUploadHandler(command);
        using var client = new BimWorkerTrustedClient(
            TestProtocol.Client(handler),
            root);

        ArtifactUploadResult result = await client.UploadArtifactPackageAsync(
            command,
            CancellationToken.None);

        Assert.Equal(FinalizeState.UPLOAD_COMPLETE, result.State);
        Assert.Equal(9, handler.PartCalls);
        Assert.All(handler.PartLengths, length => Assert.InRange(
            length,
            1,
            64 * 1024 * 1024));
    }

    [Fact]
    public async Task BrandNewSessionUploadsMembersBeforeFinalization()
    {
        ArtifactUploadCommand command = CreateCommand();
        var handler = new CanonicalUploadHandler(command);
        using var client = new BimWorkerTrustedClient(
            TestProtocol.Client(handler),
            root);

        ArtifactUploadResult result = await client.UploadArtifactPackageAsync(
            command,
            CancellationToken.None);

        Assert.Equal(FinalizeState.UPLOAD_COMPLETE, result.State);
        Assert.Equal("PART", handler.TransferCalls.First());
        Assert.Equal("FINALIZE", handler.TransferCalls.Last());
    }

    [Fact]
    public async Task ReconcilesAnAlreadyCompleteSessionBeforeResendingMembers()
    {
        ArtifactUploadCommand command = CreateCommand();
        var handler = new CanonicalUploadHandler(
            command,
            existingSessionAlreadyComplete: true);
        using var client = new BimWorkerTrustedClient(
            TestProtocol.Client(handler),
            root);

        ArtifactUploadResult result = await client.UploadArtifactPackageAsync(
            command,
            CancellationToken.None);

        Assert.Equal(FinalizeState.UPLOAD_COMPLETE, result.State);
        Assert.Equal(1, handler.FinalizeCalls);
        Assert.Equal(0, handler.PartCalls);
    }

    [Fact]
    public async Task ReconcilesAReportedUnknownPublicationWithTheStableCommand()
    {
        ArtifactUploadCommand command = CreateCommand();
        var handler = new CanonicalUploadHandler(
            command,
            existingSessionAlreadyComplete: true,
            finalizeOutcomeUnknownResponses: 1);
        using var client = new BimWorkerTrustedClient(
            TestProtocol.Client(handler),
            root);

        ArtifactUploadResult result = await client.UploadArtifactPackageAsync(
            command,
            CancellationToken.None);

        Assert.Equal(FinalizeState.UPLOAD_COMPLETE, result.State);
        Assert.Equal(2, handler.FinalizeCalls);
        Assert.Equal(handler.FinalizeIdentities[0], handler.FinalizeIdentities[1]);
        Assert.NotEqual(handler.FinalizeRequestIds[0], handler.FinalizeRequestIds[1]);
        Assert.Equal(0, handler.PartCalls);
    }

    [Fact]
    public async Task LostCreateResponseRetriesWithStableCommandAndFreshRequest()
    {
        ArtifactUploadCommand command = CreateCommand();
        var handler = new CanonicalUploadHandler(
            command,
            loseFirstCreateResponse: true);
        using var client = new BimWorkerTrustedClient(
            TestProtocol.Client(handler),
            root);

        ArtifactUploadResult result = await client.UploadArtifactPackageAsync(
            command,
            CancellationToken.None);

        Assert.Equal(FinalizeState.UPLOAD_COMPLETE, result.State);
        Assert.Equal(2, handler.CreateCalls);
        Assert.Equal(2, handler.CreateRequestIds.Distinct().Count());
        Assert.All(handler.CreateCommandHandles, handle =>
            Assert.Equal(command.CommandHandle, handle));
    }

    [Fact]
    public async Task LostPartResponseRetriesSamePartWithFreshRequestId()
    {
        ArtifactUploadCommand command = CreateCommand();
        var handler = new CanonicalUploadHandler(
            command,
            loseFirstPartResponse: true);
        using var client = new BimWorkerTrustedClient(
            TestProtocol.Client(handler),
            root);

        ArtifactUploadResult result = await client.UploadArtifactPackageAsync(
            command,
            CancellationToken.None);

        Assert.Equal(FinalizeState.UPLOAD_COMPLETE, result.State);
        Assert.Equal(10, handler.PartCalls);
        Assert.Equal(handler.PartIdentities[0], handler.PartIdentities[1]);
        Assert.NotEqual(handler.PartRequestIds[0], handler.PartRequestIds[1]);
    }

    [Fact]
    public async Task LostFinalizeResponseRetriesStableCommandWithFreshRequestId()
    {
        ArtifactUploadCommand command = CreateCommand();
        var handler = new CanonicalUploadHandler(
            command,
            loseFirstFinalizeResponse: true);
        using var client = new BimWorkerTrustedClient(
            TestProtocol.Client(handler),
            root);

        ArtifactUploadResult result = await client.UploadArtifactPackageAsync(
            command,
            CancellationToken.None);

        Assert.Equal(FinalizeState.UPLOAD_COMPLETE, result.State);
        Assert.Equal(2, handler.FinalizeCalls);
        Assert.Equal(
            handler.FinalizeIdentities[0],
            handler.FinalizeIdentities[1]);
        Assert.NotEqual(
            handler.FinalizeRequestIds[0],
            handler.FinalizeRequestIds[1]);
    }

    [Theory]
    [InlineData("CREATE", "UPLOAD_CREATE_OUTCOME_UNKNOWN")]
    [InlineData("PART", "UPLOAD_PART_OUTCOME_UNKNOWN")]
    public async Task ExhaustedResponseLossReturnsOnlySafeOutcomeCode(
        string phase,
        string expectedCode)
    {
        ArtifactUploadCommand command = CreateCommand();
        var handler = new CanonicalUploadHandler(
            command,
            failEveryCreateResponse: phase == "CREATE",
            failEveryPartResponse: phase == "PART",
            failEveryFinalizeResponse: phase == "FINALIZE");
        using var client = new BimWorkerTrustedClient(
            TestProtocol.Client(handler),
            root);

        BimWorkerTrustedClientException error = await Assert.ThrowsAsync<
            BimWorkerTrustedClientException>(() =>
                client.UploadArtifactPackageAsync(
                    command,
                    CancellationToken.None));

        Assert.Equal(expectedCode, error.Code);
        Assert.DoesNotContain("private-network-detail", error.ToString());
    }

    [Fact]
    public async Task ExhaustedFinalizeReconciliationReturnsOutcomeUnknown()
    {
        ArtifactUploadCommand command = CreateCommand();
        var handler = new CanonicalUploadHandler(
            command,
            existingSessionAlreadyComplete: true,
            finalizeOutcomeUnknownResponses: 3);
        using var client = new BimWorkerTrustedClient(
            TestProtocol.Client(handler),
            root);

        ArtifactUploadResult result = await client.UploadArtifactPackageAsync(
            command,
            CancellationToken.None);

        Assert.Equal(FinalizeState.OUTCOME_UNKNOWN, result.State);
        Assert.Equal(command.CommandHandle, result.CommandHandle);
        Assert.Equal(command.InventoryDigest, result.InventoryDigest);
        Assert.Equal(3, handler.FinalizeCalls);
        Assert.Equal(0, handler.PartCalls);
    }

    [Fact]
    public async Task RejectsArtifactFileThatIsAWorkspaceEscapingLink()
    {
        ArtifactUploadCommand command = CreateCommand();
        ArtifactUploadFile first = command.Files[0];
        string link = Path.Combine(root, first.RelativePath);
        string outside = Path.Combine(
            Path.GetTempPath(),
            "zhuoyu-upload-outside-" + Guid.NewGuid().ToString("N"));
        File.WriteAllBytes(
            outside,
            Encoding.UTF8.GetBytes("payload-" + UploadSlot.FRAGMENTS_MODEL));
        File.Delete(link);
        File.CreateSymbolicLink(link, outside);
        var handler = new CanonicalUploadHandler(command);
        using var client = new BimWorkerTrustedClient(
            TestProtocol.Client(handler),
            root);

        try
        {
            await Assert.ThrowsAsync<ArgumentException>(() =>
                client.UploadArtifactPackageAsync(
                    command,
                    CancellationToken.None));
            Assert.Equal(0, handler.CreateCalls);
        }
        finally
        {
            File.Delete(outside);
        }
    }

    [Fact]
    public async Task RefusesFinalizeWhenValidatedArtifactChangesBeforeUpload()
    {
        ArtifactUploadCommand command = CreateCommand();
        ArtifactUploadFile first = command.Files[0];
        string path = Path.Combine(root, first.RelativePath);
        var handler = new CanonicalUploadHandler(
            command,
            afterCreate: () =>
            {
                int length = checked((int)new FileInfo(path).Length);
                File.WriteAllBytes(path, Enumerable.Repeat((byte)'X', length).ToArray());
            });
        using var client = new BimWorkerTrustedClient(
            TestProtocol.Client(handler),
            root);

        BimWorkerTrustedClientException error = await Assert.ThrowsAsync<
            BimWorkerTrustedClientException>(() =>
                client.UploadArtifactPackageAsync(
                    command,
                    CancellationToken.None));

        Assert.Equal("ARTIFACT_DIGEST_MISMATCH", error.Code);
        Assert.Equal(0, handler.FinalizeCalls);
    }

    public void Dispose()
    {
        if (Directory.Exists(root)) Directory.Delete(root, recursive: true);
    }

    private ArtifactUploadCommand CreateCommand()
    {
        Directory.CreateDirectory(root);
        var members = new List<UploadMember>();
        var files = new List<ArtifactUploadFile>();
        int index = 0;
        foreach (UploadSlot slot in Enum.GetValues<UploadSlot>())
        {
            byte[] content = Encoding.UTF8.GetBytes("payload-" + slot);
            string name = index.ToString("00") + ".bin";
            File.WriteAllBytes(Path.Combine(root, name), content);
            string digest = Convert.ToHexString(
                SHA256.HashData(content)).ToLowerInvariant();
            string mimeType = slot switch
            {
                UploadSlot.FRAGMENTS_MODEL => "application/octet-stream",
                UploadSlot.THUMBNAIL_IMAGE or UploadSlot.PREVIEW_IMAGE =>
                    "image/png",
                _ => "application/json",
            };
            members.Add(new UploadMember(slot, content.Length, digest, mimeType));
            files.Add(new ArtifactUploadFile(slot, name));
            index++;
        }

        return new ArtifactUploadCommand(
            TestProtocol.Attempt(),
            TestProtocol.Handle("bimcmd_", 'a'),
            TestProtocol.Digest('b'),
            members,
            files);
    }

    private sealed class CanonicalUploadHandler(
        ArtifactUploadCommand command,
        bool loseFirstCreateResponse = false,
        bool loseFirstPartResponse = false,
        bool loseFirstFinalizeResponse = false,
        bool failEveryCreateResponse = false,
        bool failEveryPartResponse = false,
        bool failEveryFinalizeResponse = false,
        bool existingSessionAlreadyComplete = false,
        int finalizeOutcomeUnknownResponses = 0,
        Action? afterCreate = null)
        : HttpMessageHandler
    {
        private readonly Dictionary<UploadSlot, string> targets =
            Enum.GetValues<UploadSlot>()
                .Select((slot, index) => new
                {
                    slot,
                    handle = TestProtocol.Handle(
                        "bimuploadobject_",
                        "cdef01234"[index]),
                })
                .ToDictionary(value => value.slot, value => value.handle);

        internal int PartCalls { get; private set; }

        internal int CreateCalls { get; private set; }

        internal List<string> CreateRequestIds { get; } = [];

        internal List<string> CreateCommandHandles { get; } = [];

        internal List<int> PartLengths { get; } = [];

        internal List<string> PartRequestIds { get; } = [];

        internal List<string> PartIdentities { get; } = [];

        internal int FinalizeCalls { get; private set; }

        internal List<string> FinalizeRequestIds { get; } = [];

        internal List<string> FinalizeIdentities { get; } = [];

        internal List<string> TransferCalls { get; } = [];

        protected override HttpResponseMessage Send(
            HttpRequestMessage request,
            CancellationToken cancellationToken)
        {
            string path = request.RequestUri!.AbsolutePath;
            if (path.EndsWith("/artifact-uploads", StringComparison.Ordinal))
            {
                string body = request.Content!.ReadAsStringAsync()
                    .GetAwaiter().GetResult();
                using JsonDocument document = JsonDocument.Parse(body);
                string requestId = document.RootElement.GetProperty("metadata")
                    .GetProperty("requestId").GetString()!;
                string commandHandle = document.RootElement
                    .GetProperty("commandHandle").GetString()!;
                CreateCalls++;
                CreateRequestIds.Add(requestId);
                CreateCommandHandles.Add(commandHandle);
                if ((loseFirstCreateResponse && CreateCalls == 1)
                    || failEveryCreateResponse)
                {
                    throw new HttpRequestException(
                        "private-network-detail");
                }
                afterCreate?.Invoke();
                string targetJson = string.Join(",", targets.Select(pair =>
                    "{\"slot\":\"" + pair.Key + "\",\"objectHandle\":\""
                    + pair.Value + "\"}"));
                return TestProtocol.Json(HttpStatusCode.OK, $$"""
                    {
                      "metadata":{{MetadataJson(requestId)}},
                      "binding":{{BindingJson()}},
                      "batchHandle":"{{TestProtocol.Handle("bimbatch_", '5')}}",
                      "sessionHandle":"{{TestProtocol.Handle("bimupload_", '6')}}",
                      "uploadCredential":"{{TestProtocol.Handle("bimuploadcred_", '7')}}",
                      "partSizeBytes":5242880,
                      "targets":[{{targetJson}}],
                      "requiresUpload":{{(!existingSessionAlreadyComplete).ToString().ToLowerInvariant()}},
                      "expiresAt":"2026-08-08T01:00:00Z"
                    }
                    """);
            }
            if (path.EndsWith("/parts", StringComparison.Ordinal))
            {
                TransferCalls.Add("PART");
                MultipartFormDataContent multipart = Assert.IsType<
                    MultipartFormDataContent>(request.Content);
                HttpContent metadata = multipart.Single(content =>
                    content.Headers.ContentDisposition?.Name == "metadata");
                HttpContent binary = multipart.Single(content =>
                    content.Headers.ContentDisposition?.Name == "content");
                using JsonDocument document = JsonDocument.Parse(
                    metadata.ReadAsStringAsync().GetAwaiter().GetResult());
                JsonElement root = document.RootElement;
                string requestId = root.GetProperty("metadata")
                    .GetProperty("requestId").GetString()!;
                UploadSlot slot = Enum.Parse<UploadSlot>(
                    root.GetProperty("slot").GetString()!,
                    ignoreCase: false);
                int partNumber = root.GetProperty("partNumber").GetInt32();
                long nextOffset = root.GetProperty("offset").GetInt64()
                    + root.GetProperty("length").GetInt32();
                byte[] bytes = binary.ReadAsByteArrayAsync()
                    .GetAwaiter().GetResult();
                PartLengths.Add(bytes.Length);
                PartCalls++;
                PartRequestIds.Add(requestId);
                PartIdentities.Add(string.Join('|',
                    root.GetProperty("sessionHandle").GetString(),
                    root.GetProperty("slot").GetString(),
                    root.GetProperty("objectHandle").GetString(),
                    root.GetProperty("partNumber").GetInt32(),
                    root.GetProperty("offset").GetInt64(),
                    root.GetProperty("length").GetInt32(),
                    root.GetProperty("contentSha256").GetString(),
                    root.GetProperty("finalPart").GetBoolean()));
                if ((loseFirstPartResponse && PartCalls == 1)
                    || failEveryPartResponse)
                {
                    throw new HttpRequestException(
                        "private-network-detail");
                }
                return TestProtocol.Json(HttpStatusCode.OK, $$"""
                    {
                      "metadata":{{MetadataJson(requestId)}},
                      "binding":{{BindingJson()}},
                      "sessionHandle":"{{TestProtocol.Handle("bimupload_", '6')}}",
                      "slot":"{{slot}}",
                      "objectHandle":"{{targets[slot]}}",
                      "partNumber":{{partNumber}},
                      "partReceiptHandle":"{{TestProtocol.Handle("bimpart_", '8')}}",
                      "nextOffset":{{nextOffset}},
                      "serverTime":"2026-08-08T00:00:01Z"
                    }
                    """);
            }
            if (path.EndsWith(":finalize", StringComparison.Ordinal))
            {
                TransferCalls.Add("FINALIZE");
                string body = request.Content!.ReadAsStringAsync()
                    .GetAwaiter().GetResult();
                using JsonDocument document = JsonDocument.Parse(body);
                JsonElement root = document.RootElement;
                string requestId = root.GetProperty("metadata")
                    .GetProperty("requestId").GetString()!;
                FinalizeCalls++;
                FinalizeRequestIds.Add(requestId);
                FinalizeIdentities.Add(string.Join('|',
                    root.GetProperty("sessionHandle").GetString(),
                    root.GetProperty("batchHandle").GetString(),
                    root.GetProperty("commandHandle").GetString(),
                    root.GetProperty("inventoryDigest").GetString()));
                if (!existingSessionAlreadyComplete && PartCalls == 0)
                {
                    return Error(
                        HttpStatusCode.Conflict,
                        requestId,
                        "UPLOAD_INCOMPLETE",
                        retryable: false);
                }
                if (FinalizeCalls <= finalizeOutcomeUnknownResponses)
                {
                    return Error(
                        HttpStatusCode.ServiceUnavailable,
                        requestId,
                        "PUBLICATION_OUTCOME_UNKNOWN",
                        retryable: true);
                }
                if ((loseFirstFinalizeResponse && FinalizeCalls == 1)
                    || failEveryFinalizeResponse)
                {
                    throw new HttpRequestException(
                        "private-network-detail");
                }
                return TestProtocol.Json(HttpStatusCode.OK, $$"""
                    {
                      "metadata":{{MetadataJson(requestId)}},
                      "binding":{{BindingJson()}},
                      "batchHandle":"{{TestProtocol.Handle("bimbatch_", '5')}}",
                      "commandHandle":"{{command.CommandHandle}}",
                      "state":"UPLOAD_COMPLETE",
                      "inventoryDigest":"{{command.InventoryDigest}}",
                      "idempotentReplay":false,
                      "serverTime":"2026-08-08T00:00:02Z"
                    }
                    """);
            }

            throw new InvalidOperationException("Unexpected route.");
        }

        private static HttpResponseMessage Error(
            HttpStatusCode status,
            string requestId,
            string code,
            bool retryable) => TestProtocol.Json(status, $$"""
            {
              "metadata":{{MetadataJson(requestId)}},
              "rawCode":"{{code}}",
              "message":"safe failure",
              "retryable":{{retryable.ToString().ToLowerInvariant()}},
              "retryAfterSeconds":null,
              "traceId":"{{new string('a', 32)}}",
              "requiredAction":"RESTART_TRANSFER",
              "serverTime":"2026-08-08T00:00:02Z"
            }
            """);

        protected override Task<HttpResponseMessage> SendAsync(
            HttpRequestMessage request,
            CancellationToken cancellationToken) =>
            Task.FromResult(Send(request, cancellationToken));

        private string BindingJson() => $$"""
            {
              "nodeId":"{{command.Attempt.Binding.NodeId}}",
              "attemptHandle":"{{command.Attempt.Binding.AttemptHandle}}",
              "leaseEpoch":{{command.Attempt.Binding.LeaseEpoch}},
              "fencingTokenDigest":"{{command.Attempt.Binding.FencingTokenDigest}}"
            }
            """;

        private static string MetadataJson(string requestId) => $$"""
            {
              "contractVersion":"bim-worker-control/1",
              "requestId":"{{requestId}}",
              "sentAt":"2026-08-08T00:00:00Z"
            }
            """;

        private static string MetadataRequestId(HttpContent content)
        {
            using JsonDocument document = JsonDocument.Parse(
                content.ReadAsStringAsync().GetAwaiter().GetResult());
            return document.RootElement.GetProperty("metadata")
                .GetProperty("requestId").GetString()!;
        }
    }
}
