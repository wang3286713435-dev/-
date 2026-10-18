using System.Diagnostics;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace Zhuoyu.Bim.WorkerNode.Core;

public sealed class FileAttemptSnapshotRepository : IAttemptSnapshotRepository
{
    private const int MaxSnapshotBytes = 1024 * 1024;
    private const int MaxIdentityBytes = 4096;
    private const int MaxRevisionHeadBytes = 4096;
    private static readonly TimeSpan LockTimeout = TimeSpan.FromSeconds(10);
    private readonly string root;
    private readonly ISensitiveValueProtector protector;
    private readonly ITrustedAttemptRevisionAnchor revisionAnchor;
    private readonly IAttemptRepositoryFileSecurity fileSecurity;
    private readonly IDurableAtomicFileSystem durableFileSystem;

    private FileAttemptSnapshotRepository(
        string rootDirectory,
        ISensitiveValueProtector protector,
        ITrustedAttemptRevisionAnchor revisionAnchor,
        IAttemptRepositoryFileSecurity fileSecurity,
        IDurableAtomicFileSystem durableFileSystem)
    {
        if (string.IsNullOrWhiteSpace(rootDirectory))
        {
            throw new ArgumentException(
                "Attempt repository root is required.",
                nameof(rootDirectory));
        }

        AttemptRepositoryPathGuard.RejectUnc(rootDirectory);
        root = Path.GetFullPath(rootDirectory);
        this.protector = protector
            ?? throw new ArgumentNullException(nameof(protector));
        this.revisionAnchor = revisionAnchor
            ?? throw new ArgumentNullException(nameof(revisionAnchor));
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

    internal static FileAttemptSnapshotRepository CreateForTesting(
        string rootDirectory,
        ISensitiveValueProtector protector,
        ITrustedAttemptRevisionAnchor revisionAnchor,
        IAttemptRepositoryFileSecurity? fileSecurity = null,
        IDurableAtomicFileSystem? durableFileSystem = null)
    {
        return new FileAttemptSnapshotRepository(
            rootDirectory,
            protector,
            revisionAnchor,
            fileSecurity ?? PortableAttemptRepositoryFileSecurity.Instance,
            durableFileSystem ?? PortableDurableAtomicFileSystem.Instance);
    }

    internal static FileAttemptSnapshotRepository CreateProduction(
        string rootDirectory,
        WindowsDpapiScope dpapiScope,
        string serviceSid,
        ITrustedAttemptRevisionAnchor revisionAnchor)
    {
        if (!OperatingSystem.IsWindows())
        {
            throw new PlatformNotSupportedException(
                "Production attempt persistence requires Windows DPAPI and NTFS ACLs.");
        }

        return new FileAttemptSnapshotRepository(
            rootDirectory,
            new WindowsDpapiSensitiveValueProtector(dpapiScope),
            revisionAnchor,
            new WindowsNtfsAttemptRepositoryFileSecurity(serviceSid),
            WindowsDurableAtomicFileSystem.Instance);
    }

    public VersionedAttemptSnapshot Initialize(AttemptSnapshot snapshot)
    {
        ArgumentNullException.ThrowIfNull(snapshot);
        string attemptHandle = snapshot.Binding?.AttemptHandle
            ?? throw new InvalidOperationException(
                "Only a claimed attempt can be initialized in the file repository.");
        AttemptSnapshotPersistence.Validate(snapshot);
        string path = SnapshotPath(attemptHandle);
        string headPath = RevisionHeadPath(attemptHandle);
        using FileStream attemptLock = AcquireLock(attemptHandle);
        EnsureIdentity(attemptHandle);
        bool hasSnapshot = File.Exists(path);
        bool hasHead = File.Exists(headPath);
        if (hasSnapshot && hasHead)
        {
            VersionedAttemptSnapshot existing = Read(path, attemptHandle);
            if (existing.Revision == 0 && existing.Snapshot == snapshot)
            {
                return existing;
            }

            throw new InvalidOperationException(
                "Attempt snapshot is already initialized with different state.");
        }

        if (hasSnapshot)
        {
            throw new InvalidDataException(
                "Attempt snapshot initialization is incomplete and requires recovery.");
        }

        if (hasHead)
        {
            RequireRecoverableInitialHead(attemptHandle, headPath);
            var resumed = new VersionedAttemptSnapshot(0, snapshot);
            WriteAtomically(path, attemptHandle, resumed);
            WriteRevisionHeadAtomically(
                headPath,
                attemptHandle,
                new AttemptRevisionHead(0, null));
            return resumed;
        }

        long minimumAccepted = ReadMinimumAcceptedRevision(attemptHandle);
        if (minimumAccepted > 0)
        {
            throw new InvalidDataException(
                "Local attempt state is missing below the trusted revision floor; "
                + "server recovery is required instead of reinitialization.");
        }

        var initial = new VersionedAttemptSnapshot(0, snapshot);
        WriteRevisionHeadAtomically(
            headPath,
            attemptHandle,
            new AttemptRevisionHead(-1, 0));
        WriteAtomically(path, attemptHandle, initial);
        WriteRevisionHeadAtomically(
            headPath,
            attemptHandle,
            new AttemptRevisionHead(0, null));
        return initial;
    }

    internal IReadOnlyList<string> EnumerateAttemptHandles()
    {
        fileSecurity.ValidatePath(
            root,
            root,
            AttemptRepositoryPathKind.Root);
        string[] snapshotStems = Directory.EnumerateFiles(root, "*.json")
            .Select(Path.GetFileNameWithoutExtension)
            .Order(StringComparer.Ordinal)
            .ToArray()!;
        string[] headStems = Directory.EnumerateFiles(root, "*.head")
            .Select(Path.GetFileNameWithoutExtension)
            .Order(StringComparer.Ordinal)
            .ToArray()!;
        string[] identityStems = Directory.EnumerateFiles(root, "*.identity")
            .Select(Path.GetFileNameWithoutExtension)
            .Order(StringComparer.Ordinal)
            .ToArray()!;
        var snapshotInventory = snapshotStems.ToHashSet(StringComparer.Ordinal);
        var headInventory = headStems.ToHashSet(StringComparer.Ordinal);
        var identityInventory = identityStems.ToHashSet(StringComparer.Ordinal);
        if (snapshotInventory.Except(identityInventory).Any()
            || headInventory.Except(identityInventory).Any())
        {
            throw new InvalidDataException(
                "Attempt identity, snapshot, and revision head inventory is incomplete.");
        }

        string[] attempts = identityStems
            .Select(ReadIdentity)
            .Where(IsCommittedAttemptInventory)
            .Order(StringComparer.Ordinal)
            .ToArray();
        if (attempts.Distinct(StringComparer.Ordinal).Count() != attempts.Length)
        {
            throw new InvalidDataException(
                "Attempt identity inventory contains a duplicate handle.");
        }

        return Array.AsReadOnly(attempts);
    }

    private bool IsCommittedAttemptInventory(string attemptHandle)
    {
        using FileStream attemptLock = AcquireLock(attemptHandle);
        string snapshotPath = SnapshotPath(attemptHandle);
        string headPath = RevisionHeadPath(attemptHandle);
        bool hasSnapshot = File.Exists(snapshotPath);
        bool hasHead = File.Exists(headPath);
        if (hasSnapshot && hasHead)
        {
            return true;
        }

        if (!hasSnapshot && !hasHead)
        {
            return false;
        }

        if (!hasSnapshot)
        {
            RequireRecoverableInitialHead(attemptHandle, headPath);
            return false;
        }

        throw new InvalidDataException(
            "Attempt identity, snapshot, and revision head inventory is incomplete.");
    }

    private void RequireRecoverableInitialHead(
        string attemptHandle,
        string headPath)
    {
        AttemptRevisionHead head = ReadRevisionHead(headPath, attemptHandle);
        if (head != new AttemptRevisionHead(-1, 0)
            || ReadMinimumAcceptedRevision(attemptHandle) != 0)
        {
            throw new InvalidDataException(
                "Incomplete attempt initialization cannot be recovered because "
                + "committed state or a trusted revision floor already exists.");
        }
    }

    public VersionedAttemptSnapshot Load(string attemptHandle)
    {
        string normalized = NormalizeAttemptHandle(attemptHandle);
        using FileStream attemptLock = AcquireLock(normalized);
        return Read(SnapshotPath(normalized), normalized);
    }

    public bool TryCompareAndSwap(
        string attemptHandle,
        long expectedRevision,
        AttemptSnapshot next,
        out VersionedAttemptSnapshot stored)
    {
        string normalized = NormalizeAttemptHandle(attemptHandle);
        ArgumentNullException.ThrowIfNull(next);
        if (next.Binding?.AttemptHandle != normalized)
        {
            throw new InvalidOperationException(
                "Attempt snapshot binding does not match the repository key.");
        }

        AttemptSnapshotPersistence.Validate(next);
        using FileStream attemptLock = AcquireLock(normalized);
        string path = SnapshotPath(normalized);
        VersionedAttemptSnapshot current = Read(path, normalized);
        if (current.Revision != expectedRevision)
        {
            stored = current;
            return false;
        }

        stored = new VersionedAttemptSnapshot(checked(current.Revision + 1), next);
        string headPath = RevisionHeadPath(normalized);
        WriteRevisionHeadAtomically(
            headPath,
            normalized,
            new AttemptRevisionHead(current.Revision, stored.Revision));
        WriteAtomically(path, normalized, stored);
        WriteRevisionHeadAtomically(
            headPath,
            normalized,
            new AttemptRevisionHead(stored.Revision, null));
        return true;
    }

    private VersionedAttemptSnapshot Read(string path, string attemptHandle)
    {
        fileSecurity.ValidatePath(
            root,
            path,
            AttemptRepositoryPathKind.Snapshot);
        if (!File.Exists(path))
        {
            throw new KeyNotFoundException("Attempt snapshot does not exist.");
        }

        var info = new FileInfo(path);
        if (info.Length is <= 0 or > MaxSnapshotBytes)
        {
            throw new InvalidDataException(
                "Attempt snapshot size is outside the accepted boundary.");
        }

        byte[] payload = File.ReadAllBytes(path);
        VersionedAttemptSnapshot snapshot = AttemptSnapshotPersistence.Deserialize(
            payload,
            attemptHandle,
            protector);
        string headPath = RevisionHeadPath(attemptHandle);
        AttemptRevisionHead head = ReadRevisionHead(headPath, attemptHandle);
        head = RecoverPendingRevisionHead(
            headPath,
            attemptHandle,
            snapshot.Revision,
            head);
        if (head.CommittedRevision != snapshot.Revision)
        {
            throw new InvalidDataException(
                "Attempt snapshot rollback was detected against the protected local revision head.");
        }

        long minimumAccepted = ReadMinimumAcceptedRevision(attemptHandle);

        if (snapshot.Revision < minimumAccepted)
        {
            throw new InvalidDataException(
                "Attempt snapshot is below the trusted revision floor and may be a rollback replay.");
        }

        return snapshot;
    }

    private AttemptRevisionHead ReadRevisionHead(
        string headPath,
        string attemptHandle)
    {
        fileSecurity.ValidatePath(
            root,
            headPath,
            AttemptRepositoryPathKind.RevisionHead);
        var info = new FileInfo(headPath);
        if (!info.Exists)
        {
            throw new InvalidDataException(
                "Protected local revision head is missing; rollback cannot be excluded.");
        }

        if (info.Length is <= 0 or > MaxRevisionHeadBytes)
        {
            throw new InvalidDataException(
                "Protected local revision head size is outside the accepted boundary.");
        }

        return AttemptRevisionHeadPersistence.Deserialize(
            File.ReadAllBytes(headPath),
            attemptHandle,
            protector);
    }

    private long ReadMinimumAcceptedRevision(string attemptHandle)
    {
        long minimumAccepted = revisionAnchor.ReadMinimumAcceptedRevision(
            attemptHandle);
        if (minimumAccepted < 0)
        {
            throw new InvalidDataException(
                "Trusted revision anchor returned an invalid revision.");
        }

        return minimumAccepted;
    }

    private AttemptRevisionHead RecoverPendingRevisionHead(
        string headPath,
        string attemptHandle,
        long snapshotRevision,
        AttemptRevisionHead head)
    {
        if (head.PendingRevision is not long pending)
        {
            return head;
        }

        AttemptRevisionHead recovered;
        if (snapshotRevision == pending)
        {
            recovered = new AttemptRevisionHead(pending, null);
        }
        else if (snapshotRevision == head.CommittedRevision)
        {
            recovered = new AttemptRevisionHead(head.CommittedRevision, null);
        }
        else
        {
            throw new InvalidDataException(
                "Attempt snapshot rollback was detected during revision recovery.");
        }

        WriteRevisionHeadAtomically(headPath, attemptHandle, recovered);
        return recovered;
    }

    private void WriteAtomically(
        string path,
        string attemptHandle,
        VersionedAttemptSnapshot value)
    {
        byte[] payload = AttemptSnapshotPersistence.Serialize(
            value,
            attemptHandle,
            protector);
        if (payload.Length > MaxSnapshotBytes)
        {
            throw new InvalidDataException(
                "Attempt snapshot exceeds the storage boundary.");
        }

        WritePayloadAtomically(
            path,
            payload,
            AttemptRepositoryPathKind.Snapshot);
    }

    private void WriteRevisionHeadAtomically(
        string path,
        string attemptHandle,
        AttemptRevisionHead head)
    {
        byte[] payload = AttemptRevisionHeadPersistence.Serialize(
            head,
            attemptHandle,
            protector);
        WritePayloadAtomically(
            path,
            payload,
            AttemptRepositoryPathKind.RevisionHead);
    }

    private void WritePayloadAtomically(
        string path,
        byte[] payload,
        AttemptRepositoryPathKind destinationKind)
    {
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
                        "The protected temporary attempt state file is not empty.");
                }
                stream.Write(payload);
                stream.Flush(flushToDisk: true);
            }

            fileSecurity.ValidatePath(
                root,
                temporary,
                AttemptRepositoryPathKind.Temporary);
            fileSecurity.ValidatePath(root, path, destinationKind);
            durableFileSystem.Commit(temporary, path);
            fileSecurity.PreparePath(root, path, destinationKind);
            fileSecurity.ValidatePath(root, path, destinationKind);
            byte[] readBack = File.ReadAllBytes(path);
            try
            {
                if (readBack.Length != payload.Length
                    || !CryptographicOperations.FixedTimeEquals(
                        readBack,
                        payload))
                {
                    throw new IOException(
                        "Durable attempt state read-back did not match the committed payload.");
                }
            }
            finally
            {
                CryptographicOperations.ZeroMemory(readBack);
            }
        }
        finally
        {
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

    private void EnsureIdentity(string attemptHandle)
    {
        string path = IdentityPath(attemptHandle);
        if (File.Exists(path))
        {
            string recovered = ReadIdentity(
                Path.GetFileNameWithoutExtension(path));
            if (!StringComparer.Ordinal.Equals(recovered, attemptHandle))
            {
                throw new InvalidDataException(
                    "Protected attempt identity does not match the repository key.");
            }

            return;
        }

        string stem = StableFileName(attemptHandle);
        string protectedIdentity = protector.Protect(
            attemptHandle,
            IdentityPurpose(stem));
        if (protectedIdentity.Contains(attemptHandle, StringComparison.Ordinal))
        {
            throw new InvalidOperationException(
                "The sensitive value protector must encrypt attempt identities.");
        }

        byte[] payload = Encoding.UTF8.GetBytes(protectedIdentity);
        if (payload.Length is <= 0 or > MaxIdentityBytes)
        {
            throw new InvalidDataException(
                "Protected attempt identity exceeds the storage boundary.");
        }

        WritePayloadAtomically(
            path,
            payload,
            AttemptRepositoryPathKind.Identity);
    }

    private string ReadIdentity(string? fileStem)
    {
        if (fileStem is not { Length: 64 }
            || fileStem.Any(character => character is not (>= '0' and <= '9')
                and not (>= 'a' and <= 'f')))
        {
            throw new InvalidDataException(
                "Attempt identity filename is invalid.");
        }

        string path = Path.Combine(root, fileStem + ".identity");
        fileSecurity.ValidatePath(
            root,
            path,
            AttemptRepositoryPathKind.Identity);
        var info = new FileInfo(path);
        if (!info.Exists || info.Length is <= 0 or > MaxIdentityBytes)
        {
            throw new InvalidDataException(
                "Protected attempt identity size is outside the accepted boundary.");
        }

        string protectedIdentity = File.ReadAllText(path, Encoding.UTF8);
        string attemptHandle;
        try
        {
            attemptHandle = NormalizeAttemptHandle(protector.Unprotect(
                protectedIdentity,
                IdentityPurpose(fileStem)));
        }
        catch (Exception error) when (
            error is ArgumentException
            or FormatException
            or CryptographicException)
        {
            throw new InvalidDataException(
                "Protected attempt identity is invalid.",
                error);
        }

        if (!StringComparer.Ordinal.Equals(
                StableFileName(attemptHandle),
                fileStem))
        {
            throw new InvalidDataException(
                "Protected attempt identity does not match its stable filename.");
        }

        return attemptHandle;
    }

    private FileStream AcquireLock(string attemptHandle)
    {
        string path = LockPath(attemptHandle);
        fileSecurity.PreparePath(
            root,
            path,
            AttemptRepositoryPathKind.Lock);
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

    private string SnapshotPath(string attemptHandle)
    {
        return Path.Combine(root, StableFileName(attemptHandle) + ".json");
    }

    private string LockPath(string attemptHandle)
    {
        return Path.Combine(root, StableFileName(attemptHandle) + ".lock");
    }

    private string RevisionHeadPath(string attemptHandle)
    {
        return Path.Combine(root, StableFileName(attemptHandle) + ".head");
    }

    private string IdentityPath(string attemptHandle)
    {
        return Path.Combine(root, StableFileName(attemptHandle) + ".identity");
    }

    private static string IdentityPurpose(string fileStem) =>
        "attempt-identity-v1:" + fileStem;

    private static string StableFileName(string attemptHandle)
    {
        return Convert.ToHexString(
                SHA256.HashData(Encoding.UTF8.GetBytes(attemptHandle)))
            .ToLowerInvariant();
    }

    private static string NormalizeAttemptHandle(string? attemptHandle)
    {
        return ContractValueValidation.RequireOpaqueHandle(
            attemptHandle,
            "bimattempt_",
            nameof(attemptHandle));
    }

}

internal sealed record AttemptRevisionHead(
    long CommittedRevision,
    long? PendingRevision);

internal static class AttemptRevisionHeadPersistence
{
    private const int SchemaVersion = 1;
    private static readonly JsonSerializerOptions JsonOptions = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        PropertyNameCaseInsensitive = false,
        UnmappedMemberHandling = JsonUnmappedMemberHandling.Disallow,
        MaxDepth = 4,
    };

    public static byte[] Serialize(
        AttemptRevisionHead head,
        string attemptHandle,
        ISensitiveValueProtector protector)
    {
        Validate(head);
        var envelope = new StoredRevisionHead
        {
            SchemaVersion = SchemaVersion,
            AttemptHandle = attemptHandle,
            CommittedRevision = head.CommittedRevision,
            PendingRevision = head.PendingRevision,
        };
        string canonical = Canonical(envelope);
        envelope.IntegrityProof = protector.Protect(
            canonical,
            Purpose(attemptHandle));
        if (string.IsNullOrWhiteSpace(envelope.IntegrityProof))
        {
            throw new InvalidOperationException(
                "Sensitive value protector did not create revision-head integrity proof.");
        }

        return JsonSerializer.SerializeToUtf8Bytes(envelope, JsonOptions);
    }

    public static AttemptRevisionHead Deserialize(
        byte[] payload,
        string attemptHandle,
        ISensitiveValueProtector protector)
    {
        StoredRevisionHead envelope;
        try
        {
            envelope = JsonSerializer.Deserialize<StoredRevisionHead>(
                    payload,
                    JsonOptions)
                ?? throw new InvalidDataException(
                    "Protected local revision head is empty.");
        }
        catch (JsonException error)
        {
            throw new InvalidDataException(
                "Protected local revision head JSON is invalid.",
                error);
        }

        if (envelope.SchemaVersion != SchemaVersion
            || !string.Equals(
                envelope.AttemptHandle,
                attemptHandle,
                StringComparison.Ordinal)
            || string.IsNullOrWhiteSpace(envelope.IntegrityProof))
        {
            throw new InvalidDataException(
                "Protected local revision head is invalid or belongs to another attempt.");
        }

        string canonical = Canonical(envelope);
        string actual;
        try
        {
            actual = protector.Unprotect(
                envelope.IntegrityProof,
                Purpose(attemptHandle));
        }
        catch (Exception error)
        {
            throw new InvalidDataException(
                "Protected local revision head cannot be verified.",
                error);
        }

        byte[] expectedBytes = Encoding.UTF8.GetBytes(canonical);
        byte[] actualBytes = Encoding.UTF8.GetBytes(actual);
        if (expectedBytes.Length != actualBytes.Length
            || !CryptographicOperations.FixedTimeEquals(
                expectedBytes,
                actualBytes))
        {
            throw new InvalidDataException(
                "Protected local revision head integrity verification failed.");
        }

        var head = new AttemptRevisionHead(
            envelope.CommittedRevision,
            envelope.PendingRevision);
        Validate(head);
        return head;
    }

    private static string Canonical(StoredRevisionHead envelope)
    {
        return string.Join(
            "\n",
            envelope.SchemaVersion,
            envelope.AttemptHandle,
            envelope.CommittedRevision,
            envelope.PendingRevision?.ToString() ?? "-");
    }

    private static void Validate(AttemptRevisionHead head)
    {
        if (head.CommittedRevision < -1
            || (head.CommittedRevision == -1 && head.PendingRevision != 0)
            || (head.PendingRevision is long pending
                && pending != checked(head.CommittedRevision + 1)))
        {
            throw new InvalidDataException(
                "Protected local revision head transition is invalid.");
        }
    }

    private static string Purpose(string attemptHandle)
    {
        return "zhuoyu-bim-worker/revision-head/v1/" + attemptHandle;
    }

    private sealed class StoredRevisionHead
    {
        public int SchemaVersion { get; init; }
        public string AttemptHandle { get; init; } = string.Empty;
        public long CommittedRevision { get; init; }
        public long? PendingRevision { get; init; }
        public string IntegrityProof { get; set; } = string.Empty;
    }
}

