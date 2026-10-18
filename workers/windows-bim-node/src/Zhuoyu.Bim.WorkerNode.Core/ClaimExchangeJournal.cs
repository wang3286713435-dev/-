using System.Diagnostics;
using System.Security.Cryptography;
using System.Text;
using Zhuoyu.Bim.WorkerNode.Protocol.V1;

namespace Zhuoyu.Bim.WorkerNode.Core;

public sealed record ClaimExchange
{
    public ClaimExchange(
        AttemptClaimRequest request,
        AttemptClaimResponse? response)
    {
        Request = request ?? throw new ArgumentNullException(nameof(request));
        if (response is not null
            && !StringComparer.Ordinal.Equals(
                response.Metadata.RequestId,
                request.Metadata.RequestId))
        {
            throw new ArgumentException(
                "Claim response does not match the persisted request identity.",
                nameof(response));
        }

        Response = response;
    }

    public AttemptClaimRequest Request { get; }

    public AttemptClaimResponse? Response { get; }
}

public sealed class ClaimAdoptionProof
{
    private ClaimAdoptionProof(
        string requestId,
        ClaimDisposition disposition,
        string? attemptHandle,
        long? leaseEpoch,
        string? fencingTokenDigest)
    {
        RequestId = requestId;
        Disposition = disposition;
        AttemptHandle = attemptHandle;
        LeaseEpoch = leaseEpoch;
        FencingTokenDigest = fencingTokenDigest;
    }

    internal string RequestId { get; }

    internal ClaimDisposition Disposition { get; }

    internal string? AttemptHandle { get; }

    internal long? LeaseEpoch { get; }

    internal string? FencingTokenDigest { get; }

    public static ClaimAdoptionProof ForNonClaim(
        AttemptClaimResponse response)
    {
        ArgumentNullException.ThrowIfNull(response);
        if (response.Disposition == ClaimDisposition.CLAIMED)
        {
            throw new InvalidOperationException(
                "A claimed response requires a persisted attempt snapshot.");
        }

        return new ClaimAdoptionProof(
            response.Metadata.RequestId,
            response.Disposition,
            null,
            null,
            null);
    }

    public static ClaimAdoptionProof ForPersistedAttempt(
        AttemptClaimResponse response,
        VersionedAttemptSnapshot persistedAttempt)
    {
        ArgumentNullException.ThrowIfNull(response);
        ArgumentNullException.ThrowIfNull(persistedAttempt);
        ClaimedAttempt claimed = response.Disposition == ClaimDisposition.CLAIMED
            ? response.ClaimedAttempt!
            : throw new InvalidOperationException(
                "Only a claimed response can be adopted as an attempt.");
        AttemptSnapshot snapshot = persistedAttempt.Snapshot;
        AttemptBinding binding = snapshot.State != AttemptState.UNCLAIMED
            ? snapshot.Binding
                ?? throw new InvalidOperationException(
                    "Persisted attempt is missing its immutable binding.")
            : throw new InvalidOperationException(
                "An unclaimed snapshot cannot prove attempt adoption.");
        if (!StringComparer.Ordinal.Equals(binding.NodeId, claimed.NodeId)
            || !StringComparer.Ordinal.Equals(
                binding.AttemptHandle,
                claimed.AttemptHandle)
            || binding.LeaseEpoch != claimed.LeaseEpoch
            || !StringComparer.Ordinal.Equals(
                binding.FencingTokenDigest,
                claimed.FencingTokenDigest))
        {
            throw new InvalidOperationException(
                "Persisted attempt binding does not match the claim response.");
        }

        return new ClaimAdoptionProof(
            response.Metadata.RequestId,
            response.Disposition,
            claimed.AttemptHandle,
            claimed.LeaseEpoch,
            claimed.FencingTokenDigest);
    }

    internal bool Matches(AttemptClaimResponse response)
    {
        if (!StringComparer.Ordinal.Equals(
                RequestId,
                response.Metadata.RequestId)
            || Disposition != response.Disposition)
        {
            return false;
        }

        if (response.Disposition != ClaimDisposition.CLAIMED)
        {
            return AttemptHandle is null
                && LeaseEpoch is null
                && FencingTokenDigest is null;
        }

        ClaimedAttempt claimed = response.ClaimedAttempt!;
        return StringComparer.Ordinal.Equals(
                AttemptHandle,
                claimed.AttemptHandle)
            && LeaseEpoch == claimed.LeaseEpoch
            && StringComparer.Ordinal.Equals(
                FencingTokenDigest,
                claimed.FencingTokenDigest);
    }
}

