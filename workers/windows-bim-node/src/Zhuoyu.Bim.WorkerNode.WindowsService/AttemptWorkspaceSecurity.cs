using System.Runtime.Versioning;
using System.Security.AccessControl;
using System.Security.Principal;

namespace Zhuoyu.Bim.WorkerNode.WindowsService;

public enum AttemptWorkspacePathKind
{
    Root,
    AttemptDirectory,
    IdentityMarker,
}

public interface IAttemptWorkspaceSecurity
{
    void Prepare(
        string rootDirectory,
        string path,
        AttemptWorkspacePathKind kind);

    void Validate(
        string rootDirectory,
        string path,
        AttemptWorkspacePathKind kind);
}

internal sealed class PortableAttemptWorkspaceSecurity
    : IAttemptWorkspaceSecurity
{
    internal static PortableAttemptWorkspaceSecurity Instance { get; } = new();

    private PortableAttemptWorkspaceSecurity()
    {
    }

    public void Prepare(
        string rootDirectory,
        string path,
        AttemptWorkspacePathKind kind)
    {
        WorkspacePathGuard.RequireWithin(rootDirectory, path);
        WorkspacePathGuard.RejectExistingLinks(path);
        if (kind == AttemptWorkspacePathKind.Root)
        {
            Directory.CreateDirectory(path);
        }

        if (OperatingSystem.IsWindows())
        {
            throw new InvalidOperationException(
                "Windows attempt workspaces require an explicit NTFS service-SID security policy.");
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

    public void Validate(
        string rootDirectory,
        string path,
        AttemptWorkspacePathKind kind)
    {
        WorkspacePathGuard.RequireWithin(rootDirectory, path);
        WorkspacePathGuard.RejectExistingLinks(path);
        if (OperatingSystem.IsWindows())
        {
            throw new InvalidOperationException(
                "Windows attempt workspaces require an explicit NTFS service-SID security policy.");
        }
    }
}

[SupportedOSPlatform("windows")]
public sealed class WindowsNtfsAttemptWorkspaceSecurity
    : IAttemptWorkspaceSecurity
{
    private static readonly SecurityIdentifier AdministratorsSid =
        new(WellKnownSidType.BuiltinAdministratorsSid, domainSid: null);

    private readonly SecurityIdentifier serviceSid;

    public WindowsNtfsAttemptWorkspaceSecurity(string serviceSid)
    {
        if (!OperatingSystem.IsWindows())
        {
            throw new PlatformNotSupportedException(
                "NTFS workspace security is available only on Windows.");
        }

        this.serviceSid = new SecurityIdentifier(
            RequireWindowsServiceSid(serviceSid));
    }

    public void Prepare(
        string rootDirectory,
        string path,
        AttemptWorkspacePathKind kind)
    {
        WorkspacePathGuard.RequireWithin(rootDirectory, path);
        WorkspacePathGuard.RejectExistingLinks(path);
        RequireNtfs(rootDirectory);

        if (kind == AttemptWorkspacePathKind.Root && !Directory.Exists(path))
        {
            throw new DirectoryNotFoundException(
                "The installer must pre-create protected Windows workspace roots.");
        }

        if (Directory.Exists(path))
        {
            ApplyDirectoryAcl(path);
        }
        else if (File.Exists(path))
        {
            ApplyFileAcl(path);
        }
        else
        {
            throw new FileNotFoundException(
                "The workspace path disappeared before its ACL could be applied.",
                path);
        }

        Validate(rootDirectory, path, kind);
    }

    public void Validate(
        string rootDirectory,
        string path,
        AttemptWorkspacePathKind kind)
    {
        WorkspacePathGuard.RequireWithin(rootDirectory, path);
        WorkspacePathGuard.RejectExistingLinks(path);
        RequireNtfs(rootDirectory);
        if (Directory.Exists(path))
        {
            ValidateAcl(new DirectoryInfo(path).GetAccessControl());
            return;
        }

        if (File.Exists(path))
        {
            ValidateAcl(new FileInfo(path).GetAccessControl());
            return;
        }

        throw new FileNotFoundException(
            "The workspace path disappeared during its security validation.",
            path);
    }

    internal static string RequireWindowsServiceSid(string value)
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

    private void ApplyDirectoryAcl(string path)
    {
        var security = new DirectorySecurity();
        security.SetOwner(serviceSid);
        security.SetAccessRuleProtection(isProtected: true, preserveInheritance: false);
        AddFullControlRule(
            security,
            serviceSid,
            InheritanceFlags.ContainerInherit | InheritanceFlags.ObjectInherit);
        AddFullControlRule(
            security,
            AdministratorsSid,
            InheritanceFlags.ContainerInherit | InheritanceFlags.ObjectInherit);
        new DirectoryInfo(path).SetAccessControl(security);
    }

    private void ApplyFileAcl(string path)
    {
        var security = new FileSecurity();
        security.SetOwner(serviceSid);
        security.SetAccessRuleProtection(isProtected: true, preserveInheritance: false);
        AddFullControlRule(security, serviceSid, InheritanceFlags.None);
        AddFullControlRule(security, AdministratorsSid, InheritanceFlags.None);
        new FileInfo(path).SetAccessControl(security);
    }

    private static void AddFullControlRule(
        FileSystemSecurity security,
        SecurityIdentifier identity,
        InheritanceFlags inheritanceFlags) =>
        security.AddAccessRule(
            new FileSystemAccessRule(
                identity,
                FileSystemRights.FullControl,
                inheritanceFlags,
                PropagationFlags.None,
                AccessControlType.Allow));

    private void ValidateAcl(FileSystemSecurity security)
    {
        if (!security.AreAccessRulesProtected
            || !serviceSid.Equals(
                security.GetOwner(typeof(SecurityIdentifier))))
        {
            throw new InvalidDataException(
                "Attempt workspace ACL inheritance or owner is unsafe.");
        }

        bool serviceFullControl = false;
        bool administratorsFullControl = false;
        AuthorizationRuleCollection rules = security.GetAccessRules(
            includeExplicit: true,
            includeInherited: true,
            targetType: typeof(SecurityIdentifier));
        foreach (FileSystemAccessRule rule in rules.Cast<FileSystemAccessRule>())
        {
            if (rule.IsInherited
                || rule.AccessControlType != AccessControlType.Allow
                || rule.IdentityReference is not SecurityIdentifier identity
                || (!serviceSid.Equals(identity)
                    && !AdministratorsSid.Equals(identity)))
            {
                throw new InvalidDataException(
                    "Attempt workspace ACL grants access outside the service SID and local administrators.");
            }

            bool fullControl =
                (rule.FileSystemRights & FileSystemRights.FullControl)
                == FileSystemRights.FullControl;
            serviceFullControl |= serviceSid.Equals(identity) && fullControl;
            administratorsFullControl |=
                AdministratorsSid.Equals(identity) && fullControl;
        }

        if (!serviceFullControl || !administratorsFullControl)
        {
            throw new InvalidDataException(
                "Attempt workspace must grant exclusive full control to the service SID and local administrators.");
        }
    }

    private static void RequireNtfs(string path)
    {
        string volumeRoot = Path.GetPathRoot(Path.GetFullPath(path))
            ?? throw new InvalidDataException(
                "Attempt workspace must be located on a local NTFS volume.");
        var drive = new DriveInfo(volumeRoot);
        if (!drive.IsReady
            || !string.Equals(
                drive.DriveFormat,
                "NTFS",
                StringComparison.OrdinalIgnoreCase))
        {
            throw new InvalidDataException(
                "Production attempt workspace requires a local NTFS volume.");
        }
    }
}