internal static class AttemptSnapshotPersistence
{
    private const int SchemaVersion = 1;
    private static readonly JsonSerializerOptions JsonOptions = CreateJsonOptions();

    public static byte[] Serialize(
        VersionedAttemptSnapshot value,
        string attemptHandle,
        ISensitiveValueProtector protector)
    {
        ArgumentNullException.ThrowIfNull(value);
        ArgumentNullException.ThrowIfNull(protector);
        Validate(value.Snapshot);
        string normalized = ContractValueValidation.RequireOpaqueHandle(
            attemptHandle,
            "bimattempt_",
            nameof(attemptHandle));
        if (value.Snapshot.Binding?.AttemptHandle != normalized)
        {
            throw new InvalidOperationException(
                "Attempt snapshot binding does not match persistence identity.");
        }

        StoredEnvelope envelope = ToStored(value, normalized, protector);
        byte[] unsignedPayload = JsonSerializer.SerializeToUtf8Bytes(
            envelope,
            JsonOptions);
        string digest = Convert.ToHexString(SHA256.HashData(unsignedPayload))
            .ToLowerInvariant();
        envelope.IntegrityProof = protector.Protect(
            digest,
            IntegrityPurpose(normalized));
        if (string.IsNullOrWhiteSpace(envelope.IntegrityProof))
        {
            throw new InvalidOperationException(
                "Sensitive value protector did not create snapshot integrity proof.");
        }

        return JsonSerializer.SerializeToUtf8Bytes(envelope, JsonOptions);
    }

