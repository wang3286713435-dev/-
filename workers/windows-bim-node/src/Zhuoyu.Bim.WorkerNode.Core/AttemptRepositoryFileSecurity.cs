using System.Runtime.Versioning;
using System.Security.AccessControl;
using System.Security.Principal;

namespace Zhuoyu.Bim.WorkerNode.Core;

internal enum AttemptRepositoryPathKind
{
    Root,
    Lock,
    Snapshot,
    RevisionHead,
    Identity,
    Temporary,
}

internal interface IAttemptRepositoryFileSecurity
{
    void PreparePath(
        string rootDirectory,
        string path,
        AttemptRepositoryPathKind kind);

    void ValidatePath(
        string rootDirectory,
        string path,
        AttemptRepositoryPathKind kind);
}

internal sealed class PortableAttemptRepositoryFileSecurity
    : IAttemptRepositoryFileSecurity
{
    public static PortableAttemptRepositoryFileSecurity Instance { get; } = new();

    private PortableAttemptRepositoryFileSecurity()
    {
    }

    public void PreparePath(
        string rootDirectory,
        string path,
        AttemptRepositoryPathKind kind)
    {
        AttemptRepositoryPathGuard.Validate(rootDirectory, path);
        if (kind == AttemptRepositoryPathKind.Root)
        {
            if (!Directory.Exists(path))
            {
                throw new DirectoryNotFoundException(
                    "The installer must pre-create the protected attempt repository root.");
            }
        }

        if (kind == AttemptRepositoryPathKind.Temporary)
        {
            using (new FileStream(
                       path,
                       FileMode.CreateNew,
                       FileAccess.Write,
                       FileShare.None,
                       bufferSize: 1,
                       FileOptions.WriteThrough))
            {
            }
        }

        if (kind == AttemptRepositoryPathKind.Lock && !File.Exists(path))
        {
            try
            {
                using (new FileStream(
                           path,
                           FileMode.CreateNew,
                           FileAccess.Write,
                           FileShare.None,
                           bufferSize: 1,
                           FileOptions.WriteThrough))
                {
                }
            }
            catch (IOException) when (File.Exists(path))
            {
                // Another repository instance won the lock-file creation race.
            }
        }

        if (!OperatingSystem.IsWindows())
        {
            if (Directory.Exists(path))
            {
                File.SetUnixFileMode(
                    path,
                    UnixFileMode.UserRead
                        | UnixFileMode.UserWrite
                        | UnixFileMode.UserExecute);
            }
            else if (File.Exists(path))
            {
                File.SetUnixFileMode(
                    path,
                    UnixFileMode.UserRead | UnixFileMode.UserWrite);
            }
        }
    }

    public void ValidatePath(
        string rootDirectory,
        string path,
        AttemptRepositoryPathKind kind)
    {
        AttemptRepositoryPathGuard.Validate(rootDirectory, path);
    }
}

internal static class AttemptRepositoryPathGuard
{
    public static string RequireWindowsServiceSid(string value)
    {
        if (string.IsNullOrWhiteSpace(value))
        {
            throw new ArgumentException(
                "Windows service SID is required.",
                nameof(value));
        }

        string[] parts = value.Split('-');
        bool serviceSid = parts.Length == 9
            && StringComparer.Ordinal.Equals(parts[3], "80");
        bool dedicatedLocalAccountSid = parts.Length == 8
            && StringComparer.Ordinal.Equals(parts[3], "21");
        if ((!serviceSid && !dedicatedLocalAccountSid)
            || !StringComparer.Ordinal.Equals(parts[0], "S")
            || !StringComparer.Ordinal.Equals(parts[1], "1")
            || !StringComparer.Ordinal.Equals(parts[2], "5")
            || parts.Skip(4).Any(
                part => !uint.TryParse(
                    part,
                    System.Globalization.NumberStyles.None,
                    System.Globalization.CultureInfo.InvariantCulture,
                    out _)))
        {
            throw new ArgumentException(
                "The account must be an NT SERVICE SID (S-1-5-80-...) or a dedicated local account SID (S-1-5-21-...).",
                nameof(value));
        }

        return value;
    }

    public static void RejectUnc(string path)
    {
        if (path.StartsWith(@"\\", StringComparison.Ordinal)
            || path.StartsWith("//", StringComparison.Ordinal))
        {
            throw new InvalidDataException(
                "Attempt repository must use a local path; UNC paths are forbidden.");
        }
    }

    public static void Validate(string rootDirectory, string path)
    {
        RejectUnc(rootDirectory);
        RejectUnc(path);
        string root = Path.TrimEndingDirectorySeparator(
            Path.GetFullPath(rootDirectory));
        string candidate = Path.GetFullPath(path);
        string relative = Path.GetRelativePath(root, candidate);
        if (Path.IsPathRooted(relative)
            || relative.Equals("..", StringComparison.Ordinal)
            || relative.StartsWith(".." + Path.DirectorySeparatorChar, StringComparison.Ordinal)
            || relative.StartsWith(".." + Path.AltDirectorySeparatorChar, StringComparison.Ordinal))
        {
            throw new InvalidDataException(
                "Attempt repository path escaped its protected local root.");
        }

        RejectExistingReparseComponents(candidate);
    }

    private static void RejectExistingReparseComponents(string fullPath)
    {
        string root = Path.GetPathRoot(fullPath)
            ?? throw new InvalidDataException(
                "Attempt repository path must be rooted on a local volume.");
        string current = root;
        foreach (string segment in fullPath[root.Length..].Split(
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
                    "Attempt repository paths cannot contain symlinks, junctions, or reparse points.");
            }
        }
    }
}

