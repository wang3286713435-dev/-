using System.ComponentModel;
using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Runtime.Versioning;
using System.Text;
using Microsoft.Win32.SafeHandles;

namespace Zhuoyu.Bim.WorkerNode.WindowsService;

[SupportedOSPlatform("windows")]
public sealed partial class SuspendedWindowsProcessLauncher
    : IWindowsProcessLauncher
{
    private const uint CreateNoWindow = 0x08000000;
    private const uint CreateSuspended = 0x00000004;

    public IWindowsChildProcess StartSuspended(WindowsProcessCommand command)
    {
        if (!OperatingSystem.IsWindows())
        {
            throw new PlatformNotSupportedException(
                "Suspended process creation is available only on Windows.");
        }

        ArgumentNullException.ThrowIfNull(command);
        string executable = WorkerNodeOptions.RequireLocalAbsolutePath(
            command.FileName,
            nameof(command.FileName));
        string workingDirectory = WorkerNodeOptions.RequireLocalAbsolutePath(
            command.WorkingDirectory,
            nameof(command.WorkingDirectory));
        if (!File.Exists(executable))
        {
            throw new FileNotFoundException(
                "Process executable does not exist.",
                executable);
        }

        if (!Directory.Exists(workingDirectory))
        {
            throw new DirectoryNotFoundException(
                "Process working directory does not exist.");
        }

        var commandLine = new StringBuilder(QuoteArgument(executable));
        foreach (string argument in command.Arguments)
        {
            if (argument is null || argument.Any(char.IsControl))
            {
                throw new ArgumentException(
                    "Process arguments must not contain null or control characters.",
                    nameof(command));
            }

            commandLine.Append(' ').Append(QuoteArgument(argument));
        }

        var startupInfo = new StartupInfo
        {
            Size = checked((uint)Marshal.SizeOf<StartupInfo>()),
        };
        if (!NativeMethods.CreateProcess(
                executable,
                commandLine,
                nint.Zero,
                nint.Zero,
                inheritHandles: false,
                CreateNoWindow | CreateSuspended,
                nint.Zero,
                workingDirectory,
                ref startupInfo,
                out ProcessInformation information))
        {
            throw new Win32Exception(Marshal.GetLastPInvokeError());
        }

        var processHandle = new SafeKernelObjectHandle(information.Process);
        var threadHandle = new SafeKernelObjectHandle(information.Thread);
        try
        {
            Process process = Process.GetProcessById(
                checked((int)information.ProcessId));
            return new SuspendedWindowsChildProcess(
                process,
                processHandle,
                threadHandle);
        }
        catch
        {
            _ = NativeMethods.TerminateProcess(processHandle, 1);
            threadHandle.Dispose();
            processHandle.Dispose();
            throw;
        }
    }

    internal static string QuoteArgument(string argument)
    {
        if (argument.Length > 0
            && !argument.Any(character =>
                char.IsWhiteSpace(character) || character == '"'))
        {
            return argument;
        }

        var result = new StringBuilder(argument.Length + 2);
        result.Append('"');
        int backslashes = 0;
        foreach (char character in argument)
        {
            if (character == '\\')
            {
                backslashes++;
                continue;
            }

            if (character == '"')
            {
                result.Append('\\', backslashes * 2 + 1).Append('"');
                backslashes = 0;
                continue;
            }

            result.Append('\\', backslashes).Append(character);
            backslashes = 0;
        }

        result.Append('\\', backslashes * 2).Append('"');
        return result.ToString();
    }

    private sealed class SuspendedWindowsChildProcess(
        Process process,
        SafeKernelObjectHandle processHandle,
        SafeKernelObjectHandle threadHandle)
        : IWindowsChildProcess
    {
        private bool resumed;

        public nint NativeHandle => processHandle.DangerousGetHandle();

        public bool HasExited => process.HasExited;

        public int ExitCode => process.ExitCode;

        public void Resume()
        {
            if (resumed)
            {
                throw new InvalidOperationException(
                    "The suspended child process was already resumed.");
            }

            uint previousSuspendCount = NativeMethods.ResumeThread(threadHandle);
            if (previousSuspendCount == uint.MaxValue)
            {
                throw new Win32Exception(Marshal.GetLastPInvokeError());
            }

            resumed = true;
        }

        public Task WaitForExitAsync(CancellationToken cancellationToken) =>
            process.WaitForExitAsync(cancellationToken);

        public void Kill()
        {
            if (!NativeMethods.TerminateProcess(processHandle, 1)
                && Marshal.GetLastPInvokeError() != 5)
            {
                throw new Win32Exception(Marshal.GetLastPInvokeError());
            }
        }

        public ValueTask DisposeAsync()
        {
            process.Dispose();
            threadHandle.Dispose();
            processHandle.Dispose();
            return ValueTask.CompletedTask;
        }
    }

    private sealed class SafeKernelObjectHandle : SafeHandleZeroOrMinusOneIsInvalid
    {
        internal SafeKernelObjectHandle(nint handle)
            : base(ownsHandle: true)
        {
            SetHandle(handle);
        }

        protected override bool ReleaseHandle() => NativeMethods.CloseHandle(handle);
    }

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct StartupInfo
    {
        internal uint Size;
        internal string? Reserved;
        internal string? Desktop;
        internal string? Title;
        internal uint X;
        internal uint Y;
        internal uint XSize;
        internal uint YSize;
        internal uint XCountChars;
        internal uint YCountChars;
        internal uint FillAttribute;
        internal uint Flags;
        internal ushort ShowWindow;
        internal ushort Reserved2;
        internal nint Reserved2Pointer;
        internal nint StandardInput;
        internal nint StandardOutput;
        internal nint StandardError;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct ProcessInformation
    {
        internal nint Process;
        internal nint Thread;
        internal uint ProcessId;
        internal uint ThreadId;
    }

    private static partial class NativeMethods
    {
        [DllImport(
            "kernel32.dll",
            EntryPoint = "CreateProcessW",
            SetLastError = true,
            CharSet = CharSet.Unicode)]
        [return: MarshalAs(UnmanagedType.Bool)]
        internal static extern bool CreateProcess(
            string? applicationName,
            StringBuilder commandLine,
            nint processAttributes,
            nint threadAttributes,
            [MarshalAs(UnmanagedType.Bool)] bool inheritHandles,
            uint creationFlags,
            nint environment,
            string? currentDirectory,
            ref StartupInfo startupInfo,
            out ProcessInformation processInformation);

        [LibraryImport("kernel32.dll", SetLastError = true)]
        internal static partial uint ResumeThread(SafeKernelObjectHandle thread);

        [LibraryImport("kernel32.dll", SetLastError = true)]
        [return: MarshalAs(UnmanagedType.Bool)]
        internal static partial bool TerminateProcess(
            SafeKernelObjectHandle process,
            uint exitCode);

        [LibraryImport("kernel32.dll")]
        [return: MarshalAs(UnmanagedType.Bool)]
        internal static partial bool CloseHandle(nint handle);
    }
}
