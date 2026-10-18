using System.Text.Json;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;

namespace Zhuoyu.Bim.WorkerNode.WindowsService;

public sealed partial record AttemptWorkspaceIdentity
{
    public AttemptWorkspaceIdentity(
        string nodeId,
        string attemptHandle,
        string jobHandle,
        long leaseEpoch,
        string fencingTokenDigest,
        string sourceHandle,
        string sourceBindingDigest,
        string sourceSha256)
    {
        NodeId = RequireHandle(nodeId, "bimnode_", nameof(nodeId));
        AttemptHandle = RequireHandle(
            attemptHandle,
            "bimattempt_",
            nameof(attemptHandle));
        JobHandle = RequireHandle(jobHandle, "bimjob_", nameof(jobHandle));
        if (leaseEpoch < 1)
        {
            throw new ArgumentOutOfRangeException(
                nameof(leaseEpoch),
                "LeaseEpoch must be positive.");
        }
        LeaseEpoch = leaseEpoch;
        FencingTokenDigest = RequireDigest(
            fencingTokenDigest,
            nameof(fencingTokenDigest));
        SourceHandle = RequireHandle(
            sourceHandle,
            "bimsource_",
            nameof(sourceHandle));
        SourceBindingDigest = RequireDigest(
            sourceBindingDigest,
            nameof(sourceBindingDigest));
        SourceSha256 = RequireDigest(sourceSha256, nameof(sourceSha256));
    }

    public string NodeId { get; }

    public string AttemptHandle { get; }

    public string JobHandle { get; }

    public long LeaseEpoch { get; }

    public string FencingTokenDigest { get; }

    public string SourceHandle { get; }

    public string SourceBindingDigest { get; }

    public string SourceSha256 { get; }

    private static string RequireHandle(
        string value,
        string prefix,
        string parameterName)
    {
        if (!value.StartsWith(prefix, StringComparison.Ordinal)
            || !DigestRegex().IsMatch(value.AsSpan(prefix.Length)))
        {
            throw new ArgumentException(
                $"{parameterName} must be an opaque {prefix} handle.",
                parameterName);
        }

        return value;
    }

    private static string RequireDigest(string value, string parameterName)
    {
        if (!DigestRegex().IsMatch(value))
        {
            throw new ArgumentException(
                $"{parameterName} must be a lowercase SHA-256 digest.",
                parameterName);
        }

        return value;
    }

    [GeneratedRegex("^[0-9a-f]{64}$", RegexOptions.CultureInvariant)]
    private static partial Regex DigestRegex();
}

public sealed record AttemptWorkspaceLease(
    AttemptWorkspaceIdentity Identity,
    string DirectoryPath,
    string IdentityMarkerPath);

public sealed record QuarantinedAttemptWorkspace(
    AttemptWorkspaceIdentity Identity,
    string DirectoryPath,
    string IdentityMarkerPath);

public sealed class WindowsAttemptWorkspace
{
    private const string IdentityMarkerName = ".attempt-identity.json";
    private const int MaximumIdentityMarkerBytes = 4096;