    public static VersionedAttemptSnapshot Deserialize(
        byte[] payload,
        string attemptHandle,
        ISensitiveValueProtector protector)
    {
        ArgumentNullException.ThrowIfNull(payload);
        ArgumentNullException.ThrowIfNull(protector);
        string normalized = ContractValueValidation.RequireOpaqueHandle(
            attemptHandle,
            "bimattempt_",
            nameof(attemptHandle));
        StoredEnvelope envelope;
        try
        {
            envelope = JsonSerializer.Deserialize<StoredEnvelope>(
                    payload,
                    JsonOptions)
                ?? throw new InvalidDataException("Attempt snapshot is empty.");
        }
        catch (JsonException error)
        {
            throw new InvalidDataException("Attempt snapshot JSON is invalid.", error);
        }

        if (envelope.SchemaVersion != SchemaVersion
            || envelope.Revision < 0
            || !string.Equals(
                envelope.AttemptHandle,
                normalized,
                StringComparison.Ordinal)
            || envelope.Snapshot is null)
        {
            throw new InvalidDataException(
                "Attempt snapshot envelope is invalid or belongs to another attempt.");
        }

        VerifyIntegrity(envelope, normalized, protector);

        AttemptSnapshot snapshot;
        try
        {
            snapshot = FromStored(envelope.Snapshot, normalized, protector);
            Validate(snapshot);
        }
        catch (Exception error) when (error is not InvalidDataException)
        {
            throw new InvalidDataException(
                "Attempt snapshot failed secure rehydration.",
                error);
        }

        return new VersionedAttemptSnapshot(envelope.Revision, snapshot);
    }

