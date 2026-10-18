using System.ComponentModel;
using System.Runtime.InteropServices;
using System.Runtime.Versioning;
using System.Security.AccessControl;
using System.Security.Cryptography;
using System.Security.Principal;

namespace Zhuoyu.Bim.WorkerNode.WindowsService;

internal enum HostAttemptStatePathKind
{
    Root,
    State,
    Temporary,
}

internal interface IHostAttemptStateFileSecurity
{
    void PreparePath(
        string rootDirectory,
        string path,
        HostAttemptStatePathKind kind);

    void ValidatePath(
        string rootDirectory,
        string path,
        HostAttemptStatePathKind kind);
}

internal static class HostAttemptStatePathGuard
{
    internal static void Validate(string rootDirectory, string path)
    {
        if (rootDirectory.StartsWith(@"\\", StringComparison.Ordinal)
            || rootDirectory.StartsWith("//", StringComparison.Ordinal)
            || path.StartsWith(@"\\", StringComparison.Ordinal)
            || path.StartsWith("//", StringComparison.Ordinal))
        {
            throw new InvalidDataException(
                "Host-attempt state must use a local path; UNC paths are forbidden.");
        }

        WorkspacePathGuard.RequireWithin(rootDirectory, path);
        WorkspacePathGuard.RejectExistingLinks(rootDirectory);
        WorkspacePathGuard.RejectExistingLinks(path);
    }
}

internal static class HostAttemptStateVolumeGuard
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
                "Production host-attempt state requires a ready fixed NTFS volume.");
        }
    }
}

internal interface IHostAttemptStateDurableAtomicFileSystem
{
    void WriteAndFlush(string temporaryPath, byte[] payload);

    void Commit(string temporaryPath, string destinationPath);

    byte[] ReadAllBytes(string path);
}

internal static class HostAttemptStateDurableFileOperations
{
    internal static void WriteAndFlush(string temporaryPath, byte[] payload)
    {
        using var output = new FileStream(
            temporaryPath,
            FileMode.Open,
            FileAccess.Write,
            FileShare.None,
            4096,
            FileOptions.WriteThrough);
        if (output.Length != 0)
        {
            throw new InvalidDataException(
                "The protected temporary host state file is not empty.");
        }
        output.Write(payload);
        output.Flush(flushToDisk: true);
    }

    internal static void RequireSameDirectory(
        string temporaryPath,
        string destinationPath)
    {
        string? temporaryDirectory = Path.GetDirectoryName(
            Path.GetFullPath(temporaryPath));
        string? destinationDirectory = Path.GetDirectoryName(
            Path.GetFullPath(destinationPath));
        if (temporaryDirectory is null
            || destinationDirectory is null
            || !StringComparer.OrdinalIgnoreCase.Equals(
                temporaryDirectory,
                destinationDirectory))
        {
            throw new InvalidDataException(
                "Durable host-state replacement must remain within one directory.");
        }
    }

    internal static void RequireCommittedState(
        string temporaryPath,
        string destinationPath)
    {
        if (File.Exists(temporaryPath) || !File.Exists(destinationPath))
        {
            throw new IOException(
                "Durable host-state replacement did not reach the expected state.");
        }
    }
}

internal sealed class PortableHostAttemptStateDurableAtomicFileSystem
    : IHostAttemptStateDurableAtomicFileSystem
{
    internal static PortableHostAttemptStateDurableAtomicFileSystem Instance { get; }
        = new();

    private PortableHostAttemptStateDurableAtomicFileSystem()
    {
    }

    public void WriteAndFlush(string temporaryPath, byte[] payload) =>
        HostAttemptStateDurableFileOperations.WriteAndFlush(
            temporaryPath,
            payload);

    public void Commit(string temporaryPath, string destinationPath)
    {
        HostAttemptStateDurableFileOperations.RequireSameDirectory(
            temporaryPath,
            destinationPath);
        File.Move(temporaryPath, destinationPath, overwrite: true);
        HostAttemptStateDurableFileOperations.RequireCommittedState(
            temporaryPath,
            destinationPath);
    }

    public byte[] ReadAllBytes(string path) => File.ReadAllBytes(path);
}

internal static class HostAttemptStateAtomicCommitPolicy
{
    private const uint MoveFileReplaceExisting = 0x00000001;
    private const uint MoveFileWriteThrough = 0x00000008;

    internal const uint WindowsReplacementFlags =
        MoveFileReplaceExisting | MoveFileWriteThrough;
}