public interface IClaimExchangeJournal
{
    ClaimExchange Begin(AttemptClaimRequest request);

    ClaimExchange? Load(string nodeId);

    ClaimExchange RecordResponse(
        string nodeId,
        string requestId,
        AttemptClaimResponse response);

    void Complete(
        string nodeId,
        string requestId,
        ClaimAdoptionProof proof);
}

public sealed class FileClaimExchangeJournal : IClaimExchangeJournal
{
    private const int MaxJournalBytes = 1024 * 1024;
    private static readonly TimeSpan LockTimeout = TimeSpan.FromSeconds(10);
    private readonly string root;
    private readonly ISensitiveValueProtector protector;
    private readonly IAttemptRepositoryFileSecurity fileSecurity;
    private readonly IDurableAtomicFileSystem durableFileSystem;

    private FileClaimExchangeJournal(
        string rootDirectory,
        ISensitiveValueProtector protector,
        IAttemptRepositoryFileSecurity fileSecurity,
        IDurableAtomicFileSystem durableFileSystem)
    {
        if (string.IsNullOrWhiteSpace(rootDirectory))
        {
            throw new ArgumentException(
                "Claim journal root is required.",
                nameof(rootDirectory));
        }

        AttemptRepositoryPathGuard.RejectUnc(rootDirectory);
        root = Path.GetFullPath(rootDirectory);
        this.protector = protector
            ?? throw new ArgumentNullException(nameof(protector));
        this.fileSecurity = fileSecurity
            ?? throw new ArgumentNullException(nameof(fileSecurity));
        this.durableFileSystem = durableFileSystem
            ?? throw new ArgumentNullException(nameof(durableFileSystem));
        this.fileSecurity.PreparePath(
            root,
            root,
            AttemptRepositoryPathKind.Root);
        this.fileSecurity.ValidatePath(
            root,
            root,
            AttemptRepositoryPathKind.Root);
    }

    internal static FileClaimExchangeJournal CreateForTesting(
        string rootDirectory,
        ISensitiveValueProtector protector,
        IAttemptRepositoryFileSecurity? fileSecurity = null,
        IDurableAtomicFileSystem? durableFileSystem = null)
    {
        return new FileClaimExchangeJournal(
            rootDirectory,
            protector,
            fileSecurity ?? PortableAttemptRepositoryFileSecurity.Instance,
            durableFileSystem ?? PortableDurableAtomicFileSystem.Instance);
    }

    internal static FileClaimExchangeJournal CreateProduction(
        string rootDirectory,
        WindowsDpapiScope dpapiScope,
        string serviceSid)
    {
        if (!OperatingSystem.IsWindows())
        {
            throw new PlatformNotSupportedException(
                "Production claim persistence requires Windows DPAPI and NTFS ACLs.");
        }

        return new FileClaimExchangeJournal(
            rootDirectory,
            new WindowsDpapiSensitiveValueProtector(dpapiScope),
            new WindowsNtfsAttemptRepositoryFileSecurity(serviceSid),
            WindowsDurableAtomicFileSystem.Instance);
    }

    public ClaimExchange Begin(AttemptClaimRequest request)
    {
        ArgumentNullException.ThrowIfNull(request);
        string nodeId = NormalizeNodeId(request.NodeId);
        using FileStream claimLock = AcquireLock(nodeId);
        ClaimExchange? existing = ReadIfPresent(nodeId);
        if (existing is not null)
        {
            string existingJson = BimWorkerProtocolJson.Serialize(existing.Request);
            string requestedJson = BimWorkerProtocolJson.Serialize(request);
            if (StringComparer.Ordinal.Equals(existingJson, requestedJson))
            {
                return existing;
            }

            throw new InvalidOperationException(
                "An unfinished claim exchange already exists for this node.");
        }

        var exchange = new ClaimExchange(request, null);
        WriteAtomically(nodeId, exchange);
        return exchange;
    }