    internal static void Validate(AttemptSnapshot snapshot)
    {
        ArgumentNullException.ThrowIfNull(snapshot);
        if (!Enum.IsDefined(snapshot.State))
        {
            throw new InvalidDataException("Attempt state is unknown.");
        }

        if (snapshot.State == AttemptState.UNCLAIMED)
        {
            if (snapshot.Binding is not null
                || snapshot.Publication is not null
                || snapshot.CleanupAuthorization is not null
                || snapshot.CleanupResult is not null
                || snapshot.CleanupAcknowledgement is not null
                || snapshot.CleanupAcknowledgementRequestId is not null
                || snapshot.TerminalCleanupCompletion is not null)
            {
                throw new InvalidDataException(
                    "An unclaimed attempt cannot contain lifecycle evidence.");
            }

            return;
        }

        AttemptBinding binding = snapshot.Binding
            ?? throw new InvalidDataException(
                "A claimed attempt requires an immutable binding.");
        PublicationReceipt? publication = snapshot.Publication;
        CleanupAuthorization? authorization = snapshot.CleanupAuthorization;
        LocalCleanupResult? result = snapshot.CleanupResult;
        CleanupAcknowledgement? acknowledgement = snapshot.CleanupAcknowledgement;
        string? requestId = snapshot.CleanupAcknowledgementRequestId;
        TerminalCleanupCompletion? terminalCompletion =
            snapshot.TerminalCleanupCompletion;

        if (terminalCompletion is not null
            && terminalCompletion.Binding != binding)
        {
            throw new InvalidDataException(
                "Terminal cleanup completion does not match the attempt binding.");
        }

        if (publication is not null && publication.Binding != binding)
        {
            throw new InvalidDataException(
                "READY publication does not match the attempt binding.");
        }

        if (authorization is not null)
        {
            if (publication is null
                || authorization.Binding != binding
                || authorization.PublicationId != publication.PublicationId
                || authorization.BatchHandle != publication.BatchHandle
                || authorization.ArtifactSetDigest != publication.ArtifactSetDigest
                || authorization.IssuedAt < publication.PublishedAt)
            {
                throw new InvalidDataException(
                    "Cleanup authorization does not match READY publication.");
            }
        }

        if (result is not null)
        {
            if (authorization is null
                || publication is null
                || result.Binding != binding
                || result.AuthorizationId != authorization.AuthorizationId
                || result.PublicationId != publication.PublicationId
                || result.BatchHandle != publication.BatchHandle
                || result.ArtifactSetDigest != publication.ArtifactSetDigest
                || !authorization.IsValidAt(result.CompletedAt))
            {
                throw new InvalidDataException(
                    "Local cleanup result does not match its authorization.");
            }
        }

        if (requestId is not null)
        {
            ContractValueValidation.RequireOpaqueHandle(
                requestId,
                "bimrequest_",
                nameof(snapshot.CleanupAcknowledgementRequestId));
            if (result is null)
            {
                throw new InvalidDataException(
                    "Cleanup acknowledgement request requires a local result.");
            }
        }

        if (acknowledgement is not null)
        {
            if (authorization is null
                || publication is null
                || result is null
                || requestId is null
                || acknowledgement.Binding != binding
                || acknowledgement.RequestId != requestId
                || acknowledgement.AuthorizationId != authorization.AuthorizationId
                || acknowledgement.PublicationId != publication.PublicationId
                || acknowledgement.BatchHandle != publication.BatchHandle
                || acknowledgement.ArtifactSetDigest != publication.ArtifactSetDigest
                || acknowledgement.CleanupEvidenceDigest != result.EvidenceDigest
                || !CleanupAcknowledgementTiming.IsAcceptedAfterCompletion(
                    acknowledgement.AcceptedAt,
                    result.CompletedAt))
            {
                throw new InvalidDataException(
                    "Cleanup acknowledgement does not match persisted evidence.");
            }
        }

        switch (snapshot.State)
        {
            case AttemptState.CLAIMED:
            case AttemptState.DOWNLOADING:
            case AttemptState.CONVERTING:
            case AttemptState.UPLOADING:
                RequireTerminalCompletionAbsent(terminalCompletion);
                RequireAbsent(publication, authorization, result, acknowledgement, requestId);
                break;
            case AttemptState.AWAITING_PUBLICATION:
                RequireTerminalCompletionAbsent(terminalCompletion);
                if (authorization is not null
                    || result is not null
                    || acknowledgement is not null
                    || requestId is not null)
                {
                    throw new InvalidDataException(
                        "AWAITING_PUBLICATION contains later cleanup evidence.");
                }
                break;
            case AttemptState.CLEANUP_ALLOWED:
            case AttemptState.CLEANING:
                RequireTerminalCompletionAbsent(terminalCompletion);
                if (publication is null
                    || authorization is null
                    || result is not null
                    || acknowledgement is not null
                    || requestId is not null)
                {
                    throw new InvalidDataException(
                        "Cleanup state has an invalid evidence set.");
                }
                break;
            case AttemptState.AWAITING_CLEANUP_ACK:
                RequireTerminalCompletionAbsent(terminalCompletion);
                if (publication is null
                    || authorization is null
                    || result is null
                    || acknowledgement is not null)
                {
                    throw new InvalidDataException(
                        "AWAITING_CLEANUP_ACK has an invalid evidence set.");
                }
                break;
            case AttemptState.COMPLETED:
                bool publishedCompletion = publication is not null
                    && authorization is not null
                    && result is not null
                    && acknowledgement is not null
                    && requestId is not null
                    && terminalCompletion is null;
                bool terminalCleanupCompletion = terminalCompletion is not null
                    && result is null
                    && acknowledgement is null
                    && requestId is null;
                if (!publishedCompletion && !terminalCleanupCompletion)
                {
                    throw new InvalidDataException(
                        "COMPLETED requires the complete cleanup evidence chain.");
                }
                break;
            case AttemptState.FAILED:
            case AttemptState.CANCELLED:
                if (result is not null
                    || acknowledgement is not null
                    || requestId is not null
                    || terminalCompletion is not null)
                {
                    throw new InvalidDataException(
                        "A failed or cancelled attempt cannot contain local cleanup completion evidence.");
                }
                break;
            default:
                throw new InvalidDataException("Attempt state cannot be persisted.");
        }
    }

