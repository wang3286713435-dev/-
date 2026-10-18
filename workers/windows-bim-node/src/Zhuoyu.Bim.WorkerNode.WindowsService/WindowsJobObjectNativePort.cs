using System.ComponentModel;
using System.Runtime.InteropServices;
using Microsoft.Win32.SafeHandles;

namespace Zhuoyu.Bim.WorkerNode.WindowsService;

public sealed partial class WindowsJobObjectNativePort
    : IWindowsJobObjectNativePort
{
    private const uint JobObjectLimitKillOnJobClose = 0x00002000;
    private const int JobObjectBasicAccountingInformationClass = 1;
    private const int JobObjectExtendedLimitInformationClass = 9;

    public IWindowsKillOnCloseJob CreateKillOnCloseJob()
    {
        if (!OperatingSystem.IsWindows())
        {
            throw new PlatformNotSupportedException(
                "Windows Job Objects are available only on Windows.");
        }

        nint rawHandle = NativeMethods.CreateJobObject(nint.Zero, null);
        if (rawHandle == nint.Zero)
        {
            throw new Win32Exception(Marshal.GetLastPInvokeError());
        }

        var handle = new SafeJobObjectHandle(rawHandle);
        var limits = new JobObjectExtendedLimitInformation
        {
            BasicLimitInformation = new JobObjectBasicLimitInformation
            {
                LimitFlags = JobObjectLimitKillOnJobClose,
            },
        };
        if (!NativeMethods.SetInformationJobObject(
                handle,
                JobObjectExtendedLimitInformationClass,
                ref limits,
                (uint)Marshal.SizeOf<JobObjectExtendedLimitInformation>()))
        {
            int error = Marshal.GetLastPInvokeError();
            handle.Dispose();
            throw new Win32Exception(error);
        }

        return new WindowsKillOnCloseJob(handle);
    }

    private sealed class WindowsKillOnCloseJob(SafeJobObjectHandle handle)
        : IWindowsKillOnCloseJob
    {
        public void Assign(nint processHandle)
        {
            if (processHandle == nint.Zero)
            {
                throw new ArgumentException(
                    "Process handle must not be zero.",
                    nameof(processHandle));
            }

            if (!NativeMethods.AssignProcessToJobObject(handle, processHandle))
            {
                throw new Win32Exception(Marshal.GetLastPInvokeError());
            }
        }

        public void Terminate(uint exitCode)
        {
            if (!NativeMethods.TerminateJobObject(handle, exitCode))
            {
                throw new Win32Exception(Marshal.GetLastPInvokeError());
            }
        }

        public async Task WaitForEmptyAsync(
            TimeSpan timeout,
            CancellationToken cancellationToken)
        {
            if (timeout <= TimeSpan.Zero)
            {
                throw new ArgumentOutOfRangeException(nameof(timeout));
            }

            var deadline = DateTimeOffset.UtcNow + timeout;
            while (true)
            {
                cancellationToken.ThrowIfCancellationRequested();
                if (GetActiveProcessCount() == 0)
                {
                    return;
                }

                if (DateTimeOffset.UtcNow >= deadline)
                {
                    throw new TimeoutException(
                        "The Windows Job Object still contains active processes after termination.");
                }

                await Task.Delay(
                    TimeSpan.FromMilliseconds(50),
                    cancellationToken).ConfigureAwait(false);
            }
        }

        private uint GetActiveProcessCount()
        {
            if (!NativeMethods.QueryInformationJobObject(
                    handle,
                    JobObjectBasicAccountingInformationClass,
                    out JobObjectBasicAccountingInformation information,
                    (uint)Marshal.SizeOf<JobObjectBasicAccountingInformation>(),
                    out _))
            {
                throw new Win32Exception(Marshal.GetLastPInvokeError());
            }

            return information.ActiveProcesses;
        }

        public void Dispose() => handle.Dispose();
    }

    private sealed class SafeJobObjectHandle : SafeHandleZeroOrMinusOneIsInvalid
    {
        internal SafeJobObjectHandle(nint handle)
            : base(ownsHandle: true)
        {
            SetHandle(handle);
        }

        protected override bool ReleaseHandle() => NativeMethods.CloseHandle(handle);
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct JobObjectBasicLimitInformation
    {
        internal long PerProcessUserTimeLimit;
        internal long PerJobUserTimeLimit;
        internal uint LimitFlags;
        internal nuint MinimumWorkingSetSize;
        internal nuint MaximumWorkingSetSize;
        internal uint ActiveProcessLimit;
        internal nuint Affinity;
        internal uint PriorityClass;
        internal uint SchedulingClass;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct IoCounters
    {
        internal ulong ReadOperationCount;
        internal ulong WriteOperationCount;
        internal ulong OtherOperationCount;
        internal ulong ReadTransferCount;
        internal ulong WriteTransferCount;
        internal ulong OtherTransferCount;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct JobObjectBasicAccountingInformation
    {
        internal long TotalUserTime;
        internal long TotalKernelTime;
        internal long ThisPeriodTotalUserTime;
        internal long ThisPeriodTotalKernelTime;
        internal uint TotalPageFaultCount;
        internal uint TotalProcesses;
        internal uint ActiveProcesses;
        internal uint TotalTerminatedProcesses;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct JobObjectExtendedLimitInformation
    {
        internal JobObjectBasicLimitInformation BasicLimitInformation;
        internal IoCounters IoInfo;
        internal nuint ProcessMemoryLimit;
        internal nuint JobMemoryLimit;
        internal nuint PeakProcessMemoryUsed;
        internal nuint PeakJobMemoryUsed;
    }

    private static partial class NativeMethods
    {
        [LibraryImport(
            "kernel32.dll",
            EntryPoint = "CreateJobObjectW",
            SetLastError = true,
            StringMarshalling = StringMarshalling.Utf16)]
        internal static partial nint CreateJobObject(
            nint jobAttributes,
            string? name);

        [LibraryImport("kernel32.dll", SetLastError = true)]
        [return: MarshalAs(UnmanagedType.Bool)]
        internal static partial bool SetInformationJobObject(
            SafeJobObjectHandle job,
            int informationClass,
            ref JobObjectExtendedLimitInformation information,
            uint informationLength);

        [LibraryImport("kernel32.dll", SetLastError = true)]
        [return: MarshalAs(UnmanagedType.Bool)]
        internal static partial bool AssignProcessToJobObject(
            SafeJobObjectHandle job,
            nint process);

        [LibraryImport("kernel32.dll", SetLastError = true)]
        [return: MarshalAs(UnmanagedType.Bool)]
        internal static partial bool TerminateJobObject(
            SafeJobObjectHandle job,
            uint exitCode);

        [LibraryImport("kernel32.dll", SetLastError = true)]
        [return: MarshalAs(UnmanagedType.Bool)]
        internal static partial bool QueryInformationJobObject(
            SafeJobObjectHandle job,
            int informationClass,
            out JobObjectBasicAccountingInformation information,
            uint informationLength,
            out uint returnLength);

        [LibraryImport("kernel32.dll")]
        [return: MarshalAs(UnmanagedType.Bool)]
        internal static partial bool CloseHandle(nint handle);
    }
}
