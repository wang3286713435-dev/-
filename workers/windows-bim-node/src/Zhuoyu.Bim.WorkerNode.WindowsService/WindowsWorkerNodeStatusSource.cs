using System.Runtime.InteropServices;
using Zhuoyu.Bim.WorkerNode.Core;
using Wire = Zhuoyu.Bim.WorkerNode.Protocol.V1;

namespace Zhuoyu.Bim.WorkerNode.WindowsService;

internal interface IWindowsWorkerResourceSampler
{
    WorkerResourceCapacity Sample();
}

internal sealed class WindowsWorkerNodeStatusSource : IWorkerNodeStatusSource
{
    private readonly ServiceConfiguration configuration;
    private readonly WindowsNodeCapabilityProbe capabilityProbe;
    private readonly IWindowsWorkerResourceSampler resources;
    private IReadOnlyList<WorkerNodeCapability>? admittedCapabilities;

    public WindowsWorkerNodeStatusSource(
        ServiceConfiguration configuration,
        WindowsNodeCapabilityProbe capabilityProbe,
        IWindowsWorkerResourceSampler resources)
    {
        this.configuration = configuration
            ?? throw new ArgumentNullException(nameof(configuration));
        this.capabilityProbe = capabilityProbe
            ?? throw new ArgumentNullException(nameof(capabilityProbe));
        this.resources = resources
            ?? throw new ArgumentNullException(nameof(resources));
    }

    public async Task<WorkerServiceStatus> ProbeStartupAsync(
        CancellationToken cancellationToken)
    {
        WindowsNodeCapabilityReport probed = await capabilityProbe.ProbeAsync(
            cancellationToken).ConfigureAwait(false);
        WorkerNodeCapability[] capabilities = probed.Capabilities
            .Select(ToCore)
            .Where(CapabilityHasConfiguredSlot)
            .Distinct()
            .Order()
            .ToArray();
        admittedCapabilities = Array.AsReadOnly(capabilities);
        WorkerResourceCapacity resourceReport = resources.Sample();
        bool resourceHeadroom = HasResourceHeadroom(resourceReport);
        bool startupAdmissible = probed.FailureCodes.Count == 0
            && probed.WorkspaceStorageSecure
            && probed.ResourceHeadroomAvailable
            && resourceHeadroom
            && capabilities.Length > 0;
        return CreateStatus(
            resourceReport,
            startupAdmissible,
            resourceHeadroom,
            probed.FailureCodes);
    }

    public Task<WorkerServiceStatus> SampleAsync(
        CancellationToken cancellationToken)
    {
        cancellationToken.ThrowIfCancellationRequested();
        if (admittedCapabilities is null)
        {
            throw new InvalidOperationException(
                "The worker capability probe must complete before resource sampling.");
        }
        WorkerResourceCapacity resourceReport = resources.Sample();
        bool resourceHeadroom = HasResourceHeadroom(resourceReport);
        return Task.FromResult(CreateStatus(
            resourceReport,
            StartupAdmissible: true,
            resourceHeadroom,
            resourceHeadroom ? [] : ["RESOURCE_HEADROOM_LOW"]));
    }

    private WorkerServiceStatus CreateStatus(
        WorkerResourceCapacity resourceReport,
        bool StartupAdmissible,
        bool resourceHeadroom,
        IReadOnlyList<string> failureCodes)
    {
        WorkerResourceCapacity admittedResources = resourceReport with
        {
            MaxRvtSlots = 0,
        };
        IReadOnlyList<WorkerNodeCapability> capabilities =
            admittedCapabilities ?? [];
        var report = new WorkerNodeCapabilityReport(
            configuration.AgentVersion,
            "Windows",
            Environment.OSVersion.VersionString,
            capabilities,
            [],
            admittedResources,
            DateTimeOffset.UtcNow);
        var capacity = new WorkerClaimCapacity(
            capabilities,
            AvailableRvtSlots: 0,
            AvailableIfcSlots: configuration.Slots.IfcConversions);
        return new WorkerServiceStatus(
            report,
            capacity,
            StartupAdmissible,
            resourceHeadroom,
            failureCodes);
    }

    private bool CapabilityHasConfiguredSlot(WorkerNodeCapability value) =>
        value switch
        {
            WorkerNodeCapability.IFC_OPEN_SOURCE =>
                configuration.Slots.IfcConversions > 0,
            WorkerNodeCapability.REVIT_BRIDGE => false,
            _ => false,
        };

    private bool HasResourceHeadroom(WorkerResourceCapacity value)
    {
        double minimum = configuration.Node.MinimumFreeResourcePercent / 100d;
        return value.TotalMemoryBytes > 0
            && value.TotalWorkDiskBytes > 0
            && (double)value.FreeMemoryBytes / value.TotalMemoryBytes >= minimum
            && (double)value.FreeWorkDiskBytes / value.TotalWorkDiskBytes >= minimum;
    }

    private static WorkerNodeCapability ToCore(Wire.NodeCapability value) =>
        value switch
        {
            Wire.NodeCapability.IFC_OPEN_SOURCE =>
                WorkerNodeCapability.IFC_OPEN_SOURCE,
            Wire.NodeCapability.REVIT_BRIDGE =>
                WorkerNodeCapability.REVIT_BRIDGE,
            _ => throw new InvalidDataException(
                "The capability probe returned an unknown capability."),
        };
}

internal sealed partial class WindowsWorkerResourceSampler(
    ServiceConfiguration configuration) : IWindowsWorkerResourceSampler
{
    private readonly ServiceConfiguration configuration = configuration
        ?? throw new ArgumentNullException(nameof(configuration));

    public WorkerResourceCapacity Sample()
    {
        if (!OperatingSystem.IsWindows())
        {
            throw new PlatformNotSupportedException(
                "Windows worker resource sampling requires Windows.");
        }

        var memory = new MemoryStatus
        {
            Length = checked((uint)Marshal.SizeOf<MemoryStatus>()),
        };
        if (!NativeMethods.GlobalMemoryStatusEx(ref memory)
            || memory.TotalPhysical > long.MaxValue
            || memory.AvailablePhysical > long.MaxValue)
        {
            throw new IOException("Windows memory capacity could not be sampled.");
        }

        string root = Path.GetPathRoot(configuration.Node.WorkspaceRoot)
            ?? throw new IOException("The worker workspace volume is unavailable.");
        var drive = new DriveInfo(root);
        if (!drive.IsReady || drive.TotalSize <= 0)
        {
            throw new IOException("The worker workspace volume is unavailable.");
        }

        int processors = Math.Max(1, Environment.ProcessorCount);
        return new WorkerResourceCapacity(
            processors,
            processors,
            checked((long)memory.TotalPhysical),
            checked((long)memory.AvailablePhysical),
            drive.TotalSize,
            drive.AvailableFreeSpace,
            configuration.Slots.RvtConversions,
            configuration.Slots.IfcConversions,
            configuration.Slots.SourceDownloads,
            configuration.Slots.ArtifactUploads);
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct MemoryStatus
    {
        internal uint Length;
        internal uint MemoryLoad;
        internal ulong TotalPhysical;
        internal ulong AvailablePhysical;
        internal ulong TotalPageFile;
        internal ulong AvailablePageFile;
        internal ulong TotalVirtual;
        internal ulong AvailableVirtual;
        internal ulong AvailableExtendedVirtual;
    }

    private static partial class NativeMethods
    {
        [LibraryImport("kernel32.dll", SetLastError = true)]
        [return: MarshalAs(UnmanagedType.Bool)]
        internal static partial bool GlobalMemoryStatusEx(ref MemoryStatus status);
    }
}
