using System.ComponentModel;
using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Runtime.Versioning;
using System.Text;
using Microsoft.Win32.SafeHandles;

namespace Zhuoyu.Bim.WorkerNode.WindowsService;

[SupportedOSPlatform("windows")]
public sealed class RedirectedSuspendedWindowsProcessLauncher
    : IWindowsRedirectedProcessLauncher
{
    private const uint CreateNoWindow = 0x08000000;
    private const uint CreateSuspended = 0x00000004;
    private const uint CreateUnicodeEnvironment = 0x00000400;
    private const uint ExtendedStartupInfoPresent = 0x00080000;
    private const uint HandleFlagInherit = 0x00000001;
    private const uint StartfUseStdHandles = 0x00000100;
    private const nuint ProcThreadAttributeHandleList = 0x00020002;
    private static readonly string[] RequiredServiceEnvironmentVariables =
        ["USERPROFILE", "LOCALAPPDATA", "TEMP", "TMP"];

    public IWindowsRedirectedChildProcess StartSuspended(
        WslIfcHostProcessInvocation invocation)
    {
        if (!OperatingSystem.IsWindows())
        {
            throw new PlatformNotSupportedException(
                "Redirected suspended process creation is available only on Windows.");
        }

        ValidateInvocation(invocation);
        string executable = WorkerNodeOptions.RequireLocalAbsolutePath(
            invocation.FileName,
            nameof(invocation.FileName));
        if (!File.Exists(executable))
        {
            throw new FileNotFoundException(
                "The fixed WSL executable does not exist.",
                executable);
        }

        string workingDirectory = Path.GetDirectoryName(executable)
            ?? throw new ArgumentException(
                "The fixed WSL executable must have a local parent directory.",
                nameof(invocation));
        var commandLine = BuildCommandLine(executable, invocation.Arguments);
        if (commandLine.Length > 32766)
        {
            throw new ArgumentException(
                "The fixed WSL helper command line exceeds the Windows limit.",
                nameof(invocation));
        }

        string environmentBlock = BuildEnvironmentBlock(
            executable,
            invocation.EnvironmentVariables);
        if (environmentBlock.Length > 32766)
        {
            throw new ArgumentException(
                "The fixed WSL helper environment exceeds the Windows limit.",
                nameof(invocation));
        }

        using PipePair standardInput = CreatePipe(
            childReads: true);
        using PipePair standardOutput = CreatePipe(
            childReads: false);
        using PipePair standardError = CreatePipe(
            childReads: false);
        using var attributeList = new ProcThreadAttributeList(
            [
                standardInput.ChildHandle,
                standardOutput.ChildHandle,
                standardError.ChildHandle,
            ]);

        var startupInfo = new StartupInfoEx
        {
            StartupInfo = new StartupInfo
            {
                Size = checked((uint)Marshal.SizeOf<StartupInfoEx>()),
                Flags = StartfUseStdHandles,
                StandardInput = standardInput.ChildHandle,
                StandardOutput = standardOutput.ChildHandle,
                StandardError = standardError.ChildHandle,
            },
            AttributeList = attributeList.Pointer,
        };
        nint environment = Marshal.StringToHGlobalUni(environmentBlock);
        try
        {
            if (!NativeMethods.CreateProcess(
                    executable,
                    commandLine,
                    nint.Zero,
                    nint.Zero,
                    inheritHandles: true,
                    CreateNoWindow
                        | CreateSuspended
                        | CreateUnicodeEnvironment
                        | ExtendedStartupInfoPresent,
                    environment,
                    workingDirectory,
                    ref startupInfo,
                    out ProcessInformation information))
            {
                throw new Win32Exception(Marshal.GetLastPInvokeError());
            }

            var processHandle = new SafeKernelObjectHandle(information.Process);
            var threadHandle = new SafeKernelObjectHandle(information.Thread);
            Process? process = null;
            try
            {
                process = Process.GetProcessById(
                    checked((int)information.ProcessId));
                Stream? input = null;
                Stream? output = null;
                Stream? error = null;
                try
                {
                    input = standardInput.DetachParentStream();
                    output = standardOutput.DetachParentStream();
                    error = standardError.DetachParentStream();
                    var child = new RedirectedSuspendedWindowsChildProcess(
                        process,
                        processHandle,
                        threadHandle,
                        input,
                        output,
                        error);
                    input = null;
                    output = null;
                    error = null;
                    return child;
                }
                finally
                {
                    input?.Dispose();
                    output?.Dispose();
                    error?.Dispose();
                }
            }
            catch
            {
                _ = NativeMethods.TerminateProcess(processHandle, 1);
                process?.Dispose();
                threadHandle.Dispose();
                processHandle.Dispose();
                throw;
            }
        }
        finally
        {
            Marshal.FreeHGlobal(environment);
        }
    }

    internal static string QuoteArgument(string argument) =>
        SuspendedWindowsProcessLauncher.QuoteArgument(argument);

    private static void ValidateInvocation(WslIfcHostProcessInvocation invocation)
    {
        ArgumentNullException.ThrowIfNull(invocation);
        if (string.IsNullOrWhiteSpace(invocation.FileName)
            || invocation.FileName.Any(char.IsControl))
        {
            throw new ArgumentException(
                "The fixed WSL executable path is invalid.",
                nameof(invocation));
        }

        foreach (string argument in invocation.Arguments)
        {
            if (string.IsNullOrEmpty(argument) || argument.Any(char.IsControl))
            {
                throw new ArgumentException(
                    "WSL helper arguments contain an invalid value.",
                    nameof(invocation));
            }
        }
    }

    private static StringBuilder BuildCommandLine(
        string executable,
        IReadOnlyList<string> arguments)
    {
        var commandLine = new StringBuilder(QuoteArgument(executable));
        foreach (string argument in arguments)
        {
            commandLine.Append(' ').Append(QuoteArgument(argument));
        }

        return commandLine;
    }

    internal static string BuildEnvironmentBlock(
        string executablePath,
        IReadOnlyDictionary<string, string> environmentVariables,
        Func<string, string?>? inheritedEnvironmentReader = null)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(executablePath);
        ArgumentNullException.ThrowIfNull(environmentVariables);
        var entries = new SortedDictionary<string, string>(
            StringComparer.OrdinalIgnoreCase);
        string windowsDirectory = WslIfcHostAdapter
            .GetWindowsDirectoryFromWslExecutable(executablePath);
        entries.Add("SystemRoot", windowsDirectory);
        entries.Add("WINDIR", windowsDirectory);
        Func<string, string?> reader = inheritedEnvironmentReader
            ?? Environment.GetEnvironmentVariable;
        foreach (string name in RequiredServiceEnvironmentVariables)
        {
            string? value = reader(name);
            if (string.IsNullOrWhiteSpace(value) || value.Contains('\0'))
            {
                throw new ArgumentException(
                    "The Windows service environment is incomplete for WSL startup.",
                    nameof(environmentVariables));
            }
            entries.Add(name, value);
        }
        foreach ((string name, string value) in environmentVariables)
        {
            if (string.IsNullOrEmpty(name)
                || name.Contains('=')
                || name.Any(char.IsControl)
                || name.Equals("SystemRoot", StringComparison.OrdinalIgnoreCase)
                || name.Equals("WINDIR", StringComparison.OrdinalIgnoreCase)
                || RequiredServiceEnvironmentVariables.Contains(
                    name,
                    StringComparer.OrdinalIgnoreCase)
                || value is null
                || value.Contains('\0'))
            {
                throw new ArgumentException(
                    "WSL helper environment contains an invalid value.",
                    nameof(environmentVariables));
            }

            if (!entries.TryAdd(name, value))
            {
                throw new ArgumentException(
                    "WSL helper environment contains duplicate variable names.",
                    nameof(environmentVariables));
            }
        }

        if (entries.Count == 0)
        {
            return "\0";
        }

        return string.Join(
            '\0',
            entries.Select(entry => $"{entry.Key}={entry.Value}")) + "\0";
    }

    private static PipePair CreatePipe(bool childReads)
    {
        var attributes = new SecurityAttributes
        {
            Length = checked((uint)Marshal.SizeOf<SecurityAttributes>()),
            InheritHandle = true,
        };
        if (!NativeMethods.CreatePipe(
                out nint read,
                out nint write,
                ref attributes,
                0))
        {
            throw new Win32Exception(Marshal.GetLastPInvokeError());
        }

        var readHandle = new SafeFileHandle(read, ownsHandle: true);
        var writeHandle = new SafeFileHandle(write, ownsHandle: true);
        SafeFileHandle childHandle = childReads ? readHandle : writeHandle;
        SafeFileHandle parentHandle = childReads ? writeHandle : readHandle;
        try
        {
            if (!NativeMethods.SetHandleInformation(
                    parentHandle,
                    HandleFlagInherit,
                    0))
            {
                throw new Win32Exception(Marshal.GetLastPInvokeError());
            }

            return new PipePair(
                childHandle,
                parentHandle,
                parentCanRead: !childReads);
        }
        catch
        {
            readHandle.Dispose();
            writeHandle.Dispose();
            throw;
        }
    }

    private sealed class PipePair : IDisposable
    {
        private readonly SafeFileHandle childHandle;
        private SafeFileHandle? parentHandle;
        private readonly bool parentCanRead;

        internal PipePair(
            SafeFileHandle childHandle,
            SafeFileHandle parentHandle,
            bool parentCanRead)
        {
            this.childHandle = childHandle;
            this.parentHandle = parentHandle;
            this.parentCanRead = parentCanRead;
        }

        internal nint ChildHandle => childHandle.DangerousGetHandle();

        internal Stream DetachParentStream()
        {
            SafeFileHandle handle = parentHandle
                ?? throw new InvalidOperationException(
                    "The redirected parent pipe was already detached.");
            parentHandle = null;
            return new FileStream(
                handle,
                parentCanRead ? FileAccess.Read : FileAccess.Write,
                bufferSize: 4096,
                isAsync: false);
        }

        public void Dispose()
        {
            childHandle.Dispose();
            parentHandle?.Dispose();
        }
    }

    private sealed class ProcThreadAttributeList : IDisposable
    {
        private nint pointer;
        private nint handleArray;
        private bool initialized;

        internal ProcThreadAttributeList(IReadOnlyList<nint> inheritedHandles)
        {
            nuint size = 0;
            _ = NativeMethods.InitializeProcThreadAttributeList(
                nint.Zero,
                1,
                0,
                ref size);
            int initializationError = Marshal.GetLastPInvokeError();
            if (size == 0 || (initializationError != 0 && initializationError != 122))
            {
                throw new Win32Exception(initializationError);
            }

            pointer = Marshal.AllocHGlobal(checked((nint)size));
            if (!NativeMethods.InitializeProcThreadAttributeList(
                    pointer,
                    1,
                    0,
                    ref size))
            {
                int error = Marshal.GetLastPInvokeError();
                Dispose();
                throw new Win32Exception(error);
            }
            initialized = true;

            try
            {
                handleArray = Marshal.AllocHGlobal(
                    checked(inheritedHandles.Count * nint.Size));
                for (int index = 0; index < inheritedHandles.Count; index++)
                {
                    Marshal.WriteIntPtr(
                        handleArray,
                        index * nint.Size,
                        inheritedHandles[index]);
                }

                if (!NativeMethods.UpdateProcThreadAttribute(
                        pointer,
                        0,
                        ProcThreadAttributeHandleList,
                        handleArray,
                        checked((nuint)(inheritedHandles.Count * nint.Size)),
                        nint.Zero,
                        nint.Zero))
                {
                    throw new Win32Exception(Marshal.GetLastPInvokeError());
                }
            }
            catch
            {
                Dispose();
                throw;
            }
        }

        internal nint Pointer => pointer;

        public void Dispose()
        {
            if (pointer != nint.Zero)
            {
                if (initialized)
                {
                    NativeMethods.DeleteProcThreadAttributeList(pointer);
                    initialized = false;
                }

                Marshal.FreeHGlobal(pointer);
                pointer = nint.Zero;
            }

            if (handleArray != nint.Zero)
            {
                Marshal.FreeHGlobal(handleArray);
                handleArray = nint.Zero;
            }
        }
    }

    private sealed class RedirectedSuspendedWindowsChildProcess(
        Process process,
        SafeKernelObjectHandle processHandle,
        SafeKernelObjectHandle threadHandle,
        Stream standardInput,
        Stream standardOutput,
        Stream standardError)
        : IWindowsRedirectedChildProcess
    {
        private bool resumed;

        public nint NativeHandle => processHandle.DangerousGetHandle();

        public bool HasExited => process.HasExited;

        public int ExitCode => process.ExitCode;

        public Stream StandardInput { get; } = standardInput;

        public Stream StandardOutput { get; } = standardOutput;

        public Stream StandardError { get; } = standardError;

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

        public async ValueTask DisposeAsync()
        {
            await StandardInput.DisposeAsync().ConfigureAwait(false);
            await StandardOutput.DisposeAsync().ConfigureAwait(false);
            await StandardError.DisposeAsync().ConfigureAwait(false);
            process.Dispose();
            threadHandle.Dispose();
            processHandle.Dispose();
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

    [StructLayout(LayoutKind.Sequential)]
    private struct SecurityAttributes
    {
        internal uint Length;
        internal nint SecurityDescriptor;
        [MarshalAs(UnmanagedType.Bool)] internal bool InheritHandle;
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
    private struct StartupInfoEx
    {
        internal StartupInfo StartupInfo;
        internal nint AttributeList;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct ProcessInformation
    {
        internal nint Process;
        internal nint Thread;
        internal uint ProcessId;
        internal uint ThreadId;
    }

    private static class NativeMethods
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
            ref StartupInfoEx startupInfo,
            out ProcessInformation processInformation);

        [DllImport("kernel32.dll", SetLastError = true)]
        [return: MarshalAs(UnmanagedType.Bool)]
        internal static extern bool CreatePipe(
            out nint readPipe,
            out nint writePipe,
            ref SecurityAttributes pipeAttributes,
            uint size);

        [DllImport("kernel32.dll", SetLastError = true)]
        [return: MarshalAs(UnmanagedType.Bool)]
        internal static extern bool SetHandleInformation(
            SafeFileHandle handle,
            uint mask,
            uint flags);

        [DllImport("kernel32.dll", SetLastError = true)]
        [return: MarshalAs(UnmanagedType.Bool)]
        internal static extern bool InitializeProcThreadAttributeList(
            nint attributeList,
            int attributeCount,
            uint flags,
            ref nuint size);

        [DllImport("kernel32.dll", SetLastError = true)]
        [return: MarshalAs(UnmanagedType.Bool)]
        internal static extern bool UpdateProcThreadAttribute(
            nint attributeList,
            uint flags,
            nuint attribute,
            nint value,
            nuint size,
            nint previousValue,
            nint returnSize);

        [DllImport("kernel32.dll")]
        internal static extern void DeleteProcThreadAttributeList(
            nint attributeList);

        [DllImport("kernel32.dll", SetLastError = true)]
        internal static extern uint ResumeThread(
            SafeKernelObjectHandle thread);

        [DllImport("kernel32.dll", SetLastError = true)]
        [return: MarshalAs(UnmanagedType.Bool)]
        internal static extern bool TerminateProcess(
            SafeKernelObjectHandle process,
            uint exitCode);

        [DllImport("kernel32.dll")]
        [return: MarshalAs(UnmanagedType.Bool)]
        internal static extern bool CloseHandle(nint handle);
    }
}
