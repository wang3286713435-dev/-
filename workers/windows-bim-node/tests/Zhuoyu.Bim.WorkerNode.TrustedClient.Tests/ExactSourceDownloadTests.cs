using System.Net;
using System.Net.Http.Headers;
using System.Security.Cryptography;
using System.Text;
using Xunit;
using Zhuoyu.Bim.WorkerNode.Protocol.V1;
using Zhuoyu.Bim.WorkerNode.Core;

namespace Zhuoyu.Bim.WorkerNode.TrustedClient.Tests;

public sealed class ExactSourceDownloadTests : IDisposable
{
    private readonly string root = Path.Combine(
        Path.GetTempPath(),
        "zhuoyu-trusted-client-" + Guid.NewGuid().ToString("N"));

    [Fact]
    public async Task DownloadsOneExactIfcRangeAndAtomicallyPublishesTheFile()
    {
        Directory.CreateDirectory(root);
        byte[] source = Encoding.ASCII.GetBytes(
            "ISO-10303-21;\nHEADER;\nENDSEC;\nDATA;\nENDSEC;\nEND-ISO-10303-21;");
        string digest = Convert.ToHexString(
            SHA256.HashData(source)).ToLowerInvariant();
        WorkerAttemptContext attempt = TestProtocol.Attempt();
        var handler = new QueueHttpHandler(
            _ => TestProtocol.Json(HttpStatusCode.OK, TicketJson(attempt)),
            _ => TestProtocol.Json(
                HttpStatusCode.OK,
                SessionJson(attempt, source.Length, digest)),
            _ => RangeResponse(source, digest));
        using var client = new BimWorkerTrustedClient(
            TestProtocol.Client(handler),
            root);

        ExactSourceDownloadResult result = await client.DownloadExactSourceAsync(
            new ExactSourceDownloadCommand(
                attempt,
                Source(source.Length, digest),
                "attempt/source/model.ifc"),
            CancellationToken.None);

        Assert.Equal(source, await File.ReadAllBytesAsync(result.FullPath));
        Assert.Equal(digest, result.ContentSha256);
        Assert.False(File.Exists(result.FullPath + ".part"));
    }

    [Fact]
    public async Task ReusesAnExactPreviouslyPublishedSourceAfterRestart()
    {
        byte[] source = IfcSource();
        string digest = Sha256(source);
        string destination = Path.Combine(
            root,
            "attempt/source/model.ifc");
        Directory.CreateDirectory(Path.GetDirectoryName(destination)!);
        await File.WriteAllBytesAsync(destination, source);
        using var client = new BimWorkerTrustedClient(
            TestProtocol.Client(new QueueHttpHandler()),
            root);

        ExactSourceDownloadResult result = await client.DownloadExactSourceAsync(
            Command(TestProtocol.Attempt(), source.Length, digest),
            CancellationToken.None);

        Assert.Equal(Path.GetFullPath(destination), result.FullPath);
        Assert.Equal(source.Length, result.SizeBytes);
        Assert.Equal(digest, result.ContentSha256);
        Assert.Equal(SourceFormat.IFC, result.SourceFormat);
        Assert.False(File.Exists(destination + ".part"));
    }