    private static readonly JsonSerializerOptions MarkerJson = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        PropertyNameCaseInsensitive = false,
        UnmappedMemberHandling = JsonUnmappedMemberHandling.Disallow,
        MaxDepth = 4,
    };

    private readonly string workspaceRoot;
    private readonly string quarantineRoot;
    private readonly IAttemptWorkspaceSecurity security;

    internal string QuarantineRootPath => quarantineRoot;

    public WindowsAttemptWorkspace(string workspaceRoot, string quarantineRoot)
        : this(
            workspaceRoot,
            quarantineRoot,
            PortableAttemptWorkspaceSecurity.Instance)
    {
    }

    public WindowsAttemptWorkspace(
        string workspaceRoot,
        string quarantineRoot,
        IAttemptWorkspaceSecurity security)
    {
        (this.workspaceRoot, this.quarantineRoot) =
            WorkerNodeOptions.ValidateWorkspaceRoots(
                workspaceRoot,
                quarantineRoot);
        this.security = security
            ?? throw new ArgumentNullException(nameof(security));
    }

    public static WindowsAttemptWorkspace CreateForWindowsService(
        string workspaceRoot,
        string quarantineRoot,
        string serviceSid)
    {
        var security = new WindowsNtfsAttemptWorkspaceSecurity(serviceSid);
        var workspace = new WindowsAttemptWorkspace(
            workspaceRoot,
            quarantineRoot,
            security);
        workspace.PrepareAndValidateRoot(workspace.workspaceRoot);
        workspace.PrepareAndValidateRoot(workspace.quarantineRoot);
        return workspace;
    }

    public AttemptWorkspaceLease Create(AttemptWorkspaceIdentity identity)
    {
        ArgumentNullException.ThrowIfNull(identity);
        WorkspacePathGuard.RejectExistingLinks(workspaceRoot);
        WorkspacePathGuard.RejectExistingLinks(quarantineRoot);
        PrepareAndValidateRoot(workspaceRoot);
        PrepareAndValidateRoot(quarantineRoot);

        string directoryPath = Path.Combine(
            workspaceRoot,
            identity.AttemptHandle);
        WorkspacePathGuard.RequireWithin(workspaceRoot, directoryPath);
        if (Directory.Exists(directoryPath))
        {
            return ValidateExisting(identity, directoryPath);
        }

        Directory.CreateDirectory(directoryPath);
        security.Prepare(
            workspaceRoot,
            directoryPath,
            AttemptWorkspacePathKind.AttemptDirectory);
        security.Validate(
            workspaceRoot,
            directoryPath,
            AttemptWorkspacePathKind.AttemptDirectory);
        string markerPath = Path.Combine(directoryPath, IdentityMarkerName);
        WriteMarkerAtomically(markerPath, identity);
        return new AttemptWorkspaceLease(identity, directoryPath, markerPath);
    }

    public QuarantinedAttemptWorkspace Quarantine(AttemptWorkspaceLease lease)
    {
        ArgumentNullException.ThrowIfNull(lease);
        string expectedActivePath = Path.Combine(
            workspaceRoot,
            lease.Identity.AttemptHandle);
        string expectedMarkerPath = Path.Combine(
            expectedActivePath,
            IdentityMarkerName);
        if (!StringComparer.OrdinalIgnoreCase.Equals(
                Path.GetFullPath(lease.DirectoryPath),
                Path.GetFullPath(expectedActivePath))
            || !StringComparer.OrdinalIgnoreCase.Equals(
                Path.GetFullPath(lease.IdentityMarkerPath),
                Path.GetFullPath(expectedMarkerPath)))
        {
            throw new InvalidDataException(
                "Attempt workspace lease escaped its configured active root.");
        }

        string quarantinePath = Path.Combine(
            quarantineRoot,
            lease.Identity.AttemptHandle);
        WorkspacePathGuard.RequireWithin(quarantineRoot, quarantinePath);
        if (Directory.Exists(quarantinePath))
        {
            AttemptWorkspaceLease existing = ValidateExisting(
                lease.Identity,
                quarantinePath);
            if (Directory.Exists(expectedActivePath))
            {
                throw new IOException(
                    "Attempt exists in both active and quarantine roots.");
            }

            return new QuarantinedAttemptWorkspace(
                existing.Identity,
                existing.DirectoryPath,
                existing.IdentityMarkerPath);
        }

        if (!Directory.Exists(expectedActivePath))
        {
            throw new DirectoryNotFoundException(
                "Attempt workspace does not exist in active or quarantine roots.");
        }

        ValidateExisting(lease.Identity, expectedActivePath);
        security.Validate(
            workspaceRoot,
            expectedActivePath,
            AttemptWorkspacePathKind.AttemptDirectory);
        security.Validate(
            workspaceRoot,
            expectedMarkerPath,
            AttemptWorkspacePathKind.IdentityMarker);
        security.Validate(
            quarantineRoot,
            quarantineRoot,
            AttemptWorkspacePathKind.Root);

        Directory.Move(expectedActivePath, quarantinePath);
        string quarantineMarker = Path.Combine(
            quarantinePath,
            IdentityMarkerName);
        security.Validate(
            quarantineRoot,
            quarantinePath,
            AttemptWorkspacePathKind.AttemptDirectory);
        security.Validate(
            quarantineRoot,
            quarantineMarker,
            AttemptWorkspacePathKind.IdentityMarker);
        return new QuarantinedAttemptWorkspace(
            lease.Identity,
            quarantinePath,
            quarantineMarker);
    }

    public AttemptWorkspaceLease Restore(
        QuarantinedAttemptWorkspace quarantined)
    {
        ArgumentNullException.ThrowIfNull(quarantined);
        WorkspacePathGuard.RejectExistingLinks(workspaceRoot);
        WorkspacePathGuard.RejectExistingLinks(quarantineRoot);
        PrepareAndValidateRoot(workspaceRoot);
        PrepareAndValidateRoot(quarantineRoot);

        string expectedQuarantinePath = Path.Combine(
            quarantineRoot,
            quarantined.Identity.AttemptHandle);
        string expectedQuarantineMarker = Path.Combine(
            expectedQuarantinePath,
            IdentityMarkerName);
        if (!StringComparer.OrdinalIgnoreCase.Equals(
                Path.GetFullPath(quarantined.DirectoryPath),
                Path.GetFullPath(expectedQuarantinePath))
            || !StringComparer.OrdinalIgnoreCase.Equals(
                Path.GetFullPath(quarantined.IdentityMarkerPath),
                Path.GetFullPath(expectedQuarantineMarker)))
        {
            throw new InvalidDataException(
                "Quarantined attempt workspace escaped its configured root.");
        }

        string activePath = Path.Combine(
            workspaceRoot,
            quarantined.Identity.AttemptHandle);
        WorkspacePathGuard.RequireWithin(workspaceRoot, activePath);
        if (Directory.Exists(activePath))
        {
            throw new IOException(
                "Attempt exists in both active and quarantine roots.");
        }
        if (!Directory.Exists(expectedQuarantinePath))
        {
            throw new DirectoryNotFoundException(
                "Quarantined attempt workspace does not exist.");
        }

        _ = ValidateExisting(
            quarantined.Identity,
            expectedQuarantinePath);
        Directory.Move(expectedQuarantinePath, activePath);
        return ValidateExisting(quarantined.Identity, activePath);
    }

    public IReadOnlyList<AttemptWorkspaceLease> DiscoverActive() =>
        Discover(workspaceRoot)
            .Select(value => new AttemptWorkspaceLease(
                value.Identity,
                value.DirectoryPath,
                value.IdentityMarkerPath))
            .ToArray();

    public IReadOnlyList<QuarantinedAttemptWorkspace> DiscoverQuarantined() =>
        Discover(quarantineRoot)
            .Select(value => new QuarantinedAttemptWorkspace(
                value.Identity,
                value.DirectoryPath,
                value.IdentityMarkerPath))
            .ToArray();

    private IReadOnlyList<AttemptWorkspaceLease> Discover(string rootDirectory)
    {
        PrepareAndValidateRoot(rootDirectory);
        WorkspacePathGuard.RejectExistingLinks(rootDirectory);
        var discovered = new List<AttemptWorkspaceLease>();
        foreach (string entry in Directory.EnumerateFileSystemEntries(rootDirectory)
                     .Order(StringComparer.Ordinal))
        {
            if (!Directory.Exists(entry)
                || !StringComparer.Ordinal.Equals(
                    Path.GetDirectoryName(entry),
                    rootDirectory))
            {
                throw new InvalidDataException(
                    "Attempt workspace root contains an unknown entry.");
            }

            string markerPath = Path.Combine(entry, IdentityMarkerName);
            if (!File.Exists(markerPath))
            {
                throw new InvalidDataException(
                    "Attempt workspace root contains an unknown directory.");
            }

            AttemptWorkspaceIdentity identity = ReadIdentity(markerPath);
            if (!StringComparer.Ordinal.Equals(
                    Path.GetFileName(entry),
                    identity.AttemptHandle))
            {
                throw new InvalidDataException(
                    "Attempt workspace directory does not match its identity marker.");
            }

            discovered.Add(ValidateExisting(identity, entry));
        }

        return discovered.AsReadOnly();
    }

    private void PrepareAndValidateRoot(string path)
    {
        security.Prepare(path, path, AttemptWorkspacePathKind.Root);
        security.Validate(path, path, AttemptWorkspacePathKind.Root);
    }

    private void WriteMarkerAtomically(
        string markerPath,
        AttemptWorkspaceIdentity identity)
    {
        string temporaryPath = markerPath + ".tmp-" + Guid.NewGuid().ToString("N");
        try
        {
            byte[] content = JsonSerializer.SerializeToUtf8Bytes(identity, MarkerJson);
            using (var stream = new FileStream(
                       temporaryPath,
                       FileMode.CreateNew,
                       FileAccess.Write,
                       FileShare.None,
                       bufferSize: 4096,
                       FileOptions.WriteThrough))
            {
                stream.Write(content);
                stream.Flush(flushToDisk: true);
            }

            security.Prepare(
                workspaceRoot,
                temporaryPath,
                AttemptWorkspacePathKind.IdentityMarker);
            File.Move(temporaryPath, markerPath, overwrite: false);
            security.Prepare(
                workspaceRoot,
                markerPath,
                AttemptWorkspacePathKind.IdentityMarker);
            security.Validate(
                workspaceRoot,
                markerPath,
                AttemptWorkspacePathKind.IdentityMarker);
        }
        finally
        {
            if (File.Exists(temporaryPath))
            {
                File.Delete(temporaryPath);
            }
        }
    }

    private AttemptWorkspaceLease ValidateExisting(
        AttemptWorkspaceIdentity identity,
        string directoryPath)
    {
        WorkspacePathGuard.RejectExistingLinks(directoryPath);
        WorkspacePathGuard.RejectLinksRecursively(directoryPath);
        string markerPath = Path.Combine(directoryPath, IdentityMarkerName);
        if (!File.Exists(markerPath))
        {
            throw new InvalidDataException(
                "Existing attempt workspace has no identity marker.");
        }

        string securityRoot = WorkspacePathGuard.IsWithin(
            workspaceRoot,
            directoryPath)
            ? workspaceRoot
            : quarantineRoot;
        security.Validate(
            securityRoot,
            directoryPath,
            AttemptWorkspacePathKind.AttemptDirectory);
        security.Validate(
            securityRoot,
            markerPath,
            AttemptWorkspacePathKind.IdentityMarker);

        long markerLength = new FileInfo(markerPath).Length;
        if (markerLength is <= 0 or > MaximumIdentityMarkerBytes)
        {
            throw new InvalidDataException(
                "Attempt workspace identity marker size is invalid.");
        }

        AttemptWorkspaceIdentity persisted = ReadIdentity(markerPath);
        if (persisted != identity)
        {
            throw new InvalidDataException(
                "Attempt workspace identity marker does not match the claim.");
        }

        return new AttemptWorkspaceLease(identity, directoryPath, markerPath);
    }

    private static AttemptWorkspaceIdentity ReadIdentity(string markerPath)
    {
        try
        {
            return JsonSerializer.Deserialize<AttemptWorkspaceIdentity>(
                    ReadBoundedMarker(markerPath),
                    MarkerJson)
                ?? throw new InvalidDataException(
                    "Attempt workspace identity marker is empty.");
        }
        catch (JsonException error)
        {
            throw new InvalidDataException(
                "Attempt workspace identity marker is invalid.",
                error);
        }
    }

    private static byte[] ReadBoundedMarker(string markerPath)
    {
        using var stream = new FileStream(
            markerPath,
            FileMode.Open,
            FileAccess.Read,
            FileShare.Read,
            bufferSize: 4096,
            FileOptions.SequentialScan);
        if (stream.Length is <= 0 or > MaximumIdentityMarkerBytes)
        {
            throw new InvalidDataException(
                "Attempt workspace identity marker size is invalid.");
        }

        var content = new byte[checked((int)stream.Length)];
        stream.ReadExactly(content);
        return content;
    }
}