    public ClaimExchange? Load(string nodeId)
    {
        string normalized = NormalizeNodeId(nodeId);
        using FileStream claimLock = AcquireLock(normalized);
        return ReadIfPresent(normalized);
    }

    public ClaimExchange RecordResponse(
        string nodeId,
        string requestId,
        AttemptClaimResponse response)
    {
        string normalizedNodeId = NormalizeNodeId(nodeId);
        string normalizedRequestId = NormalizeRequestId(requestId);
        ArgumentNullException.ThrowIfNull(response);
        using FileStream claimLock = AcquireLock(normalizedNodeId);
        ClaimExchange existing = ReadIfPresent(normalizedNodeId)
            ?? throw new KeyNotFoundException(
                "Claim exchange does not exist for this node.");
        RequireRequestIdentity(existing, normalizedRequestId);
        if (existing.Response is not null)
        {
            string existingJson = BimWorkerProtocolJson.Serialize(existing.Response);
            string suppliedJson = BimWorkerProtocolJson.Serialize(response);
            if (StringComparer.Ordinal.Equals(existingJson, suppliedJson))
            {
                return existing;
            }

            throw new InvalidOperationException(
                "Claim response is already persisted with different content.");
        }

        var completed = new ClaimExchange(existing.Request, response);
        WriteAtomically(normalizedNodeId, completed);
        return completed;
    }

    public void Complete(
        string nodeId,
        string requestId,
        ClaimAdoptionProof proof)
    {
        string normalizedNodeId = NormalizeNodeId(nodeId);
        string normalizedRequestId = NormalizeRequestId(requestId);
        ArgumentNullException.ThrowIfNull(proof);
        using FileStream claimLock = AcquireLock(normalizedNodeId);
        ClaimExchange? existing = ReadIfPresent(normalizedNodeId);
        if (existing is null) return;
        RequireRequestIdentity(existing, normalizedRequestId);
        if (existing.Response is null)
        {
            throw new InvalidOperationException(
                "A claim exchange cannot be removed before its response is persisted.");
        }
        if (!proof.Matches(existing.Response))
        {
            throw new InvalidOperationException(
                "Claim adoption proof does not match the persisted response.");
        }

        string path = JournalPath(normalizedNodeId);
        string retired = path + ".retired-" + Guid.NewGuid().ToString("N");
        fileSecurity.ValidatePath(
            root,
            path,
            AttemptRepositoryPathKind.Snapshot);
        durableFileSystem.Retire(path, retired);
    }

    private ClaimExchange? ReadIfPresent(string nodeId)
    {
        string path = JournalPath(nodeId);
        fileSecurity.ValidatePath(
            root,
            path,
            AttemptRepositoryPathKind.Snapshot);
        if (!File.Exists(path)) return null;
        var info = new FileInfo(path);
        if (info.Length is <= 0 or > MaxJournalBytes)
        {
            throw new InvalidDataException(
                "Claim exchange journal size is outside the accepted boundary.");
        }

        string protectedPayload = File.ReadAllText(path, Encoding.UTF8);
        string json;
        try
        {
            json = protector.Unprotect(protectedPayload, Purpose(nodeId));
        }
        catch (Exception error)
        {
            throw new InvalidDataException(
                "Claim exchange journal cannot be authenticated or decrypted.",
                error);
        }

        ClaimExchange exchange;
        try
        {
            exchange = BimWorkerProtocolJson.Deserialize<ClaimExchange>(json);
        }
        catch (Exception error)
        {
            throw new InvalidDataException(
                "Claim exchange journal payload is invalid.",
                error);
        }

        if (!StringComparer.Ordinal.Equals(exchange.Request.NodeId, nodeId))
        {
            throw new InvalidDataException(
                "Claim exchange journal belongs to another node.");
        }

        return exchange;
    }