    [Fact]
    public async Task RejectsDestinationThroughWorkspaceSymbolicLink()
    {
        Directory.CreateDirectory(root);
        string outside = Path.Combine(
            Path.GetTempPath(),
            "zhuoyu-trusted-client-outside-" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(outside);
        Directory.CreateSymbolicLink(Path.Combine(root, "escaped"), outside);
        using var client = new BimWorkerTrustedClient(
            TestProtocol.Client(new QueueHttpHandler()),
            root);

        await Assert.ThrowsAsync<ArgumentException>(() =>
            client.DownloadExactSourceAsync(
                new ExactSourceDownloadCommand(
                    TestProtocol.Attempt(),
                    Source(1, TestProtocol.Digest('d')),
                    "escaped/model.ifc"),
                CancellationToken.None));

        Assert.False(File.Exists(Path.Combine(outside, "model.ifc")));
        Directory.Delete(outside, recursive: true);
    }

    [Fact]
    public async Task RejectsTruncatedRangeAndDeletesPartialFile()
    {
        byte[] source = IfcSource();
        string digest = Sha256(source);
        WorkerAttemptContext attempt = TestProtocol.Attempt();
        using var client = ClientFor(
            attempt,
            source.Length,
            digest,
            RangeResponse(
                source[..^1],
                digest,
                declaredLength: source.Length,
                totalLength: source.Length));

        BimWorkerTrustedClientException error =
            await Assert.ThrowsAsync<BimWorkerTrustedClientException>(() =>
                client.DownloadExactSourceAsync(
                    Command(attempt, source.Length, digest),
                    CancellationToken.None));

        Assert.Equal("SOURCE_RANGE_TRUNCATED", error.Code);
        Assert.False(File.Exists(Path.Combine(root, "attempt/source/model.ifc.part")));
    }

    [Fact]
    public async Task RejectsBytesBeyondDeclaredRange()
    {
        byte[] source = IfcSource();
        string digest = Sha256(source);
        WorkerAttemptContext attempt = TestProtocol.Attempt();
        byte[] extra = [.. source, 0x21];
        using var client = ClientFor(
            attempt,
            source.Length,
            digest,
            RangeResponse(
                extra,
                digest,
                declaredLength: source.Length,
                totalLength: source.Length));

        BimWorkerTrustedClientException error =
            await Assert.ThrowsAsync<BimWorkerTrustedClientException>(() =>
                client.DownloadExactSourceAsync(
                    Command(attempt, source.Length, digest),
                    CancellationToken.None));

        Assert.Equal("SOURCE_RANGE_EXCEEDED", error.Code);
    }

    [Fact]
    public async Task RejectsWrongContentRangeIdentity()
    {
        byte[] source = IfcSource();
        string digest = Sha256(source);
        WorkerAttemptContext attempt = TestProtocol.Attempt();
        using var client = ClientFor(
            attempt,
            source.Length,
            digest,
            RangeResponse(
                source,
                digest,
                declaredLength: source.Length,
                totalLength: source.Length,
                rangeStart: 1));

        BimWorkerTrustedClientException error =
            await Assert.ThrowsAsync<BimWorkerTrustedClientException>(() =>
                client.DownloadExactSourceAsync(
                    Command(attempt, source.Length, digest),
                    CancellationToken.None));

        Assert.Equal("SOURCE_RANGE_IDENTITY_MISMATCH", error.Code);
    }

    [Fact]
    public async Task RejectsTicketForAnotherClaimedSourceBeforeReadingBytes()
    {
        byte[] source = IfcSource();
        string digest = Sha256(source);
        WorkerAttemptContext attempt = TestProtocol.Attempt();
        string wrongTicket = TicketJson(attempt).Replace(
            TestProtocol.Handle("bimsource_", '7'),
            TestProtocol.Handle("bimsource_", 'f'),
            StringComparison.Ordinal);
        using var client = new BimWorkerTrustedClient(
            TestProtocol.Client(new QueueHttpHandler(
                _ => TestProtocol.Json(HttpStatusCode.OK, wrongTicket))),
            root);

        BimWorkerTrustedClientException error =
            await Assert.ThrowsAsync<BimWorkerTrustedClientException>(() =>
                client.DownloadExactSourceAsync(
                    Command(attempt, source.Length, digest),
                    CancellationToken.None));

        Assert.Equal("SOURCE_TICKET_IDENTITY_MISMATCH", error.Code);
    }

    [Fact]
    public async Task RejectsSessionWhoseSizeDiffersFromClaimedSource()
    {
        byte[] source = IfcSource();
        string digest = Sha256(source);
        WorkerAttemptContext attempt = TestProtocol.Attempt();
        using var client = new BimWorkerTrustedClient(
            TestProtocol.Client(new QueueHttpHandler(
                _ => TestProtocol.Json(HttpStatusCode.OK, TicketJson(attempt)),
                _ => TestProtocol.Json(
                    HttpStatusCode.OK,
                    SessionJson(attempt, source.Length + 1, digest)))),
            root);

        BimWorkerTrustedClientException error =
            await Assert.ThrowsAsync<BimWorkerTrustedClientException>(() =>
                client.DownloadExactSourceAsync(
                    Command(attempt, source.Length, digest),
                    CancellationToken.None));

        Assert.Equal("SOURCE_SESSION_INVALID", error.Code);
    }

    [Fact]
    public async Task RejectsWholeFileDigestMismatch()
    {
        byte[] expected = IfcSource();
        string digest = Sha256(expected);
        byte[] corrupted = expected.ToArray();
        corrupted[^2] ^= 0x01;
        WorkerAttemptContext attempt = TestProtocol.Attempt();
        using var client = ClientFor(
            attempt,
            expected.Length,
            digest,
            RangeResponse(corrupted, digest));

        BimWorkerTrustedClientException error =
            await Assert.ThrowsAsync<BimWorkerTrustedClientException>(() =>
                client.DownloadExactSourceAsync(
                    Command(attempt, expected.Length, digest),
                    CancellationToken.None));

        Assert.Equal("SOURCE_DIGEST_MISMATCH", error.Code);
    }

    [Fact]
    public async Task CancellationStopsDownloadAndRemovesUntrustedPartial()
    {
        byte[] source = IfcSource();
        string digest = Sha256(source);
        WorkerAttemptContext attempt = TestProtocol.Attempt();
        var response = new HttpResponseMessage(HttpStatusCode.PartialContent)
        {
            Content = new StreamContent(new BlockingAfterPrefixStream(source)),
        };
        response.Content.Headers.ContentLength = source.Length;
        response.Content.Headers.ContentRange = new ContentRangeHeaderValue(
            0,
            source.Length - 1,
            source.Length);
        response.Headers.TryAddWithoutValidation("X-Bim-Source-Format", "IFC");
        response.Headers.TryAddWithoutValidation("X-Bim-Source-Sha256", digest);
        using var client = ClientFor(attempt, source.Length, digest, response);
        using var cancellation = new CancellationTokenSource(
            TimeSpan.FromMilliseconds(100));

        await Assert.ThrowsAnyAsync<OperationCanceledException>(() =>
            client.DownloadExactSourceAsync(
                Command(attempt, source.Length, digest),
                cancellation.Token));

        Assert.False(File.Exists(Path.Combine(root, "attempt/source/model.ifc")));
        Assert.False(File.Exists(Path.Combine(root, "attempt/source/model.ifc.part")));
    }

    public void Dispose()
    {
        if (Directory.Exists(root)) Directory.Delete(root, recursive: true);
    }

    private static string TicketJson(WorkerAttemptContext attempt) => $$"""
        {
          "ticketCredential":"{{TestProtocol.Handle("bimexport_", '5')}}",
          "issuerInstanceHandle":"{{TestProtocol.Handle("biminstance_", '6')}}",
          "nodeId":"{{attempt.Binding.NodeId}}",
          "attemptHandle":"{{attempt.Binding.AttemptHandle}}",
          "action":"MODEL_SOURCE_READ",
          "sourceHandle":"{{TestProtocol.Handle("bimsource_", '7')}}",
          "sourceBindingDigest":"{{TestProtocol.Digest('8')}}",
          "maxBytes":999999,
          "leaseEpoch":{{attempt.Binding.LeaseEpoch}},
          "fencingTokenDigest":"{{attempt.Binding.FencingTokenDigest}}",
          "issuedAt":"2026-08-08T00:00:00Z",
          "expiresAt":"2026-08-08T00:10:00Z"
        }
        """;

    private static string SessionJson(
        WorkerAttemptContext attempt,
        int size,
        string digest) => $$"""
        {
          "sessionCredential":"{{TestProtocol.Handle("bimsession_", '9')}}",
          "issuerInstanceHandle":"{{TestProtocol.Handle("biminstance_", '6')}}",
          "nodeId":"{{attempt.Binding.NodeId}}",
          "attemptHandle":"{{attempt.Binding.AttemptHandle}}",
          "sourceHandle":"{{TestProtocol.Handle("bimsource_", '7')}}",
          "leaseEpoch":{{attempt.Binding.LeaseEpoch}},
          "fencingTokenDigest":"{{attempt.Binding.FencingTokenDigest}}",
          "sourceBindingDigest":"{{TestProtocol.Digest('8')}}",
          "sourceSizeBytes":{{size}},
          "sourceSha256":"{{digest}}",
          "maxRangeBytes":67108864,
          "nextOffset":0,
          "issuedAt":"2026-08-08T00:00:00Z",
          "expiresAt":"2026-08-08T00:10:00Z"
        }
        """;

    private static HttpResponseMessage RangeResponse(
        byte[] source,
        string digest,
        int? declaredLength = null,
        int? totalLength = null,
        long rangeStart = 0)
    {
        int declared = declaredLength ?? source.Length;
        int total = totalLength ?? declared;
        var response = new HttpResponseMessage(HttpStatusCode.PartialContent)
        {
            Content = new ByteArrayContent(source),
        };
        response.Content.Headers.ContentLength = declared;
        response.Content.Headers.ContentRange = new ContentRangeHeaderValue(
            rangeStart,
            rangeStart + declared - 1,
            total);
        response.Headers.TryAddWithoutValidation("X-Bim-Source-Format", "IFC");
        response.Headers.TryAddWithoutValidation("X-Bim-Source-Sha256", digest);
        return response;
    }

    private BimWorkerTrustedClient ClientFor(
        WorkerAttemptContext attempt,
        int sourceLength,
        string digest,
        HttpResponseMessage range)
    {
        Directory.CreateDirectory(root);
        return new BimWorkerTrustedClient(
            TestProtocol.Client(new QueueHttpHandler(
                _ => TestProtocol.Json(HttpStatusCode.OK, TicketJson(attempt)),
                _ => TestProtocol.Json(
                    HttpStatusCode.OK,
                    SessionJson(attempt, sourceLength, digest)),
                _ => range)),
            root);
    }

    private static ExactSourceDownloadCommand Command(
        WorkerAttemptContext attempt,
        long sizeBytes,
        string sha256) => new(
            attempt,
            Source(sizeBytes, sha256),
            "attempt/source/model.ifc");

    private static SourceDescriptor Source(long sizeBytes, string sha256) => new(
        TestProtocol.Handle("bimsource_", '7'),
        TestProtocol.Handle("bimproject_", '8'),
        TestProtocol.Handle("bimmodel_", '9'),
        TestProtocol.Handle("bimfile_", 'a'),
        TestProtocol.Handle("bimrevision_", 'b'),
        TestProtocol.Digest('8'),
        SourceFormat.IFC,
        sizeBytes,
        sha256,
        "application/ifc");

    private static byte[] IfcSource() => Encoding.ASCII.GetBytes(
        "ISO-10303-21;\nHEADER;\nENDSEC;\nDATA;\nENDSEC;\nEND-ISO-10303-21;");

    private static string Sha256(byte[] value) => Convert.ToHexString(
        SHA256.HashData(value)).ToLowerInvariant();

    private sealed class BlockingAfterPrefixStream(byte[] source) : Stream
    {
        private bool returnedPrefix;

        public override bool CanRead => true;
        public override bool CanSeek => false;
        public override bool CanWrite => false;
        public override long Length => source.Length;
        public override long Position
        {
            get => returnedPrefix ? 8 : 0;
            set => throw new NotSupportedException();
        }

        public override async ValueTask<int> ReadAsync(
            Memory<byte> buffer,
            CancellationToken cancellationToken = default)
        {
            if (!returnedPrefix)
            {
                returnedPrefix = true;
                int count = Math.Min(8, buffer.Length);
                source.AsMemory(0, count).CopyTo(buffer);
                return count;
            }
            await Task.Delay(Timeout.InfiniteTimeSpan, cancellationToken);
            return 0;
        }

        public override int Read(byte[] buffer, int offset, int count) =>
            throw new NotSupportedException();
        public override void Flush() => throw new NotSupportedException();
        public override long Seek(long offset, SeekOrigin origin) =>
            throw new NotSupportedException();
        public override void SetLength(long value) =>
            throw new NotSupportedException();
        public override void Write(byte[] buffer, int offset, int count) =>
            throw new NotSupportedException();
    }
}