    private static StoredEnvelope ToStored(
        VersionedAttemptSnapshot versioned,
        string attemptHandle,
        ISensitiveValueProtector protector)
    {
        AttemptSnapshot snapshot = versioned.Snapshot;
        StoredAuthorization? authorization = null;
        if (snapshot.CleanupAuthorization is CleanupAuthorization source)
        {
            string purpose = CredentialPurpose(attemptHandle, source.AuthorizationId);
            string protectedCredential = protector.Protect(source.Credential, purpose);
            if (string.IsNullOrWhiteSpace(protectedCredential)
                || string.Equals(
                    protectedCredential,
                    source.Credential,
                    StringComparison.Ordinal)
                || protectedCredential.Contains(
                    source.Credential,
                    StringComparison.Ordinal))
            {
                throw new InvalidOperationException(
                    "Sensitive value protector did not encrypt the cleanup credential.");
            }

            authorization = new StoredAuthorization
            {
                AuthorizationId = source.AuthorizationId,
                ProtectedCredential = protectedCredential,
                Binding = ToStored(source.Binding),
                PublicationId = source.PublicationId,
                BatchHandle = source.BatchHandle,
                ArtifactSetDigest = source.ArtifactSetDigest,
                IssuedAt = source.IssuedAt,
                ExpiresAt = source.ExpiresAt,
            };
        }

        return new StoredEnvelope
        {
            SchemaVersion = SchemaVersion,
            Revision = versioned.Revision,
            AttemptHandle = attemptHandle,
            Snapshot = new StoredSnapshot
            {
                State = snapshot.State,
                Binding = snapshot.Binding is null
                    ? null
                    : ToStored(snapshot.Binding),
                Publication = snapshot.Publication is null
                    ? null
                    : new StoredPublication
                    {
                        Binding = ToStored(snapshot.Publication.Binding),
                        PublicationId = snapshot.Publication.PublicationId,
                        BatchHandle = snapshot.Publication.BatchHandle,
                        ArtifactSetDigest = snapshot.Publication.ArtifactSetDigest,
                        PublishedAt = snapshot.Publication.PublishedAt,
                    },
                CleanupAuthorization = authorization,
                CleanupResult = snapshot.CleanupResult is null
                    ? null
                    : new StoredCleanupResult
                    {
                        AuthorizationId = snapshot.CleanupResult.AuthorizationId,
                        Binding = ToStored(snapshot.CleanupResult.Binding),
                        PublicationId = snapshot.CleanupResult.PublicationId,
                        BatchHandle = snapshot.CleanupResult.BatchHandle,
                        ArtifactSetDigest = snapshot.CleanupResult.ArtifactSetDigest,
                        Outcome = snapshot.CleanupResult.Outcome,
                        CompletedAt = snapshot.CleanupResult.CompletedAt,
                        EvidenceDigest = snapshot.CleanupResult.EvidenceDigest,
                    },
                CleanupAcknowledgement = snapshot.CleanupAcknowledgement is null
                    ? null
                    : new StoredAcknowledgement
                    {
                        AcknowledgementId =
                            snapshot.CleanupAcknowledgement.AcknowledgementId,
                        RequestId = snapshot.CleanupAcknowledgement.RequestId,
                        AuthorizationId =
                            snapshot.CleanupAcknowledgement.AuthorizationId,
                        Binding = ToStored(snapshot.CleanupAcknowledgement.Binding),
                        PublicationId = snapshot.CleanupAcknowledgement.PublicationId,
                        BatchHandle = snapshot.CleanupAcknowledgement.BatchHandle,
                        ArtifactSetDigest =
                            snapshot.CleanupAcknowledgement.ArtifactSetDigest,
                        CleanupEvidenceDigest =
                            snapshot.CleanupAcknowledgement.CleanupEvidenceDigest,
                        AcceptedAt = snapshot.CleanupAcknowledgement.AcceptedAt,
                    },
                CleanupAcknowledgementRequestId =
                    snapshot.CleanupAcknowledgementRequestId,
                TerminalCleanupCompletion = snapshot.TerminalCleanupCompletion is null
                    ? null
                    : new StoredTerminalCleanupCompletion
                    {
                        TerminalState = snapshot.TerminalCleanupCompletion
                            .TerminalState,
                        Binding = ToStored(
                            snapshot.TerminalCleanupCompletion.Binding),
                        JobHandle = snapshot.TerminalCleanupCompletion.JobHandle,
                        AuthorizationHandle = snapshot.TerminalCleanupCompletion
                            .AuthorizationHandle,
                        AuthorizationDigest = snapshot.TerminalCleanupCompletion
                            .AuthorizationDigest,
                        RequestId = snapshot.TerminalCleanupCompletion.RequestId,
                        ReceiptHandle = snapshot.TerminalCleanupCompletion
                            .ReceiptHandle,
                        Outcome = snapshot.TerminalCleanupCompletion.Outcome,
                        LocalEvidenceDigest = snapshot.TerminalCleanupCompletion
                            .LocalEvidenceDigest,
                        DataHubAcknowledgementDigest = snapshot
                            .TerminalCleanupCompletion.DataHubAcknowledgementDigest,
                        CompletedAt = snapshot.TerminalCleanupCompletion
                            .CompletedAt,
                        AcceptedAt = snapshot.TerminalCleanupCompletion.AcceptedAt,
                    },
            },
        };
    }

