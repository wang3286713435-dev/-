using System.Net;
using System.Net.Http.Headers;
using System.Security.Cryptography;
using Zhuoyu.Bim.WorkerNode.Protocol.V1;

namespace Zhuoyu.Bim.WorkerNode.Core;

public sealed record ExactSourceDownloadCommand(
    WorkerAttemptContext Attempt,
    SourceDescriptor Source,
    string RelativeDestination);

public sealed record ExactSourceDownloadResult(
    string FullPath,
    long SizeBytes,
    string ContentSha256,
    SourceFormat SourceFormat);

public sealed partial class BimWorkerTrustedClient : IDisposable
{
    private readonly BimWorkerTrustedHttpTransport transport;
    private readonly string workspaceRoot;
    private readonly TimeProvider timeProvider;

    public BimWorkerTrustedClient(
        WindowsBimWorkerClientOptions options,
        string workspaceRoot,
        TimeProvider? timeProvider = null)
    {
        transport = new BimWorkerTrustedHttpTransport(
            options ?? throw new ArgumentNullException(nameof(options)));
        this.workspaceRoot = RequireWorkspaceRoot(workspaceRoot);
        this.timeProvider = timeProvider ?? TimeProvider.System;
    }

#if WORKERNODE_TEST_BUILD
    internal BimWorkerTrustedClient(
        HttpClient testClient,
        string workspaceRoot,
        TimeProvider? timeProvider = null)
    {
        transport = new BimWorkerTrustedHttpTransport(testClient);
        this.workspaceRoot = RequireWorkspaceRoot(workspaceRoot);
        this.timeProvider = timeProvider ?? TimeProvider.System;
    }
#endif

    public async Task<ExactSourceDownloadResult> DownloadExactSourceAsync(
        ExactSourceDownloadCommand command,
        CancellationToken cancellationToken)
    {
        ArgumentNullException.ThrowIfNull(command);
        WorkerAttemptContext attempt = command.Attempt
            ?? throw new ArgumentNullException(nameof(command.Attempt));
        SourceDescriptor source = command.Source
            ?? throw new ArgumentNullException(nameof(command.Source));
        string destination = ResolveOwnedPath(command.RelativeDestination);
        string partial = destination + ".part";
        Directory.CreateDirectory(Path.GetDirectoryName(destination)!);
        DeleteIfExists(partial);
        if (File.Exists(destination))
        {
            return await ReuseExactExistingSourceAsync(
                destination,
                source,
                cancellationToken).ConfigureAwait(false);
        }

        try
        {
            ExportTicket ticket = await PostJsonAsync<ExportTicketRequest, ExportTicket>(
                BimWorkerRemoteRoutes.SourceTickets,
                new ExportTicketRequest(
                    ProtocolWireValidation.NewMetadata(timeProvider),
                    attempt.Binding,
                    attempt.AttemptCredential),
                cancellationToken).ConfigureAwait(false);
            RequireTicket(ticket, attempt, source);
            TransferSession session = await PostJsonAsync<
                TicketExchangeRequest,
                TransferSession>(
                    BimWorkerRemoteRoutes.SourceSessions,
                    new TicketExchangeRequest(
                        ticket.TicketCredential,
                        ticket.IssuerInstanceHandle,
                        attempt.AttemptCredential,
                        attempt.Binding.NodeId,
                        attempt.Binding.AttemptHandle,
                        attempt.Binding.LeaseEpoch,
                        attempt.Binding.FencingTokenDigest),
                    cancellationToken).ConfigureAwait(false);
            RequireSession(session, ticket, attempt, source);

            using IncrementalHash digest = IncrementalHash.CreateHash(
                HashAlgorithmName.SHA256);
            var prefix = new List<byte>(32);
            await using (var output = new FileStream(
                partial,
                FileMode.CreateNew,
                FileAccess.Write,
                FileShare.None,
                bufferSize: 1024 * 1024,
                FileOptions.Asynchronous | FileOptions.SequentialScan))
            {
                long offset = 0;
                while (offset < session.SourceSizeBytes)
                {
                    int length = checked((int)Math.Min(
                        Math.Min(
                            session.MaxRangeBytes,
                            ProtocolWireValidation.MaximumPartBytes),
                        session.SourceSizeBytes - offset));
                    await DownloadRangeAsync(
                        session,
                        attempt,
                        source.Format,
                        offset,
                        length,
                        output,
                        digest,
                        prefix,
                        cancellationToken).ConfigureAwait(false);
                    offset += length;
                }

                await output.FlushAsync(cancellationToken).ConfigureAwait(false);
                output.Flush(flushToDisk: true);
            }

            string actualDigest = Convert.ToHexString(
                digest.GetHashAndReset()).ToLowerInvariant();
            if (!ProtocolWireValidation.FixedDigestEquals(
                actualDigest,
                session.SourceSha256))
            {
                throw new BimWorkerTrustedClientException(
                    "SOURCE_DIGEST_MISMATCH");
            }
            RequireSourceHeader(prefix.ToArray(), source.Format);
            if (File.Exists(destination))
            {
                throw new BimWorkerTrustedClientException(
                    "DESTINATION_ALREADY_EXISTS");
            }
            File.Move(partial, destination);
            return new ExactSourceDownloadResult(
                destination,
                session.SourceSizeBytes,
                actualDigest,
                source.Format);
        }
        catch
        {
            DeleteIfExists(partial);
            throw;
        }
    }