[SupportedOSPlatform("windows")]
internal sealed class WindowsHostAttemptStateDurableAtomicFileSystem
    : IHostAttemptStateDurableAtomicFileSystem
{
    internal static WindowsHostAttemptStateDurableAtomicFileSystem Instance { get; }
        = new();

    private WindowsHostAttemptStateDurableAtomicFileSystem()
    {
    }

    public void WriteAndFlush(string temporaryPath, byte[] payload) =>
        HostAttemptStateDurableFileOperations.WriteAndFlush(
            temporaryPath,
            payload);

    public void Commit(string temporaryPath, string destinationPath)
    {
        HostAttemptStateDurableFileOperations.RequireSameDirectory(
            temporaryPath,
            destinationPath);
        if (!NativeMethods.MoveFileEx(
                temporaryPath,
                destinationPath,
                HostAttemptStateAtomicCommitPolicy.WindowsReplacementFlags))
        {
            throw new Win32Exception(Marshal.GetLastPInvokeError());
        }

        HostAttemptStateDurableFileOperations.RequireCommittedState(
            temporaryPath,
            destinationPath);
    }

    public byte[] ReadAllBytes(string path) => File.ReadAllBytes(path);

    private static class NativeMethods
    {
        [DllImport(
            "kernel32.dll",
            EntryPoint = "MoveFileExW",
            SetLastError = true,
            CharSet = CharSet.Unicode)]
        [return: MarshalAs(UnmanagedType.Bool)]
        internal static extern bool MoveFileEx(
            string existingPath,
            string newPath,
            uint flags);
    }
}

internal sealed class HostAttemptStateAtomicFileWriter
{
    private readonly string root;
    private readonly IHostAttemptStateFileSecurity security;
    private readonly IHostAttemptStateDurableAtomicFileSystem durableFileSystem;

    internal HostAttemptStateAtomicFileWriter(
        string rootDirectory,
        IHostAttemptStateFileSecurity security)
        : this(
            rootDirectory,
            security,
            OperatingSystem.IsWindows()
                ? WindowsHostAttemptStateDurableAtomicFileSystem.Instance
                : PortableHostAttemptStateDurableAtomicFileSystem.Instance)
    {
    }

    internal HostAttemptStateAtomicFileWriter(
        string rootDirectory,
        IHostAttemptStateFileSecurity security,
        IHostAttemptStateDurableAtomicFileSystem durableFileSystem)
    {
        root = Path.GetFullPath(rootDirectory);
        this.security = security
            ?? throw new ArgumentNullException(nameof(security));
        this.durableFileSystem = durableFileSystem
            ?? throw new ArgumentNullException(nameof(durableFileSystem));
    }

    internal void Write(string destination, byte[] payload)
    {
        ArgumentNullException.ThrowIfNull(payload);
        if (payload.Length == 0)
        {
            throw new ArgumentException(
                "Protected host-attempt state payload is required.",
                nameof(payload));
        }

        string temporary = destination
            + "."
            + Guid.NewGuid().ToString("N")
            + ".tmp";
        try
        {
            security.ValidatePath(
                root,
                root,
                HostAttemptStatePathKind.Root);
            security.PreparePath(
                root,
                temporary,
                HostAttemptStatePathKind.Temporary);
            security.ValidatePath(
                root,
                temporary,
                HostAttemptStatePathKind.Temporary);
            durableFileSystem.WriteAndFlush(temporary, payload);

            security.ValidatePath(
                root,
                temporary,
                HostAttemptStatePathKind.Temporary);
            security.ValidatePath(
                root,
                destination,
                HostAttemptStatePathKind.State);
            durableFileSystem.Commit(temporary, destination);

            security.PreparePath(
                root,
                destination,
                HostAttemptStatePathKind.State);
            security.ValidatePath(
                root,
                destination,
                HostAttemptStatePathKind.State);
            byte[] committed = durableFileSystem.ReadAllBytes(destination);
            try
            {
                if (committed.Length != payload.Length
                    || !CryptographicOperations.FixedTimeEquals(
                        committed,
                        payload))
                {
                    throw new InvalidDataException(
                        "Committed host-attempt state failed exact readback verification.");
                }
            }
            finally
            {
                CryptographicOperations.ZeroMemory(committed);
            }
        }
        finally
        {
            if (File.Exists(temporary))
            {
                security.ValidatePath(
                    root,
                    temporary,
                    HostAttemptStatePathKind.Temporary);
                File.Delete(temporary);
            }
        }
    }
}

internal sealed class PortableHostAttemptStateFileSecurity
    : IHostAttemptStateFileSecurity
{
    internal static PortableHostAttemptStateFileSecurity Instance { get; } = new();

    private PortableHostAttemptStateFileSecurity()
    {
    }

    public void PreparePath(
        string rootDirectory,
        string path,
        HostAttemptStatePathKind kind)
    {
        ValidateBoundary(rootDirectory, path);
        if (kind == HostAttemptStatePathKind.Root)
        {
            if (!Directory.Exists(path))
            {
                throw new DirectoryNotFoundException(
                    "The installer must pre-create the protected host-attempt state root.");
            }
        }

        if (OperatingSystem.IsWindows())
        {
            throw new InvalidOperationException(
                "Windows host-attempt state requires an explicit NTFS service-SID policy.");
        }

        if (kind == HostAttemptStatePathKind.Temporary)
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
            File.SetUnixFileMode(
                path,
                UnixFileMode.UserRead | UnixFileMode.UserWrite);
            return;
        }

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

    public void ValidatePath(
        string rootDirectory,
        string path,
        HostAttemptStatePathKind kind)
    {
        ValidateBoundary(rootDirectory, path);
        if (OperatingSystem.IsWindows())
        {
            throw new InvalidOperationException(
                "Windows host-attempt state requires an explicit NTFS service-SID policy.");
        }
    }

    private static void ValidateBoundary(string rootDirectory, string path)
        => HostAttemptStatePathGuard.Validate(rootDirectory, path);
}