internal static class AttemptRepositoryVolumeGuard
{
    internal static void RequireFixedNtfs(
        bool isReady,
        string driveFormat,
        DriveType driveType)
    {
        if (!isReady
            || driveType != DriveType.Fixed
            || !string.Equals(
                driveFormat,
                "NTFS",
                StringComparison.OrdinalIgnoreCase))
        {
            throw new InvalidDataException(
                "Production attempt repository requires a ready fixed NTFS volume.");
        }
    }
}

[SupportedOSPlatform("windows")]
internal sealed class WindowsNtfsAttemptRepositoryFileSecurity
    : IAttemptRepositoryFileSecurity
{
    private readonly SecurityIdentifier serviceSid;

    public WindowsNtfsAttemptRepositoryFileSecurity(string serviceSid)
    {
        if (!OperatingSystem.IsWindows())
        {
            throw new PlatformNotSupportedException(
                "NTFS attempt repository security is available only on Windows.");
        }

        this.serviceSid = new SecurityIdentifier(
            AttemptRepositoryPathGuard.RequireWindowsServiceSid(serviceSid));
    }

    public void PreparePath(
        string rootDirectory,
        string path,
        AttemptRepositoryPathKind kind)
    {
        AttemptRepositoryPathGuard.Validate(rootDirectory, path);
        RequireNtfs(rootDirectory);
        if (!Directory.Exists(rootDirectory))
        {
            throw new DirectoryNotFoundException(
                "The installer must pre-create the protected attempt repository root.");
        }

        ValidateAcl(new DirectoryInfo(rootDirectory).GetAccessControl());
        if (kind == AttemptRepositoryPathKind.Root) return;

        if (kind == AttemptRepositoryPathKind.Temporary)
        {
            using (new FileStream(
                       path,
                       FileMode.CreateNew,
                       FileAccess.Write,
                       FileShare.None,
                       bufferSize: 1,
                       FileOptions.WriteThrough))
            {
            }
            ApplyFileAcl(path);
            ValidateAcl(new FileInfo(path).GetAccessControl());
            return;
        }

        if (kind == AttemptRepositoryPathKind.Lock && !File.Exists(path))
        {
            bool created = false;
            try
            {
                using (new FileStream(
                           path,
                           FileMode.CreateNew,
                           FileAccess.Write,
                           FileShare.None,
                           bufferSize: 1,
                           FileOptions.WriteThrough))
                {
                }
                created = true;
            }
            catch (IOException) when (File.Exists(path))
            {
                // Another repository instance won the lock-file creation race.
            }

            if (created)
            {
                ApplyFileAcl(path);
            }
        }

        if (Directory.Exists(path))
        {
            ValidateAcl(new DirectoryInfo(path).GetAccessControl());
        }
        else if (File.Exists(path))
        {
            ValidateAcl(new FileInfo(path).GetAccessControl());
        }
    }

    public void ValidatePath(
        string rootDirectory,
        string path,
        AttemptRepositoryPathKind kind)
    {
        AttemptRepositoryPathGuard.Validate(rootDirectory, path);
        RequireNtfs(rootDirectory);
        if (Directory.Exists(path))
        {
            ValidateAcl(new DirectoryInfo(path).GetAccessControl());
        }
        else if (File.Exists(path))
        {
            ValidateAcl(new FileInfo(path).GetAccessControl());
        }
    }

    private void ApplyFileAcl(string path)
    {
        var security = new FileSecurity();
        security.SetOwner(serviceSid);
        security.SetAccessRuleProtection(isProtected: true, preserveInheritance: false);
        security.AddAccessRule(
            new FileSystemAccessRule(
                serviceSid,
                FileSystemRights.FullControl,
                AccessControlType.Allow));
        new FileInfo(path).SetAccessControl(security);
    }

    private void ValidateAcl(FileSystemSecurity security)
    {
        if (!security.AreAccessRulesProtected
            || !serviceSid.Equals(
                security.GetOwner(typeof(SecurityIdentifier))))
        {
            throw new InvalidDataException(
                "Attempt repository ACL inheritance or owner is unsafe.");
        }

        AuthorizationRuleCollection rules = security.GetAccessRules(
            includeExplicit: true,
            includeInherited: true,
            targetType: typeof(SecurityIdentifier));
        bool fullControl = false;
        foreach (FileSystemAccessRule rule in rules.Cast<FileSystemAccessRule>())
        {
            if (rule.IsInherited
                || !serviceSid.Equals(rule.IdentityReference)
                || rule.AccessControlType != AccessControlType.Allow)
            {
                throw new InvalidDataException(
                    "Attempt repository ACL grants access outside the service SID.");
            }

            fullControl |= (rule.FileSystemRights & FileSystemRights.FullControl)
                == FileSystemRights.FullControl;
        }

        if (!fullControl)
        {
            throw new InvalidDataException(
                "Attempt repository service SID lacks exclusive full control.");
        }
    }

    private static void RequireNtfs(string path)
    {
        string volumeRoot = Path.GetPathRoot(Path.GetFullPath(path))
            ?? throw new InvalidDataException(
                "Attempt repository must be located on a local NTFS volume.");
        var drive = new DriveInfo(volumeRoot);
        bool isReady = drive.IsReady;
        AttemptRepositoryVolumeGuard.RequireFixedNtfs(
            isReady,
            isReady ? drive.DriveFormat : string.Empty,
            drive.DriveType);
    }
}