internal static class WorkspacePathGuard
{
    internal static bool IsWithin(string rootDirectory, string candidatePath)
    {
        string root = Path.TrimEndingDirectorySeparator(
            Path.GetFullPath(rootDirectory));
        string candidate = Path.GetFullPath(candidatePath);
        string relative = Path.GetRelativePath(root, candidate);
        return !Path.IsPathRooted(relative)
            && !StringComparer.Ordinal.Equals(relative, "..")
            && !relative.StartsWith(
                ".." + Path.DirectorySeparatorChar,
                StringComparison.Ordinal)
            && !relative.StartsWith(
                ".." + Path.AltDirectorySeparatorChar,
                StringComparison.Ordinal);
    }

    internal static void RequireWithin(string rootDirectory, string candidatePath)
    {
        if (!IsWithin(rootDirectory, candidatePath))
        {
            throw new InvalidDataException(
                "Attempt workspace path escaped its configured root.");
        }
    }

    internal static void RejectExistingLinks(string path)
    {
        string fullPath = Path.GetFullPath(path);
        string pathRoot = Path.GetPathRoot(fullPath)
            ?? throw new InvalidDataException(
                "Attempt workspace must be rooted on a local volume.");
        string current = pathRoot;
        foreach (string segment in fullPath[pathRoot.Length..].Split(
                     [Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar],
                     StringSplitOptions.RemoveEmptyEntries))
        {
            current = Path.Combine(current, segment);
            if (!Directory.Exists(current) && !File.Exists(current))
            {
                continue;
            }

            FileAttributes attributes = File.GetAttributes(current);
            if ((attributes & FileAttributes.ReparsePoint) != 0)
            {
                throw new InvalidDataException(
                    "Attempt workspace paths cannot contain symbolic links, junctions, or reparse points.");
            }
        }
    }

    internal static void RejectLinksRecursively(string rootDirectory)
    {
        var pending = new Stack<string>();
        pending.Push(rootDirectory);
        while (pending.Count > 0)
        {
            string directory = pending.Pop();
            foreach (string entry in Directory.EnumerateFileSystemEntries(directory))
            {
                FileAttributes attributes = File.GetAttributes(entry);
                if ((attributes & FileAttributes.ReparsePoint) != 0)
                {
                    throw new InvalidDataException(
                        "Attempt workspace cannot contain symbolic links, junctions, or reparse points.");
                }

                if ((attributes & FileAttributes.Directory) != 0)
                {
                    pending.Push(entry);
                }
            }
        }
    }
}