    public void Dispose() => transport.Dispose();

    private static async Task<ExactSourceDownloadResult>
        ReuseExactExistingSourceAsync(
            string destination,
            SourceDescriptor source,
            CancellationToken cancellationToken)
    {
        await using var input = new FileStream(
            destination,
            FileMode.Open,
            FileAccess.Read,
            FileShare.Read,
            bufferSize: 1024 * 1024,
            FileOptions.Asynchronous | FileOptions.SequentialScan);
        if (input.Length != source.SizeBytes)
        {
            throw new BimWorkerTrustedClientException(
                "DESTINATION_ALREADY_EXISTS");
        }

        using IncrementalHash digest = IncrementalHash.CreateHash(
            HashAlgorithmName.SHA256);
        var prefix = new List<byte>(32);
        byte[] buffer = new byte[1024 * 1024];
        long remaining = source.SizeBytes;
        while (remaining > 0)
        {
            int read = await input.ReadAsync(
                buffer.AsMemory(0, checked((int)Math.Min(
                    buffer.Length,
                    remaining))),
                cancellationToken).ConfigureAwait(false);
            if (read == 0)
            {
                throw new BimWorkerTrustedClientException(
                    "DESTINATION_ALREADY_EXISTS");
            }
            digest.AppendData(buffer, 0, read);
            if (prefix.Count < 32)
            {
                int count = Math.Min(read, 32 - prefix.Count);
                prefix.AddRange(buffer.AsSpan(0, count).ToArray());
            }
            remaining -= read;
        }
        if (await input.ReadAsync(
                buffer.AsMemory(0, 1),
                cancellationToken).ConfigureAwait(false) != 0)
        {
            throw new BimWorkerTrustedClientException(
                "DESTINATION_ALREADY_EXISTS");
        }

        string actualDigest = Convert.ToHexString(
            digest.GetHashAndReset()).ToLowerInvariant();
        if (!ProtocolWireValidation.FixedDigestEquals(
                actualDigest,
                source.ContentSha256))
        {
            throw new BimWorkerTrustedClientException(
                "DESTINATION_ALREADY_EXISTS");
        }
        RequireSourceHeader(prefix.ToArray(), source.Format);
        return new ExactSourceDownloadResult(
            destination,
            source.SizeBytes,
            actualDigest,
            source.Format);
    }

    private async Task DownloadRangeAsync(
        TransferSession session,
        WorkerAttemptContext attempt,
        SourceFormat expectedFormat,
        long offset,
        int length,
        Stream output,
        IncrementalHash digest,
        List<byte> prefix,
        CancellationToken cancellationToken)
    {
        using HttpResponseMessage response = await SendJsonAsync(
            HttpMethod.Post,
            BimWorkerRemoteRoutes.SourceRanges,
            new RangeRequest(
                session.SessionCredential,
                session.IssuerInstanceHandle,
                attempt.AttemptCredential,
                attempt.Binding.NodeId,
                attempt.Binding.AttemptHandle,
                attempt.Binding.LeaseEpoch,
                attempt.Binding.FencingTokenDigest,
                offset,
                length),
            cancellationToken).ConfigureAwait(false);
        if (response.StatusCode != HttpStatusCode.PartialContent)
        {
            throw BimWorkerTrustedClientException.Http(response.StatusCode);
        }
        RequireRangeHeaders(
            response,
            session,
            expectedFormat,
            offset,
            length);
        await using Stream input = await response.Content.ReadAsStreamAsync(
            cancellationToken).ConfigureAwait(false);
        byte[] buffer = new byte[Math.Min(1024 * 1024, length)];
        int remaining = length;
        while (remaining > 0)
        {
            int read = await input.ReadAsync(
                buffer.AsMemory(0, Math.Min(buffer.Length, remaining)),
                cancellationToken).ConfigureAwait(false);
            if (read == 0)
            {
                throw new BimWorkerTrustedClientException(
                    "SOURCE_RANGE_TRUNCATED");
            }
            digest.AppendData(buffer, 0, read);
            if (prefix.Count < 32)
            {
                int count = Math.Min(read, 32 - prefix.Count);
                prefix.AddRange(buffer.AsSpan(0, count).ToArray());
            }
            await output.WriteAsync(
                buffer.AsMemory(0, read),
                cancellationToken).ConfigureAwait(false);
            remaining -= read;
        }
        if (await input.ReadAsync(new byte[1], cancellationToken)
            .ConfigureAwait(false) != 0)
        {
            throw new BimWorkerTrustedClientException(
                "SOURCE_RANGE_EXCEEDED");
        }
    }