    private static AttemptSnapshot FromStored(
        StoredSnapshot stored,
        string attemptHandle,
        ISensitiveValueProtector protector)
    {
        AttemptBinding? binding = stored.Binding is null
            ? null
            : FromStored(stored.Binding);
        if (binding is not null && binding.AttemptHandle != attemptHandle)
        {
            throw new InvalidDataException(
                "Persisted binding belongs to another attempt.");
        }

        PublicationReceipt? publication = stored.Publication is null
            ? null
            : new PublicationReceipt(
                FromStored(stored.Publication.Binding
                    ?? throw new InvalidDataException(
                        "Persisted publication binding is missing.")),
                stored.Publication.PublicationId,
                stored.Publication.BatchHandle,
                stored.Publication.ArtifactSetDigest,
                stored.Publication.PublishedAt);
        CleanupAuthorization? authorization = null;
        if (stored.CleanupAuthorization is StoredAuthorization source)
        {
            string purpose = CredentialPurpose(
                attemptHandle,
                source.AuthorizationId);
            string credential = protector.Unprotect(
                source.ProtectedCredential,
                purpose);
            authorization = new CleanupAuthorization(
                source.AuthorizationId,
                credential,
                FromStored(source.Binding
                    ?? throw new InvalidDataException(
                        "Persisted authorization binding is missing.")),
                source.PublicationId,
                source.BatchHandle,
                source.ArtifactSetDigest,
                source.IssuedAt,
                source.ExpiresAt);
        }

        LocalCleanupResult? result = stored.CleanupResult is null
            ? null
            : new LocalCleanupResult(
                stored.CleanupResult.AuthorizationId,
                FromStored(stored.CleanupResult.Binding
                    ?? throw new InvalidDataException(
                        "Persisted cleanup result binding is missing.")),
                stored.CleanupResult.PublicationId,
                stored.CleanupResult.BatchHandle,
                stored.CleanupResult.ArtifactSetDigest,
                stored.CleanupResult.Outcome,
                stored.CleanupResult.CompletedAt,
                stored.CleanupResult.EvidenceDigest);
        CleanupAcknowledgement? acknowledgement =
            stored.CleanupAcknowledgement is null
                ? null
                : new CleanupAcknowledgement(
                    stored.CleanupAcknowledgement.AcknowledgementId,
                    stored.CleanupAcknowledgement.RequestId,
                    stored.CleanupAcknowledgement.AuthorizationId,
                    FromStored(stored.CleanupAcknowledgement.Binding
                        ?? throw new InvalidDataException(
                            "Persisted acknowledgement binding is missing.")),
                    stored.CleanupAcknowledgement.PublicationId,
                    stored.CleanupAcknowledgement.BatchHandle,
                    stored.CleanupAcknowledgement.ArtifactSetDigest,
                    stored.CleanupAcknowledgement.CleanupEvidenceDigest,
                    stored.CleanupAcknowledgement.AcceptedAt);
        TerminalCleanupCompletion? terminalCompletion =
            stored.TerminalCleanupCompletion is null
                ? null
                : new TerminalCleanupCompletion(
                    stored.TerminalCleanupCompletion.TerminalState,
                    FromStored(stored.TerminalCleanupCompletion.Binding
                        ?? throw new InvalidDataException(
                            "Persisted terminal cleanup binding is missing.")),
                    stored.TerminalCleanupCompletion.JobHandle,
                    stored.TerminalCleanupCompletion.AuthorizationHandle,
                    stored.TerminalCleanupCompletion.AuthorizationDigest,
                    stored.TerminalCleanupCompletion.RequestId,
                    stored.TerminalCleanupCompletion.ReceiptHandle,
                    stored.TerminalCleanupCompletion.Outcome,
                    stored.TerminalCleanupCompletion.LocalEvidenceDigest,
                    stored.TerminalCleanupCompletion
                        .DataHubAcknowledgementDigest,
                    stored.TerminalCleanupCompletion.CompletedAt,
                    stored.TerminalCleanupCompletion.AcceptedAt);
        return new AttemptSnapshot(
            stored.State,
            binding,
            publication,
            authorization,
            result,
            acknowledgement,
            stored.CleanupAcknowledgementRequestId,
            terminalCompletion);
    }

