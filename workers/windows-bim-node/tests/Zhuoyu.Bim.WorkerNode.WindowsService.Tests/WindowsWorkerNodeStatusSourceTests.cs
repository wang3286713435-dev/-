using Zhuoyu.Bim.WorkerNode.Core;
using Zhuoyu.Bim.WorkerNode.WindowsService;
using Xunit;

namespace Zhuoyu.Bim.WorkerNode.WindowsService.Tests;

public sealed class WindowsWorkerNodeStatusSourceTests
{
    [Fact]
    public async Task NeverAdvertisesRevitBridgeOrRvtCapacity()
    {
        string root = Path.GetPathRoot(Path.GetTempPath())!;
        string helperDigest = new('a', 64);
        string imageDigest = new('b', 64);
        string bridgeDigest = new('c', 64);
        string wsl = Path.Combine(root, "tools", "wsl.exe");
        string powershell = Path.Combine(root, "tools", "powershell.exe");
        string bridge = Path.Combine(root, "tools", "revit-bridge.exe");
        var node = new WorkerNodeOptions
        {
            NodeId = "bimnode_" + new string('d', 64),
            WorkspaceRoot = Path.Combine(root, "zhuoyu-test", "active"),
            QuarantineRoot = Path.Combine(root, "zhuoyu-test", "quarantine"),
            WindowsServiceSid = "S-1-5-80-1-2-3-4-5",
            WslExecutablePath = wsl,
            PowerShellExecutablePath = powershell,
            DedicatedWslDistribution = "ZhuoyuBimWorker",
            WslWorkspaceRoot = "/srv/zhuoyu-bim-worker",
            WslPythonExecutablePath = "/usr/bin/python3",
            WslDockerExecutablePath = "/usr/bin/docker",
            IfcHelperPath = "/opt/zhuoyu/ifc_helper.py",
            IfcHelperSha256 = helperDigest,
            IfcContainerImage = "zhuoyu/ifc@sha256:" + imageDigest,
            RevitBridgeExecutablePath = bridge,
            RevitBridgeExecutableSha256 = bridgeDigest,
            RevitBridgeVersion = "1.0.0",
            RevitExporterVersion = "1.0.0",
        };
        var environment = new BothCapabilitiesEnvironment(
            powershell,
            wsl,
            bridge,
            bridgeDigest,
            helperDigest,
            imageDigest);
        var configuration = new ServiceConfiguration(
            node,
            Path.Combine(root, "zhuoyu-test", "state"),
            "1.0.0",
            new string('e', 64),
            new WindowsBimWorkerClientOptions(
                new Uri("https://worker.invalid/"),
                new string('A', 40)),
            new WorkerSlotLimits(1, 1, 1, 1),
            TimeSpan.FromSeconds(2),
            TimeSpan.FromSeconds(5),
            TimeSpan.FromSeconds(2),
            TimeSpan.FromSeconds(60),
            TimeSpan.FromSeconds(30))
        { Enabled = true };
        var resources = new WorkerResourceCapacity(
            8,
            16,
            64L * 1024 * 1024 * 1024,
            48L * 1024 * 1024 * 1024,
            1024L * 1024 * 1024 * 1024,
            768L * 1024 * 1024 * 1024,
            MaxRvtSlots: 1,
            MaxIfcSlots: 1,
            MaxDownloadSlots: 1,
            MaxUploadSlots: 1);
        var source = new WindowsWorkerNodeStatusSource(
            configuration,
            new WindowsNodeCapabilityProbe(node, environment),
            new FixedResourceSampler(resources));

        WorkerServiceStatus status = await source.ProbeStartupAsync(
            CancellationToken.None);

        Assert.Equal(
            [WorkerNodeCapability.IFC_OPEN_SOURCE],
            status.CapabilityReport.Capabilities);
        Assert.Equal(0, status.CapabilityReport.Resources.MaxRvtSlots);
        Assert.Equal(0, status.ClaimCapacity.AvailableRvtSlots);
        Assert.DoesNotContain(
            WorkerNodeCapability.REVIT_BRIDGE,
            status.ClaimCapacity.Capabilities);
    }

    private sealed class FixedResourceSampler(WorkerResourceCapacity capacity)
        : IWindowsWorkerResourceSampler
    {
        public WorkerResourceCapacity Sample() => capacity;
    }

    private sealed class BothCapabilitiesEnvironment : IWindowsCapabilityEnvironment
    {
        private readonly HashSet<string> files;
        private readonly string bridge;
        private readonly string bridgeDigest;
        private readonly Queue<CapabilityCommandResult> results;

        public BothCapabilitiesEnvironment(
            string powershell,
            string wsl,
            string bridge,
            string bridgeDigest,
            string helperDigest,
            string imageDigest)
        {
            files = new(StringComparer.OrdinalIgnoreCase)
            {
                powershell,
                wsl,
                bridge,
            };
            this.bridge = bridge;
            this.bridgeDigest = bridgeDigest;
            results = new Queue<CapabilityCommandResult>(
            [
                new(0, "1\n"),
                new(0, "ZhuoyuBimWorker    Running    2"),
                new(0, "ext2/ext3\n"),
                new(0, $"{helperDigest}  /opt/zhuoyu/ifc_helper.py\n"),
                new(0, $"[\"zhuoyu/ifc@sha256:{imageDigest}\"]\n"),
                new(0, "{\"ready\":true,\"authenticated\":true,\"licensed\":true,\"bridgeVersion\":\"1.0.0\",\"exporterVersion\":\"1.0.0\"}"),
            ]);
        }

        public bool IsWindows => true;

        public bool FileExists(string path) => files.Contains(path);

        public bool IsReparsePoint(string path) => false;

        public string ComputeFileSha256(string path) =>
            StringComparer.OrdinalIgnoreCase.Equals(path, bridge)
                ? bridgeDigest
                : new string('0', 64);

        public bool IsWorkspaceRootSecure(string path, string serviceSid) => true;

        public double GetAvailablePhysicalMemoryFraction() => 0.75;

        public double GetAvailableDiskFraction(string path) => 0.75;

        public Task<CapabilityCommandResult> RunAsync(
            string fileName,
            IReadOnlyList<string> arguments,
            TimeSpan timeout,
            int maximumOutputBytes,
            CancellationToken cancellationToken) =>
            Task.FromResult(results.Dequeue());
    }
}
