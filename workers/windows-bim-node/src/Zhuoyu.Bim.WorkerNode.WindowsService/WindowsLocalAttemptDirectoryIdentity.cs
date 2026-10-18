using System.ComponentModel;
using System.Runtime.InteropServices;
using System.Runtime.Versioning;
using Microsoft.Win32.SafeHandles;

namespace Zhuoyu.Bim.WorkerNode.WindowsService;

internal readonly record struct WindowsLocalAttemptDirectoryIdentity(
    uint VolumeSerialNumber,
    ulong FileId);

internal readonly record struct WindowsLocalAttemptDirectoryLeaseIdentity(
    WindowsLocalAttemptDirectoryIdentity QuarantineRootIdentity,
    WindowsLocalAttemptDirectoryIdentity DirectoryIdentity);

internal interface IWindowsLocalAttemptDirectoryLease : IDisposable
{
    WindowsLocalAttemptDirectoryLeaseIdentity ReadIdentity();

    void DeleteRecursively();
}

internal interface IWindowsLocalAttemptRootLease : IDisposable
{
    WindowsLocalAttemptDirectoryIdentity ReadIdentity();

    bool ChildExists(string directoryPath);
}

internal interface IWindowsLocalAttemptDirectoryLeaseFactory
{
    IWindowsLocalAttemptDirectoryLease Acquire(
        string quarantineRootPath,
        string directoryPath);

    IWindowsLocalAttemptRootLease AcquireRoot(string quarantineRootPath);
}

internal static class WindowsLocalAttemptDirectoryLeaseFactory
{
    internal static IWindowsLocalAttemptDirectoryLeaseFactory Create() =>
        OperatingSystem.IsWindows()
            ? WindowsNtfsLocalAttemptDirectoryLeaseFactory.Instance
            : UnsupportedLocalAttemptDirectoryLeaseFactory.Instance;

    private sealed class UnsupportedLocalAttemptDirectoryLeaseFactory
        : IWindowsLocalAttemptDirectoryLeaseFactory
    {
        internal static UnsupportedLocalAttemptDirectoryLeaseFactory Instance
        { get; } = new();

        public IWindowsLocalAttemptDirectoryLease Acquire(
            string quarantineRootPath,
            string directoryPath) => throw new PlatformNotSupportedException(
            "Receipt-bound local deletion leases require Windows NTFS.");

        public IWindowsLocalAttemptRootLease AcquireRoot(
            string quarantineRootPath) => throw new PlatformNotSupportedException(
            "Receipt-bound local deletion leases require Windows NTFS.");
    }
}