    private static StoredBinding ToStored(AttemptBinding binding)
    {
        return new StoredBinding
        {
            NodeId = binding.NodeId,
            AttemptHandle = binding.AttemptHandle,
            LeaseEpoch = binding.LeaseEpoch,
            FencingTokenDigest = binding.FencingTokenDigest,
        };
    }

    private static AttemptBinding FromStored(StoredBinding stored)
    {
        return new AttemptBinding(
            stored.NodeId,
            stored.AttemptHandle,
            stored.LeaseEpoch,
            stored.FencingTokenDigest);
    }

    private static void RequireAbsent(params object?[] values)
    {
        if (values.Any(value => value is not null))
        {
            throw new InvalidDataException(
                "Attempt state contains evidence from a later lifecycle phase.");
        }
    }

    private static void RequireTerminalCompletionAbsent(
        TerminalCleanupCompletion? completion)
    {
        if (completion is not null)
        {
            throw new InvalidDataException(
                "Terminal cleanup completion appears before the completed state.");
        }
    }

    private static string CredentialPurpose(
        string attemptHandle,
        string authorizationId)
    {
        return "zhuoyu-bim-worker/cleanup-credential/v1/"
            + attemptHandle
            + "/"
            + authorizationId;
    }

    private static string IntegrityPurpose(string attemptHandle)
    {
        return "zhuoyu-bim-worker/snapshot-integrity/v1/" + attemptHandle;
    }