    private void WriteAtomically(string nodeId, ClaimExchange exchange)
    {
        string json = BimWorkerProtocolJson.Serialize(exchange);
        string protectedPayload = protector.Protect(json, Purpose(nodeId));
        if (string.IsNullOrWhiteSpace(protectedPayload))
        {
            throw new InvalidOperationException(
                "Sensitive value protector returned an empty claim payload.");
        }

        byte[] payload = Encoding.UTF8.GetBytes(protectedPayload);
        if (payload.Length > MaxJournalBytes)
        {
            throw new InvalidOperationException(
                "Protected claim exchange exceeds the journal size boundary.");
        }

        string path = JournalPath(nodeId);
        string temporary = path + "." + Guid.NewGuid().ToString("N") + ".tmp";
        try
        {
            fileSecurity.ValidatePath(
                root,
                root,
                AttemptRepositoryPathKind.Root);
            fileSecurity.PreparePath(
                root,
                temporary,
                AttemptRepositoryPathKind.Temporary);
            fileSecurity.ValidatePath(
                root,
                temporary,
                AttemptRepositoryPathKind.Temporary);
            using (var stream = new FileStream(
                       temporary,
                       FileMode.Open,
                       FileAccess.Write,
                       FileShare.None,
                       4096,
                       FileOptions.WriteThrough))
            {
                if (stream.Length != 0)
                {
                    throw new InvalidDataException(
                        "The protected temporary claim journal is not empty.");
                }
                stream.Write(payload);
                stream.Flush(flushToDisk: true);
            }

            fileSecurity.ValidatePath(
                root,
                temporary,
                AttemptRepositoryPathKind.Temporary);
            fileSecurity.ValidatePath(
                root,
                path,
                AttemptRepositoryPathKind.Snapshot);
            durableFileSystem.Commit(temporary, path);

            fileSecurity.PreparePath(
                root,
                path,
                AttemptRepositoryPathKind.Snapshot);
            fileSecurity.ValidatePath(
                root,
                path,
                AttemptRepositoryPathKind.Snapshot);
            byte[] readBack = File.ReadAllBytes(path);
            try
            {
                if (readBack.Length != payload.Length
                    || !CryptographicOperations.FixedTimeEquals(
                        readBack,
                        payload))
                {
                    throw new IOException(
                        "Durable claim journal read-back did not match the committed payload.");
                }
            }
            finally
            {
                CryptographicOperations.ZeroMemory(readBack);
            }
        }
        finally
        {
            CryptographicOperations.ZeroMemory(payload);
            if (File.Exists(temporary))
            {
                fileSecurity.ValidatePath(
                    root,
                    temporary,
                    AttemptRepositoryPathKind.Temporary);
                File.Delete(temporary);
            }
        }
    }

    private FileStream AcquireLock(string nodeId)
    {
        string path = LockPath(nodeId);
        fileSecurity.PreparePath(root, path, AttemptRepositoryPathKind.Lock);
        var stopwatch = Stopwatch.StartNew();
        while (true)
        {
            try
            {
                var stream = new FileStream(
                    path,
                    FileMode.Open,
                    FileAccess.ReadWrite,
                    FileShare.None,
                    1,
                    FileOptions.WriteThrough);
                fileSecurity.PreparePath(
                    root,
                    path,
                    AttemptRepositoryPathKind.Lock);
                fileSecurity.ValidatePath(
                    root,
                    path,
                    AttemptRepositoryPathKind.Lock);
                return stream;
            }
            catch (IOException) when (stopwatch.Elapsed < LockTimeout)
            {
                Thread.Sleep(10);
            }
        }
    }

    private string JournalPath(string nodeId) =>
        Path.Combine(root, StableFileName(nodeId) + ".claim");

    private string LockPath(string nodeId) =>
        Path.Combine(root, StableFileName(nodeId) + ".claim.lock");

    private static string StableFileName(string nodeId) =>
        Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(nodeId)))
            .ToLowerInvariant();

    private static string Purpose(string nodeId) =>
        "zhuoyu-bim-worker/claim-exchange/v1/" + nodeId;

    private static string NormalizeNodeId(string? nodeId) =>
        ContractValueValidation.RequireOpaqueHandle(
            nodeId,
            "bimnode_",
            nameof(nodeId));

    private static string NormalizeRequestId(string? requestId) =>
        ContractValueValidation.RequireOpaqueHandle(
            requestId,
            "bimrequest_",
            nameof(requestId));

    private static void RequireRequestIdentity(
        ClaimExchange exchange,
        string requestId)
    {
        if (!StringComparer.Ordinal.Equals(
                exchange.Request.Metadata.RequestId,
                requestId))
        {
            throw new InvalidOperationException(
                "Claim exchange request identity does not match.");
        }
    }
}