[SupportedOSPlatform("windows")]
internal sealed class WindowsNtfsLocalAttemptDirectoryLeaseFactory
    : IWindowsLocalAttemptDirectoryLeaseFactory
{
    internal static WindowsNtfsLocalAttemptDirectoryLeaseFactory Instance
    { get; } = new();

    private WindowsNtfsLocalAttemptDirectoryLeaseFactory()
    {
    }

    public IWindowsLocalAttemptDirectoryLease Acquire(
        string quarantineRootPath,
        string directoryPath)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(quarantineRootPath);
        ArgumentException.ThrowIfNullOrWhiteSpace(directoryPath);
        string root = Path.TrimEndingDirectorySeparator(
            Path.GetFullPath(quarantineRootPath));
        string directory = Path.TrimEndingDirectorySeparator(
            Path.GetFullPath(directoryPath));
        string? parent = Path.GetDirectoryName(directory);
        if (parent is null
            || !StringComparer.OrdinalIgnoreCase.Equals(
                Path.TrimEndingDirectorySeparator(Path.GetFullPath(parent)),
                root))
        {
            throw new InvalidDataException(
                "Receipt-bound local deletion must target one direct quarantine child.");
        }

        RequireFixedNtfs(root);
        WorkspacePathGuard.RejectExistingLinks(root);
        WorkspacePathGuard.RejectExistingLinks(directory);
        SafeFileHandle rootHandle = OpenDirectory(root);
        try
        {
            WindowsLocalAttemptDirectoryIdentity rootIdentity = ReadDirectoryIdentity(
                rootHandle);
            SafeFileHandle directoryHandle = OpenDirectory(directory);
            try
            {
                WindowsLocalAttemptDirectoryIdentity directoryIdentity =
                    ReadDirectoryIdentity(directoryHandle);
                if (rootIdentity.VolumeSerialNumber
                    != directoryIdentity.VolumeSerialNumber)
                {
                    throw new InvalidDataException(
                        "The quarantine root and attempt directory are not on one NTFS volume.");
                }

                return new WindowsNtfsLocalAttemptDirectoryLease(
                    root,
                    directory,
                    rootHandle,
                    directoryHandle,
                    new WindowsLocalAttemptDirectoryLeaseIdentity(
                        rootIdentity,
                        directoryIdentity));
            }
            catch
            {
                directoryHandle.Dispose();
                throw;
            }
        }
        catch
        {
            rootHandle.Dispose();
            throw;
        }
    }

    public IWindowsLocalAttemptRootLease AcquireRoot(string quarantineRootPath)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(quarantineRootPath);
        string root = Path.TrimEndingDirectorySeparator(
            Path.GetFullPath(quarantineRootPath));
        RequireFixedNtfs(root);
        WorkspacePathGuard.RejectExistingLinks(root);
        SafeFileHandle rootHandle = OpenDirectory(root);
        try
        {
            return new WindowsNtfsLocalAttemptRootLease(
                root,
                rootHandle,
                ReadDirectoryIdentity(rootHandle));
        }
        catch
        {
            rootHandle.Dispose();
            throw;
        }
    }

    private static SafeFileHandle OpenDirectory(string path)
    {
        SafeFileHandle handle = NativeMethods.CreateFile(
            path,
            NativeMethods.Delete
                | NativeMethods.FileListDirectory
                | NativeMethods.FileReadAttributes
                | NativeMethods.Synchronize,
            NativeMethods.FileShareRead | NativeMethods.FileShareWrite,
            IntPtr.Zero,
            NativeMethods.OpenExisting,
            NativeMethods.FileFlagBackupSemantics
                | NativeMethods.FileFlagOpenReparsePoint,
            IntPtr.Zero);
        if (handle.IsInvalid)
        {
            int error = Marshal.GetLastPInvokeError();
            handle.Dispose();
            throw new Win32Exception(error);
        }
        return handle;
    }

    private static WindowsLocalAttemptDirectoryIdentity ReadDirectoryIdentity(
        SafeFileHandle handle)
    {
        if (!NativeMethods.GetFileInformationByHandle(handle, out var information))
        {
            throw new Win32Exception(Marshal.GetLastPInvokeError());
        }
        if ((information.FileAttributes & NativeMethods.FileAttributeDirectory) == 0
            || (information.FileAttributes
                & NativeMethods.FileAttributeReparsePoint) != 0)
        {
            throw new InvalidDataException(
                "Receipt-bound local deletion requires a direct NTFS directory handle.");
        }

        ulong fileId = ((ulong)information.FileIndexHigh << 32)
            | information.FileIndexLow;
        return new WindowsLocalAttemptDirectoryIdentity(
            information.VolumeSerialNumber,
            fileId);
    }

    private static void RequireFixedNtfs(string path)
    {
        string volumeRoot = Path.GetPathRoot(path)
            ?? throw new InvalidDataException(
                "Receipt-bound local deletion requires a fixed NTFS volume.");
        var drive = new DriveInfo(volumeRoot);
        if (!drive.IsReady
            || drive.DriveType != DriveType.Fixed
            || !StringComparer.OrdinalIgnoreCase.Equals(drive.DriveFormat, "NTFS"))
        {
            throw new InvalidDataException(
                "Receipt-bound local deletion requires a ready fixed NTFS volume.");
        }
    }

    private sealed class WindowsNtfsLocalAttemptDirectoryLease
        : IWindowsLocalAttemptDirectoryLease
    {
        private readonly string quarantineRootPath;
        private readonly string directoryPath;
        private readonly WindowsLocalAttemptDirectoryLeaseIdentity acquiredIdentity;
        private SafeFileHandle rootHandle;
        private SafeFileHandle directoryHandle;
        private bool deleted;
        private bool disposed;

        internal WindowsNtfsLocalAttemptDirectoryLease(
            string quarantineRootPath,
            string directoryPath,
            SafeFileHandle rootHandle,
            SafeFileHandle directoryHandle,
            WindowsLocalAttemptDirectoryLeaseIdentity acquiredIdentity)
        {
            this.quarantineRootPath = quarantineRootPath;
            this.directoryPath = directoryPath;
            this.rootHandle = rootHandle;
            this.directoryHandle = directoryHandle;
            this.acquiredIdentity = acquiredIdentity;
        }

        public WindowsLocalAttemptDirectoryLeaseIdentity ReadIdentity()
        {
            ObjectDisposedException.ThrowIf(disposed, this);
            if (deleted)
            {
                throw new InvalidOperationException(
                    "A deleted local attempt lease has no live directory identity.");
            }
            var observed = new WindowsLocalAttemptDirectoryLeaseIdentity(
                ReadDirectoryIdentity(rootHandle),
                ReadDirectoryIdentity(directoryHandle));
            if (observed != acquiredIdentity)
            {
                throw new InvalidDataException(
                    "The handle-bound quarantine identity changed while leased.");
            }
            return observed;
        }

        public void DeleteRecursively()
        {
            ObjectDisposedException.ThrowIf(disposed, this);
            if (deleted)
            {
                throw new InvalidOperationException(
                    "The handle-bound local attempt directory was already deleted.");
            }
            if (ReadIdentity() != acquiredIdentity)
            {
                throw new InvalidDataException(
                    "The handle-bound quarantine identity changed before deletion.");
            }
            WorkspacePathGuard.RejectExistingLinks(quarantineRootPath);
            WorkspacePathGuard.RejectExistingLinks(directoryPath);
            WorkspacePathGuard.RejectLinksRecursively(directoryPath);
            DeleteContents(directoryPath);
            if (ReadIdentity() != acquiredIdentity)
            {
                throw new InvalidDataException(
                    "The handle-bound quarantine identity changed during deletion.");
            }

            var disposition = new NativeMethods.FileDispositionInfoEx
            {
                Flags = NativeMethods.FileDispositionFlagDelete
                    | NativeMethods.FileDispositionFlagIgnoreReadonlyAttribute,
            };
            if (!NativeMethods.SetFileInformationByHandle(
                    directoryHandle,
                    NativeMethods.FileDispositionInfoExClass,
                    ref disposition,
                    (uint)Marshal.SizeOf<NativeMethods.FileDispositionInfoEx>()))
            {
                throw new Win32Exception(Marshal.GetLastPInvokeError());
            }

            directoryHandle.Dispose();
            deleted = true;
            if (PathExists(directoryPath))
            {
                throw new IOException(
                    "The handle-bound local attempt directory remains visible after disposition.");
            }
        }

        public void Dispose()
        {
            if (disposed) return;
            disposed = true;
            directoryHandle.Dispose();
            rootHandle.Dispose();
        }

        private static void DeleteContents(string directory)
        {
            foreach (string entry in Directory.EnumerateFileSystemEntries(directory)
                         .Order(StringComparer.Ordinal)
                         .ToArray())
            {
                FileAttributes attributes = File.GetAttributes(entry);
                if ((attributes & FileAttributes.ReparsePoint) != 0)
                {
                    throw new InvalidDataException(
                        "Receipt-bound local deletion refuses links and reparse points.");
                }
                if ((attributes & FileAttributes.Directory) != 0)
                {
                    DeleteContents(entry);
                    Directory.Delete(entry, recursive: false);
                }
                else
                {
                    File.Delete(entry);
                }
            }
        }

        private static bool PathExists(string path)
        {
            try
            {
                _ = File.GetAttributes(path);
                return true;
            }
            catch (FileNotFoundException)
            {
                return false;
            }
            catch (DirectoryNotFoundException)
            {
                return false;
            }
        }
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct ByHandleFileInformation
    {
        internal uint FileAttributes;
        internal System.Runtime.InteropServices.ComTypes.FILETIME CreationTime;
        internal System.Runtime.InteropServices.ComTypes.FILETIME LastAccessTime;
        internal System.Runtime.InteropServices.ComTypes.FILETIME LastWriteTime;
        internal uint VolumeSerialNumber;
        internal uint FileSizeHigh;
        internal uint FileSizeLow;
        internal uint NumberOfLinks;
        internal uint FileIndexHigh;
        internal uint FileIndexLow;
    }

    private static class NativeMethods
    {
        internal const uint Delete = 0x00010000;
        internal const uint FileListDirectory = 0x00000001;
        internal const uint FileReadAttributes = 0x00000080;
        internal const uint Synchronize = 0x00100000;
        internal const uint FileShareRead = 0x00000001;
        internal const uint FileShareWrite = 0x00000002;
        internal const uint OpenExisting = 3;
        internal const uint FileAttributeDirectory = 0x00000010;
        internal const uint FileAttributeReparsePoint = 0x00000400;
        internal const uint FileFlagOpenReparsePoint = 0x00200000;
        internal const uint FileFlagBackupSemantics = 0x02000000;
        internal const int FileDispositionInfoExClass = 21;
        internal const uint FileDispositionFlagDelete = 0x00000001;
        internal const uint FileDispositionFlagIgnoreReadonlyAttribute = 0x00000010;

        [StructLayout(LayoutKind.Sequential)]
        internal struct FileDispositionInfoEx
        {
            internal uint Flags;
        }

        [DllImport(
            "kernel32.dll",
            EntryPoint = "CreateFileW",
            CharSet = CharSet.Unicode,
            SetLastError = true)]
        internal static extern SafeFileHandle CreateFile(
            string fileName,
            uint desiredAccess,
            uint shareMode,
            IntPtr securityAttributes,
            uint creationDisposition,
            uint flagsAndAttributes,
            IntPtr templateFile);

        [DllImport("kernel32.dll", SetLastError = true)]
        [return: MarshalAs(UnmanagedType.Bool)]
        internal static extern bool GetFileInformationByHandle(
            SafeFileHandle file,
            out ByHandleFileInformation information);

        [DllImport("kernel32.dll", SetLastError = true)]
        [return: MarshalAs(UnmanagedType.Bool)]
        internal static extern bool SetFileInformationByHandle(
            SafeFileHandle file,
            int fileInformationClass,
            ref FileDispositionInfoEx fileInformation,
            uint bufferSize);
    }

    private sealed class WindowsNtfsLocalAttemptRootLease
        : IWindowsLocalAttemptRootLease
    {
        private readonly string quarantineRootPath;
        private readonly SafeFileHandle rootHandle;
        private readonly WindowsLocalAttemptDirectoryIdentity acquiredIdentity;
        private bool disposed;

        internal WindowsNtfsLocalAttemptRootLease(
            string quarantineRootPath,
            SafeFileHandle rootHandle,
            WindowsLocalAttemptDirectoryIdentity acquiredIdentity)
        {
            this.quarantineRootPath = quarantineRootPath;
            this.rootHandle = rootHandle;
            this.acquiredIdentity = acquiredIdentity;
        }

        public WindowsLocalAttemptDirectoryIdentity ReadIdentity()
        {
            ObjectDisposedException.ThrowIf(disposed, this);
            WindowsLocalAttemptDirectoryIdentity observed =
                ReadDirectoryIdentity(rootHandle);
            if (observed != acquiredIdentity)
            {
                throw new InvalidDataException(
                    "The handle-bound quarantine root identity changed while leased.");
            }
            return observed;
        }

        public bool ChildExists(string directoryPath)
        {
            ObjectDisposedException.ThrowIf(disposed, this);
            string child = Path.TrimEndingDirectorySeparator(
                Path.GetFullPath(directoryPath));
            string? parent = Path.GetDirectoryName(child);
            if (parent is null
                || !StringComparer.OrdinalIgnoreCase.Equals(
                    Path.TrimEndingDirectorySeparator(Path.GetFullPath(parent)),
                    quarantineRootPath))
            {
                throw new InvalidDataException(
                    "Receipt-bound local deletion must verify one direct quarantine child.");
            }
            _ = ReadIdentity();
            bool exists = PathExists(child);
            _ = ReadIdentity();
            return exists;
        }

        public void Dispose()
        {
            if (disposed) return;
            disposed = true;
            rootHandle.Dispose();
        }

        private static bool PathExists(string path)
        {
            try
            {
                _ = File.GetAttributes(path);
                return true;
            }
            catch (FileNotFoundException)
            {
                return false;
            }
            catch (DirectoryNotFoundException)
            {
                return false;
            }
        }
    }
}