    private static void VerifyIntegrity(
        StoredEnvelope envelope,
        string attemptHandle,
        ISensitiveValueProtector protector)
    {
        string proof = !string.IsNullOrWhiteSpace(envelope.IntegrityProof)
            ? envelope.IntegrityProof
            : throw new InvalidDataException(
                "Attempt snapshot integrity proof is missing.");
        envelope.IntegrityProof = null;
        byte[] unsignedPayload = JsonSerializer.SerializeToUtf8Bytes(
            envelope,
            JsonOptions);
        string expected = Convert.ToHexString(SHA256.HashData(unsignedPayload))
            .ToLowerInvariant();
        string actual;
        try
        {
            actual = protector.Unprotect(proof, IntegrityPurpose(attemptHandle));
        }
        catch (Exception error)
        {
            throw new InvalidDataException(
                "Attempt snapshot integrity proof cannot be verified.",
                error);
        }

        byte[] expectedBytes = Encoding.UTF8.GetBytes(expected);
        byte[] actualBytes = Encoding.UTF8.GetBytes(actual);
        if (expectedBytes.Length != actualBytes.Length
            || !CryptographicOperations.FixedTimeEquals(
                expectedBytes,
                actualBytes))
        {
            throw new InvalidDataException(
                "Attempt snapshot integrity verification failed.");
        }
    }

    private static JsonSerializerOptions CreateJsonOptions()
    {
        var options = new JsonSerializerOptions
        {
            PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
            PropertyNameCaseInsensitive = false,
            UnmappedMemberHandling = JsonUnmappedMemberHandling.Disallow,
            MaxDepth = 16,
        };
        options.Converters.Add(
            new JsonStringEnumConverter(allowIntegerValues: false));
        return options;
    }

    private sealed class StoredEnvelope
    {
        public int SchemaVersion { get; init; }
        public long Revision { get; init; }
        public string AttemptHandle { get; init; } = string.Empty;
        public StoredSnapshot? Snapshot { get; init; }
        public string? IntegrityProof { get; set; }
    }

    private sealed class StoredSnapshot
    {
        public AttemptState State { get; init; }
        public StoredBinding? Binding { get; init; }
        public StoredPublication? Publication { get; init; }
        public StoredAuthorization? CleanupAuthorization { get; init; }
        public StoredCleanupResult? CleanupResult { get; init; }
        public StoredAcknowledgement? CleanupAcknowledgement { get; init; }
        public string? CleanupAcknowledgementRequestId { get; init; }
        public StoredTerminalCleanupCompletion? TerminalCleanupCompletion
        {
            get;
            init;
        }
    }

    private sealed class StoredBinding
    {
        public string NodeId { get; init; } = string.Empty;
        public string AttemptHandle { get; init; } = string.Empty;
        public long LeaseEpoch { get; init; }
        public string FencingTokenDigest { get; init; } = string.Empty;
    }

    private sealed class StoredPublication
    {
        public StoredBinding? Binding { get; init; }
        public string PublicationId { get; init; } = string.Empty;
        public string BatchHandle { get; init; } = string.Empty;
        public string ArtifactSetDigest { get; init; } = string.Empty;
        public DateTimeOffset PublishedAt { get; init; }
    }

    private sealed class StoredAuthorization
    {
        public string AuthorizationId { get; init; } = string.Empty;
        public string ProtectedCredential { get; init; } = string.Empty;
        public StoredBinding? Binding { get; init; }
        public string PublicationId { get; init; } = string.Empty;
        public string BatchHandle { get; init; } = string.Empty;
        public string ArtifactSetDigest { get; init; } = string.Empty;
        public DateTimeOffset IssuedAt { get; init; }
        public DateTimeOffset ExpiresAt { get; init; }
    }

    private sealed class StoredCleanupResult
    {
        public string AuthorizationId { get; init; } = string.Empty;
        public StoredBinding? Binding { get; init; }
        public string PublicationId { get; init; } = string.Empty;
        public string BatchHandle { get; init; } = string.Empty;
        public string ArtifactSetDigest { get; init; } = string.Empty;
        public LocalCleanupOutcome Outcome { get; init; }
        public DateTimeOffset CompletedAt { get; init; }
        public string EvidenceDigest { get; init; } = string.Empty;
    }

    private sealed class StoredAcknowledgement
    {
        public string AcknowledgementId { get; init; } = string.Empty;
        public string RequestId { get; init; } = string.Empty;
        public string AuthorizationId { get; init; } = string.Empty;
        public StoredBinding? Binding { get; init; }
        public string PublicationId { get; init; } = string.Empty;
        public string BatchHandle { get; init; } = string.Empty;
        public string ArtifactSetDigest { get; init; } = string.Empty;
        public string CleanupEvidenceDigest { get; init; } = string.Empty;
        public DateTimeOffset AcceptedAt { get; init; }
    }

    private sealed class StoredTerminalCleanupCompletion
    {
        public AttemptState TerminalState { get; init; }
        public StoredBinding? Binding { get; init; }
        public string JobHandle { get; init; } = string.Empty;
        public string AuthorizationHandle { get; init; } = string.Empty;
        public string AuthorizationDigest { get; init; } = string.Empty;
        public string RequestId { get; init; } = string.Empty;
        public string ReceiptHandle { get; init; } = string.Empty;
        public WorkerCleanupOutcome Outcome { get; init; }
        public string LocalEvidenceDigest { get; init; } = string.Empty;
        public string DataHubAcknowledgementDigest { get; init; } = string.Empty;
        public DateTimeOffset CompletedAt { get; init; }
        public DateTimeOffset AcceptedAt { get; init; }
    }
}