    private static void RequireRangeHeaders(
        HttpResponseMessage response,
        TransferSession session,
        SourceFormat expectedFormat,
        long offset,
        int length)
    {
        ContentRangeHeaderValue? range = response.Content.Headers.ContentRange;
        if (range?.From != offset
            || range.To != offset + length - 1L
            || range.Length != session.SourceSizeBytes
            || response.Content.Headers.ContentLength != length)
        {
            throw new BimWorkerTrustedClientException(
                "SOURCE_RANGE_IDENTITY_MISMATCH");
        }
        string format = RequireSingleHeader(response, "X-Bim-Source-Format");
        if (!StringComparer.Ordinal.Equals(format, expectedFormat.ToString()))
        {
            throw new BimWorkerTrustedClientException(
                "SOURCE_FORMAT_MISMATCH");
        }
        string sha = RequireSingleHeader(response, "X-Bim-Source-Sha256");
        if (!ProtocolWireValidation.FixedDigestEquals(
            ProtocolWireValidation.RequireDigest(sha, "sourceSha256"),
            session.SourceSha256))
        {
            throw new BimWorkerTrustedClientException(
                "SOURCE_DIGEST_MISMATCH");
        }
    }

    private static string RequireSingleHeader(
        HttpResponseMessage response,
        string name)
    {
        if (!response.Headers.TryGetValues(name, out IEnumerable<string>? values))
        {
            throw new BimWorkerTrustedClientException(
                "SOURCE_RANGE_IDENTITY_MISMATCH");
        }
        string[] safe = values.ToArray();
        if (safe.Length != 1 || string.IsNullOrWhiteSpace(safe[0]))
        {
            throw new BimWorkerTrustedClientException(
                "SOURCE_RANGE_IDENTITY_MISMATCH");
        }
        return safe[0];
    }

    private static void RequireTicket(
        ExportTicket ticket,
        WorkerAttemptContext attempt,
        SourceDescriptor source)
    {
        ProtocolWireValidation.RequireHandle(
            ticket.TicketCredential,
            "bimexport_",
            "ticketCredential");
        ProtocolWireValidation.RequireHandle(
            ticket.IssuerInstanceHandle,
            "biminstance_",
            "issuerInstanceHandle");
        ProtocolWireValidation.RequireHandle(
            ticket.SourceHandle,
            "bimsource_",
            "sourceHandle");
        ProtocolWireValidation.RequireDigest(
            ticket.SourceBindingDigest,
            "sourceBindingDigest");
        RequireBinding(
            ticket.NodeId,
            ticket.AttemptHandle,
            ticket.LeaseEpoch,
            ticket.FencingTokenDigest,
            attempt.Binding);
        if (!StringComparer.Ordinal.Equals(
                ticket.SourceHandle,
                source.SourceHandle)
            || !ProtocolWireValidation.FixedDigestEquals(
                ticket.SourceBindingDigest,
                source.SourceBindingDigest)
            || ticket.MaxBytes < source.SizeBytes)
        {
            throw new BimWorkerTrustedClientException(
                "SOURCE_TICKET_IDENTITY_MISMATCH");
        }
        if (ticket.Action != TransferAction.MODEL_SOURCE_READ
            || ticket.MaxBytes < 1
            || ticket.ExpiresAt <= ticket.IssuedAt)
        {
            throw new BimWorkerTrustedClientException(
                "SOURCE_TICKET_INVALID");
        }
    }