[SupportedOSPlatform("windows")]
internal sealed class WindowsNtfsHostAttemptStateFileSecurity
    : IHostAttemptStateFileSecurity
{
    private readonly SecurityIdentifier serviceSid;

    public WindowsNtfsHostAttemptStateFileSecurity(string serviceSid)
    {
        if (!OperatingSystem.IsWindows())
        {
            throw new PlatformNotSupportedException(
                "NTFS host-attempt state security is available only on Windows.");
        }

        this.serviceSid = new SecurityIdentifier(
            WindowsNtfsAttemptWorkspaceSecurity.RequireWindowsServiceSid(
                serviceSid));
    }

    public void PreparePath(
        string rootDirectory,
        string path,
        HostAttemptStatePathKind kind)
    {
        ValidateBoundary(rootDirectory, path);
        RequireNtfs(rootDirectory);
        if (!Directory.Exists(rootDirectory))
        {
            throw new DirectoryNotFoundException(
                "The installer must pre-create the protected host-attempt state root.");
        }

        ValidateAcl(new DirectoryInfo(rootDirectory).GetAccessControl());
        if (kind == HostAttemptStatePathKind.Root)
        {
            return;
        }

        if (kind == HostAttemptStatePathKind.Temporary)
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

        if (Directory.Exists(path))
        {
            ApplyDirectoryAcl(path);
        }
        else if (File.Exists(path))
        {
            ApplyFileAcl(path);
        }
    }

    public void ValidatePath(
        string rootDirectory,
        string path,
        HostAttemptStatePathKind kind)
    {
        ValidateBoundary(rootDirectory, path);
        RequireNtfs(rootDirectory);
        if (!Directory.Exists(rootDirectory))
        {
            throw new DirectoryNotFoundException(
                "The protected host-attempt state root does not exist.");
        }

        ValidateAcl(new DirectoryInfo(rootDirectory).GetAccessControl());
        if (StringComparer.OrdinalIgnoreCase.Equals(
                Path.GetFullPath(rootDirectory),
                Path.GetFullPath(path)))
        {
            return;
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

    private static void ValidateBoundary(string rootDirectory, string path)
        => HostAttemptStatePathGuard.Validate(rootDirectory, path);

    private void ApplyDirectoryAcl(string path)
    {
        var security = new DirectorySecurity();
        security.SetOwner(serviceSid);
        security.SetAccessRuleProtection(isProtected: true, preserveInheritance: false);
        security.AddAccessRule(
            new FileSystemAccessRule(
                serviceSid,
                FileSystemRights.FullControl,
                InheritanceFlags.ContainerInherit | InheritanceFlags.ObjectInherit,
                PropagationFlags.None,
                AccessControlType.Allow));
        new DirectoryInfo(path).SetAccessControl(security);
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
                "Host-attempt state ACL inheritance or owner is unsafe.");
        }

        bool fullControl = false;
        AuthorizationRuleCollection rules = security.GetAccessRules(
            includeExplicit: true,
            includeInherited: true,
            targetType: typeof(SecurityIdentifier));
        foreach (FileSystemAccessRule rule in rules.Cast<FileSystemAccessRule>())
        {
            if (rule.IsInherited
                || !serviceSid.Equals(rule.IdentityReference)
                || rule.AccessControlType != AccessControlType.Allow)
            {
                throw new InvalidDataException(
                    "Host-attempt state ACL grants access outside the service SID.");
            }

            fullControl |= (rule.FileSystemRights & FileSystemRights.FullControl)
                == FileSystemRights.FullControl;
        }

        if (!fullControl)
        {
            throw new InvalidDataException(
                "Host-attempt state service SID lacks exclusive full control.");
        }
    }

    private static void RequireNtfs(string path)
    {
        string volumeRoot = Path.GetPathRoot(Path.GetFullPath(path))
            ?? throw new InvalidDataException(
                "Host-attempt state must be located on a local NTFS volume.");
        var drive = new DriveInfo(volumeRoot);
        bool isReady = drive.IsReady;
        HostAttemptStateVolumeGuard.RequireFixedNtfs(
            isReady,
            isReady ? drive.DriveFormat : string.Empty,
            drive.DriveType);
    }
}
