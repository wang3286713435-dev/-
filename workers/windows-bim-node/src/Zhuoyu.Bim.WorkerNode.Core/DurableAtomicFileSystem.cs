using System.ComponentModel;
using System.Runtime.InteropServices;
using System.Runtime.Versioning;

namespace Zhuoyu.Bim.WorkerNode.Core;

internal interface IDurableAtomicFileSystem
{
    void Commit(string temporaryPath, string destinationPath);

    void Retire(string path, string retiredPath);
}

internal sealed class PortableDurableAtomicFileSystem
    : IDurableAtomicFileSystem
{
    internal static PortableDurableAtomicFileSystem Instance { get; } = new();

    private PortableDurableAtomicFileSystem()
    {
    }

    public void Commit(string temporaryPath, string destinationPath) =>
        File.Move(temporaryPath, destinationPath, overwrite: true);

    public void Retire(string path, string retiredPath)
    {
        if (!File.Exists(path)) return;
        File.Move(path, retiredPath, overwrite: false);
        File.Delete(retiredPath);
    }
}

[SupportedOSPlatform("windows")]
internal sealed class WindowsDurableAtomicFileSystem
    : IDurableAtomicFileSystem
{
    private const uint MoveFileReplaceExisting = 0x00000001;
    private const uint MoveFileWriteThrough = 0x00000008;

    internal static WindowsDurableAtomicFileSystem Instance { get; } = new();

    private WindowsDurableAtomicFileSystem()
    {
    }

    public void Commit(string temporaryPath, string destinationPath)
    {
        RequireSameDirectory(temporaryPath, destinationPath);
        if (!NativeMethods.MoveFileEx(
                temporaryPath,
                destinationPath,
                MoveFileReplaceExisting | MoveFileWriteThrough))
        {
            throw new Win32Exception(Marshal.GetLastPInvokeError());
        }

        if (File.Exists(temporaryPath) || !File.Exists(destinationPath))
        {
            throw new IOException(
                "Durable atomic journal replacement did not reach the expected state.");
        }
    }

    public void Retire(string path, string retiredPath)
    {
        RequireSameDirectory(path, retiredPath);
        if (!File.Exists(path)) return;
        if (!NativeMethods.MoveFileEx(
                path,
                retiredPath,
                MoveFileWriteThrough))
        {
            throw new Win32Exception(Marshal.GetLastPInvokeError());
        }

        if (File.Exists(path) || !File.Exists(retiredPath))
        {
            throw new IOException(
                "Durable journal retirement did not reach the expected state.");
        }

        if (!NativeMethods.DeleteFile(retiredPath))
        {
            throw new Win32Exception(Marshal.GetLastPInvokeError());
        }
    }

    private static void RequireSameDirectory(string first, string second)
    {
        string? firstDirectory = Path.GetDirectoryName(Path.GetFullPath(first));
        string? secondDirectory = Path.GetDirectoryName(Path.GetFullPath(second));
        if (firstDirectory is null
            || secondDirectory is null
            || !StringComparer.OrdinalIgnoreCase.Equals(
                firstDirectory,
                secondDirectory))
        {
            throw new InvalidDataException(
                "Durable atomic file operations must remain within one directory.");
        }
    }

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

        [DllImport(
            "kernel32.dll",
            EntryPoint = "DeleteFileW",
            SetLastError = true,
            CharSet = CharSet.Unicode)]
        [return: MarshalAs(UnmanagedType.Bool)]
        internal static extern bool DeleteFile(string path);
    }
}