    private static void RequireSession(
        TransferSession session,
        ExportTicket ticket,
        WorkerAttemptContext attempt,
        SourceDescriptor source)
    {
        ProtocolWireValidation.RequireHandle(
            session.SessionCredential,
            "bimsession_",
            "sessionCredential");
        RequireBinding(
            session.NodeId,
            session.AttemptHandle,
            session.LeaseEpoch,
            session.FencingTokenDigest,
            attempt.Binding);
        if (!StringComparer.Ordinal.Equals(
                session.IssuerInstanceHandle,
                ticket.IssuerInstanceHandle)
            || !StringComparer.Ordinal.Equals(
                session.SourceHandle,
                ticket.SourceHandle)
            || !StringComparer.Ordinal.Equals(
                session.SourceBindingDigest,
                ticket.SourceBindingDigest)
            || !StringComparer.Ordinal.Equals(
                session.SourceHandle,
                source.SourceHandle)
            || !ProtocolWireValidation.FixedDigestEquals(
                session.SourceBindingDigest,
                source.SourceBindingDigest)
            || session.SourceSizeBytes != source.SizeBytes
            || !ProtocolWireValidation.FixedDigestEquals(
                session.SourceSha256,
                source.ContentSha256)
            || session.SourceSizeBytes > ticket.MaxBytes
            || session.MaxRangeBytes < 1
            || session.MaxRangeBytes > ProtocolWireValidation.MaximumPartBytes
            || session.NextOffset != 0
            || session.ExpiresAt <= session.IssuedAt)
        {
            throw new BimWorkerTrustedClientException(
                "SOURCE_SESSION_INVALID");
        }
        ProtocolWireValidation.RequireDigest(
            session.SourceSha256,
            "sourceSha256");
    }

    private static void RequireBinding(
        string nodeId,
        string attemptHandle,
        long leaseEpoch,
        string fencingDigest,
        WorkerBinding expected)
    {
        if (!StringComparer.Ordinal.Equals(nodeId, expected.NodeId)
            || !StringComparer.Ordinal.Equals(
                attemptHandle,
                expected.AttemptHandle)
            || leaseEpoch != expected.LeaseEpoch
            || !StringComparer.Ordinal.Equals(
                fencingDigest,
                expected.FencingTokenDigest))
        {
            throw new BimWorkerTrustedClientException(
                "ATTEMPT_BINDING_MISMATCH");
        }
    }

    private static void RequireSourceHeader(
        byte[] prefix,
        SourceFormat expectedFormat)
    {
        bool valid = expectedFormat switch
        {
            SourceFormat.IFC => System.Text.Encoding.ASCII
                .GetString(prefix)
                .TrimStart('\uFEFF', ' ', '\t', '\r', '\n')
                .StartsWith("ISO-10303-21;", StringComparison.Ordinal),
            SourceFormat.RVT => prefix.AsSpan().StartsWith(
                new byte[] { 0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1 }),
            _ => false,
        };
        if (!valid)
        {
            throw new BimWorkerTrustedClientException(
                "SOURCE_HEADER_MISMATCH");
        }
    }

    private string ResolveOwnedPath(string relativePath)
    {
        if (string.IsNullOrWhiteSpace(relativePath)
            || Path.IsPathRooted(relativePath))
        {
            throw new ArgumentException(
                "The destination must be a relative workspace path.",
                nameof(relativePath));
        }
        string combined = Path.GetFullPath(
            Path.Combine(workspaceRoot, relativePath));
        string prefix = workspaceRoot.EndsWith(
            Path.DirectorySeparatorChar)
            ? workspaceRoot
            : workspaceRoot + Path.DirectorySeparatorChar;
        StringComparison pathComparison = OperatingSystem.IsWindows()
            ? StringComparison.OrdinalIgnoreCase
            : StringComparison.Ordinal;
        if (!combined.StartsWith(prefix, pathComparison)
            || combined.Equals(workspaceRoot, pathComparison))
        {
            throw new ArgumentException(
                "The destination escapes the trusted workspace.",
                nameof(relativePath));
        }
        RejectReparseTraversal(combined);
        return combined;
    }

    private void RejectReparseTraversal(string destination)
    {
        if (Directory.Exists(workspaceRoot)
            && File.GetAttributes(workspaceRoot).HasFlag(
                FileAttributes.ReparsePoint))
        {
            throw new ArgumentException(
                "The trusted workspace cannot be a link.",
                nameof(destination));
        }

        if ((File.Exists(destination) || Directory.Exists(destination))
            && File.GetAttributes(destination).HasFlag(
                FileAttributes.ReparsePoint))
        {
            throw new ArgumentException(
                "The workspace resource cannot be a link.",
                nameof(destination));
        }

        string relative = Path.GetRelativePath(workspaceRoot, destination);
        string current = workspaceRoot;
        foreach (string segment in relative.Split(
            [Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar],
            StringSplitOptions.RemoveEmptyEntries)[..^1])
        {
            current = Path.Combine(current, segment);
            if (!Directory.Exists(current)) break;
            if (File.GetAttributes(current).HasFlag(FileAttributes.ReparsePoint))
            {
                throw new ArgumentException(
                    "The destination cannot traverse a link.",
                    nameof(destination));
            }
        }
    }

    private static string RequireWorkspaceRoot(string value)
    {
        if (string.IsNullOrWhiteSpace(value))
        {
            throw new ArgumentException(
                "The trusted workspace root is required.",
                nameof(value));
        }
        return Path.GetFullPath(value);
    }

    private static void DeleteIfExists(string path)
    {
        if (File.Exists(path)) File.Delete(path);
    }
}
