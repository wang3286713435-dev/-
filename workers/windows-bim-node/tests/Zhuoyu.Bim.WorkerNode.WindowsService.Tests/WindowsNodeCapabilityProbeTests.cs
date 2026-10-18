using Zhuoyu.Bim.WorkerNode.WindowsService;
using Xunit;

namespace Zhuoyu.Bim.WorkerNode.WindowsService.Tests;

public sealed class WindowsNodeCapabilityProbeTests
{
    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public void DecodesRedirectedWslUtf16Output(bool includeBom)
    {
        const string listing = "ZhuoyuBimWorker    Running    2\r\n";
        byte[] body = System.Text.Encoding.Unicode.GetBytes(listing);
        byte[] encoded = includeBom
            ? System.Text.Encoding.Unicode.GetPreamble().Concat(body).ToArray()
            : body;

        string decoded = ProcessWindowsCapabilityEnvironment
            .DecodeCommandOutput(encoded);

        Assert.Equal(listing, decoded);
        Assert.DoesNotContain('\0', decoded);
    }

    [Fact]
    public void AcceptsOnlyThePinnedDigestAfterSafeWslTextNormalization()
    {
        string expected = new('a', 64);
        string interleaved = string.Concat(expected.Select(value => value + "\0"));

        Assert.True(WindowsNodeCapabilityProbe.OutputStartsWithDigest(
            "\ufeff" + interleaved + " \0 /opt/helper.py\r\n",
            expected));
        Assert.False(WindowsNodeCapabilityProbe.OutputStartsWithDigest(
            new string('b', 64) + "  /opt/helper.py\n",
            expected));
    }

    [Fact]
    public async Task DoesNotAdvertiseCapabilitiesWhenPrerequisitesAreMissing()
    {
        var environment = new StubCapabilityEnvironment
        {
            IsWindows = true,
        };
        var options = new WorkerNodeOptions
        {
            RevitBridgeExecutablePath = "/tools/revit-bridge.exe",
            WslExecutablePath = "/tools/wsl.exe",
            DockerExecutablePath = "/tools/docker.exe",
        };
        var probe = new WindowsNodeCapabilityProbe(options, environment);

        WindowsNodeCapabilityReport report = await probe.ProbeAsync(
            CancellationToken.None);

        Assert.Empty(report.Capabilities);
        Assert.False(report.RevitBridgeAvailable);
        Assert.False(report.Wsl2Available);
        Assert.False(report.DockerLinuxEngineAvailable);
        Assert.Empty(environment.Commands);
    }

    [Fact]
    public async Task AdvertisesIfcOnlyAfterEveryDedicatedAdmissionCheckPasses()
    {
        string localRoot = Path.GetPathRoot(Path.GetTempPath())!;
        string wsl = Path.Combine(localRoot, "tools", "wsl.exe");
        string powershell = Path.Combine(localRoot, "tools", "powershell.exe");
        string helperDigest = new string('a', 64);
        string imageDigest = new string('b', 64);
        string pinnedImage = $"registry.invalid/ifc@sha256:{imageDigest}";
        var environment = new StubCapabilityEnvironment
        {
            IsWindows = true,
            WorkspaceSecure = true,
            AvailableMemoryFraction = 0.45,
            AvailableDiskFraction = 0.62,
            ExistingFiles =
            {
                wsl,
                powershell,
            },
            Results = new Queue<CapabilityCommandResult>(
            [
                new CapabilityCommandResult(0, "1\n"),
                new CapabilityCommandResult(0, "ZhuoyuBimWorker    Running    2"),
                new CapabilityCommandResult(0, "ext2/ext3\n"),
                new CapabilityCommandResult(0, $"{helperDigest}  /opt/zhuoyu/ifc_helper.py\n"),
                new CapabilityCommandResult(
                    0,
                    $"[\"{pinnedImage}\"]\n"),
            ]),
        };
        var options = new WorkerNodeOptions
        {
            WorkspaceRoot = Path.Combine(localRoot, "workspace", "active"),
            QuarantineRoot = Path.Combine(localRoot, "workspace", "quarantine"),
            WindowsServiceSid = "S-1-5-80-1-2-3-4-5",
            WslExecutablePath = wsl,
            PowerShellExecutablePath = powershell,
            DedicatedWslDistribution = "ZhuoyuBimWorker",
            WslWorkspaceRoot = "/var/lib/zhuoyu-bim-worker",
            WslPythonExecutablePath = "/usr/bin/python3",
            WslDockerExecutablePath = "/usr/bin/docker",
            IfcHelperPath = "/opt/zhuoyu/ifc_helper.py",
            IfcHelperSha256 = helperDigest,
            IfcContainerImage = pinnedImage,
        };
        var probe = new WindowsNodeCapabilityProbe(options, environment);

        WindowsNodeCapabilityReport report = await probe.ProbeAsync(
            CancellationToken.None);

        Assert.Equal(
            [Zhuoyu.Bim.WorkerNode.Protocol.V1.NodeCapability.IFC_OPEN_SOURCE],
            report.Capabilities);
        Assert.True(report.Wsl2Available);
        Assert.True(report.DockerLinuxEngineAvailable);
        Assert.True(report.WorkspaceStorageSecure);
        Assert.True(report.ResourceHeadroomAvailable);
        Assert.True(report.IfcHelperVerified);
        Assert.True(report.IfcImageVerified);
        Assert.Collection(
            environment.Commands,
            command => Assert.Equal(
                ["-NoLogo", "-NoProfile", "-NonInteractive", "-Command", "$v=Get-BitLockerVolume -MountPoint '" + localRoot + "'; [int]$v.ProtectionStatus"],
                command.Arguments),
            command => Assert.Equal(
                ["--list", "--verbose"],
                command.Arguments),
            command => Assert.Equal(
                ["--distribution", "ZhuoyuBimWorker", "--exec", "/usr/bin/stat", "--file-system", "--format=%T", "/var/lib/zhuoyu-bim-worker"],
                command.Arguments),
            command => Assert.Equal(
                ["--distribution", "ZhuoyuBimWorker", "--exec", "/usr/bin/sha256sum", "/opt/zhuoyu/ifc_helper.py"],
                command.Arguments),
            command => Assert.Equal(
                ["--distribution", "ZhuoyuBimWorker", "--exec", "/usr/bin/docker", "image", "inspect", "--format={{json .RepoDigests}}", pinnedImage],
                command.Arguments));
        Assert.All(environment.Commands, command =>
        {
            Assert.Equal(TimeSpan.FromSeconds(10), command.Timeout);
            Assert.Equal(32768, command.MaximumOutputBytes);
        });
    }

    [Fact]
    public async Task AllowsOneKnownUnencryptedCompanyNodeOnlyWithExplicitRiskAcceptance()
    {
        string localRoot = Path.GetPathRoot(Path.GetTempPath())!;
        string wsl = Path.Combine(localRoot, "tools", "wsl.exe");
        string powershell = Path.Combine(localRoot, "tools", "powershell.exe");
        string helperDigest = new string('a', 64);
        string imageDigest = new string('b', 64);
        string pinnedImage = $"registry.invalid/ifc@sha256:{imageDigest}";
        var environment = new StubCapabilityEnvironment
        {
            IsWindows = true,
            WorkspaceSecure = true,
            AvailableMemoryFraction = 0.45,
            AvailableDiskFraction = 0.62,
            ExistingFiles =
            {
                wsl,
                powershell,
            },
            Results = new Queue<CapabilityCommandResult>(
            [
                new CapabilityCommandResult(0, "ZhuoyuBimWorker    Running    2"),
                new CapabilityCommandResult(0, "ext2/ext3\n"),
                new CapabilityCommandResult(
                    0,
                    $"{helperDigest}  /opt/zhuoyu/ifc_helper.py\n"),
                new CapabilityCommandResult(0, $"[\"{pinnedImage}\"]\n"),
            ]),
        };
        var options = new WorkerNodeOptions
        {
            WorkspaceRoot = Path.Combine(localRoot, "workspace", "active"),
            QuarantineRoot = Path.Combine(localRoot, "workspace", "quarantine"),
            WindowsServiceSid = "S-1-5-80-1-2-3-4-5",
            WslExecutablePath = wsl,
            PowerShellExecutablePath = powershell,
            DedicatedWslDistribution = "ZhuoyuBimWorker",
            WslWorkspaceRoot = "/var/lib/zhuoyu-bim-worker",
            WslPythonExecutablePath = "/usr/bin/python3",
            WslDockerExecutablePath = "/usr/bin/docker",
            IfcHelperPath = "/opt/zhuoyu/ifc_helper.py",
            IfcHelperSha256 = helperDigest,
            IfcContainerImage = pinnedImage,
            UnencryptedWorkspaceRiskAcceptanceId =
                "riskaccept_20260810_company_local_low_concurrency",
        };

        WindowsNodeCapabilityReport report = await new WindowsNodeCapabilityProbe(
            options,
            environment).ProbeAsync(CancellationToken.None);

        Assert.True(
            report.Capabilities.Contains(
                Zhuoyu.Bim.WorkerNode.Protocol.V1.NodeCapability.IFC_OPEN_SOURCE),
            "failureCodes=" + string.Join(',', report.FailureCodes)
                + ";commands=" + string.Join(';',
                    environment.Commands.Select(command =>
                        string.Join(' ', command.Arguments))));
        Assert.DoesNotContain("BITLOCKER_NOT_PROTECTED", report.FailureCodes);
        Assert.DoesNotContain(
            environment.Commands,
            command => StringComparer.OrdinalIgnoreCase.Equals(
                command.FileName,
                powershell));
    }

    [Fact]
    public async Task ReportsDedicatedWslDistroUnavailableWithoutLeakingProbeOutput()
    {
        string localRoot = Path.GetPathRoot(Path.GetTempPath())!;
        string wsl = Path.Combine(localRoot, "tools", "wsl.exe");
        var environment = new StubCapabilityEnvironment
        {
            IsWindows = true,
            WorkspaceSecure = true,
            AvailableMemoryFraction = 0.80,
            AvailableDiskFraction = 0.80,
            ExistingFiles = { wsl },
            Results = new Queue<CapabilityCommandResult>(
            [
                new CapabilityCommandResult(
                    0,
                    "untrusted-output Ubuntu Running 2"),
            ]),
        };
        var options = new WorkerNodeOptions
        {
            WorkspaceRoot = Path.Combine(localRoot, "workspace", "active"),
            QuarantineRoot = Path.Combine(localRoot, "workspace", "quarantine"),
            WindowsServiceSid = "S-1-5-80-1-2-3-4-5",
            WslExecutablePath = wsl,
            DedicatedWslDistribution = "ZhuoyuBimWorker",
            WslWorkspaceRoot = "/var/lib/zhuoyu-bim-worker",
            WslPythonExecutablePath = "/usr/bin/python3",
            WslDockerExecutablePath = "/usr/bin/docker",
            IfcHelperPath = "/opt/zhuoyu/ifc_helper.py",
            IfcHelperSha256 = new string('a', 64),
            IfcContainerImage =
                "registry.invalid/ifc@sha256:" + new string('b', 64),
            UnencryptedWorkspaceRiskAcceptanceId =
                "riskaccept_company_local_20260810",
        };

        WindowsNodeCapabilityReport report = await new WindowsNodeCapabilityProbe(
            options,
            environment).ProbeAsync(CancellationToken.None);

        Assert.Contains(
            "WSL2_DEDICATED_DISTRO_UNAVAILABLE",
            report.FailureCodes);
        Assert.DoesNotContain(
            report.FailureCodes,
            code => code.Contains("Ubuntu", StringComparison.Ordinal));
    }

    [Fact]
    public async Task GenericWslAndDockerAreNotEnoughWithoutPrivateStorageAndPinnedTools()
    {
        var environment = new StubCapabilityEnvironment
        {
            IsWindows = true,
            AvailableMemoryFraction = 0.80,
            AvailableDiskFraction = 0.80,
            ExistingFiles = { "/tools/wsl.exe", "/tools/docker.exe" },
            Results = new Queue<CapabilityCommandResult>(
            [
                new CapabilityCommandResult(0, "Ubuntu    Running    2"),
                new CapabilityCommandResult(0, "linux\n"),
            ]),
        };
        var probe = new WindowsNodeCapabilityProbe(
            new WorkerNodeOptions
            {
                WorkspaceRoot = "/workspace/active",
                QuarantineRoot = "/workspace/quarantine",
                WslExecutablePath = "/tools/wsl.exe",
                DockerExecutablePath = "/tools/docker.exe",
            },
            environment);

        WindowsNodeCapabilityReport report = await probe.ProbeAsync(
            CancellationToken.None);

        Assert.Empty(report.Capabilities);
        Assert.False(report.WorkspaceStorageSecure);
        Assert.False(report.IfcHelperVerified);
        Assert.False(report.IfcImageVerified);
    }

    [Fact]
    public async Task LowMemoryOrDiskFailsClosedEvenWhenToolingPasses()
    {
        string helperDigest = new string('c', 64);
        string imageDigest = new string('d', 64);
        var environment = new StubCapabilityEnvironment
        {
            IsWindows = true,
            WorkspaceSecure = true,
            AvailableMemoryFraction = 0.19,
            AvailableDiskFraction = 0.50,
            ExistingFiles = { "/tools/wsl.exe", "/tools/powershell.exe" },
            Results = new Queue<CapabilityCommandResult>(
            [
                new CapabilityCommandResult(0, "1\n"),
                new CapabilityCommandResult(0, "ZhuoyuBimWorker    Running    2"),
                new CapabilityCommandResult(0, "ext2/ext3\n"),
                new CapabilityCommandResult(0, $"{helperDigest}  /opt/zhuoyu/ifc_helper.py\n"),
                new CapabilityCommandResult(0, $"sha256:{imageDigest}\n"),
            ]),
        };
        var options = new WorkerNodeOptions
        {
            WorkspaceRoot = "/workspace/active",
            QuarantineRoot = "/workspace/quarantine",
            WindowsServiceSid = "S-1-5-80-1-2-3-4-5",
            WslExecutablePath = "/tools/wsl.exe",
            PowerShellExecutablePath = "/tools/powershell.exe",
            DedicatedWslDistribution = "ZhuoyuBimWorker",
            WslWorkspaceRoot = "/var/lib/zhuoyu-bim-worker",
            WslPythonExecutablePath = "/usr/bin/python3",
            WslDockerExecutablePath = "/usr/bin/docker",
            IfcHelperPath = "/opt/zhuoyu/ifc_helper.py",
            IfcHelperSha256 = helperDigest,
            IfcContainerImage = $"registry.invalid/ifc@sha256:{imageDigest}",
        };

        WindowsNodeCapabilityReport report = await new WindowsNodeCapabilityProbe(
            options,
            environment).ProbeAsync(CancellationToken.None);

        Assert.Empty(report.Capabilities);
        Assert.False(report.ResourceHeadroomAvailable);
    }

    [Fact]
    public async Task RejectsRepoDigestFromADifferentRepository()
    {
        string imageDigest = new string('b', 64);
        WindowsNodeCapabilityReport report = await ProbeImageInspectionAsync(
            $"[\"other.invalid/ifc@sha256:{imageDigest}\"]");

        Assert.False(report.IfcImageVerified);
        Assert.DoesNotContain(
            Zhuoyu.Bim.WorkerNode.Protocol.V1.NodeCapability.IFC_OPEN_SOURCE,
            report.Capabilities);
    }

    [Fact]
    public async Task RejectsRepoDigestWithADifferentDigest()
    {
        WindowsNodeCapabilityReport report = await ProbeImageInspectionAsync(
            $"[\"registry.invalid/ifc@sha256:{new string('c', 64)}\"]");

        Assert.False(report.IfcImageVerified);
        Assert.DoesNotContain(
            Zhuoyu.Bim.WorkerNode.Protocol.V1.NodeCapability.IFC_OPEN_SOURCE,
            report.Capabilities);
    }

    [Fact]
    public async Task RejectsMalformedRepoDigestsJson()
    {
        WindowsNodeCapabilityReport report = await ProbeImageInspectionAsync(
            "not-json");

        Assert.False(report.IfcImageVerified);
        Assert.DoesNotContain(
            Zhuoyu.Bim.WorkerNode.Protocol.V1.NodeCapability.IFC_OPEN_SOURCE,
            report.Capabilities);
    }

    [Fact]
    public async Task RejectsConfigImageIdInsteadOfRepoDigestArray()
    {
        WindowsNodeCapabilityReport report = await ProbeImageInspectionAsync(
            $"sha256:{new string('b', 64)}");

        Assert.False(report.IfcImageVerified);
        Assert.DoesNotContain(
            Zhuoyu.Bim.WorkerNode.Protocol.V1.NodeCapability.IFC_OPEN_SOURCE,
            report.Capabilities);
    }

    [Fact]
    public async Task DefaultProbeFailsClosedOutsideWindows()
    {
        if (OperatingSystem.IsWindows())
        {
            return;
        }

        var probe = new WindowsNodeCapabilityProbe(new WorkerNodeOptions());

        WindowsNodeCapabilityReport report = await probe.ProbeAsync(
            CancellationToken.None);

        Assert.Empty(report.Capabilities);
    }

    [Fact]
    public async Task RelativeToolPathsNeverProduceCapabilities()
    {
        var environment = new StubCapabilityEnvironment
        {
            IsWindows = true,
            ExistingFiles =
            {
                "bridge.exe",
                "wsl.exe",
                "docker.exe",
            },
        };
        var probe = new WindowsNodeCapabilityProbe(
            new WorkerNodeOptions
            {
                RevitBridgeExecutablePath = "bridge.exe",
                WslExecutablePath = "wsl.exe",
                DockerExecutablePath = "docker.exe",
            },
            environment);

        WindowsNodeCapabilityReport report = await probe.ProbeAsync(
            CancellationToken.None);

        Assert.Empty(report.Capabilities);
        Assert.Empty(environment.Commands);
    }

    private static async Task<WindowsNodeCapabilityReport>
        ProbeImageInspectionAsync(string imageInspectionOutput)
    {
        string helperDigest = new string('a', 64);
        string imageDigest = new string('b', 64);
        var environment = new StubCapabilityEnvironment
        {
            IsWindows = true,
            WorkspaceSecure = true,
            AvailableMemoryFraction = 0.45,
            AvailableDiskFraction = 0.62,
            ExistingFiles =
            {
                "/tools/wsl.exe",
                "/tools/powershell.exe",
            },
            Results = new Queue<CapabilityCommandResult>(
            [
                new CapabilityCommandResult(0, "1\n"),
                new CapabilityCommandResult(0, "ZhuoyuBimWorker    Running    2"),
                new CapabilityCommandResult(0, "ext2/ext3\n"),
                new CapabilityCommandResult(
                    0,
                    $"{helperDigest}  /opt/zhuoyu/ifc_helper.py\n"),
                new CapabilityCommandResult(0, imageInspectionOutput),
            ]),
        };
        var options = new WorkerNodeOptions
        {
            WorkspaceRoot = "/workspace/active",
            QuarantineRoot = "/workspace/quarantine",
            WindowsServiceSid = "S-1-5-80-1-2-3-4-5",
            WslExecutablePath = "/tools/wsl.exe",
            PowerShellExecutablePath = "/tools/powershell.exe",
            DedicatedWslDistribution = "ZhuoyuBimWorker",
            WslWorkspaceRoot = "/var/lib/zhuoyu-bim-worker",
            WslPythonExecutablePath = "/usr/bin/python3",
            WslDockerExecutablePath = "/usr/bin/docker",
            IfcHelperPath = "/opt/zhuoyu/ifc_helper.py",
            IfcHelperSha256 = helperDigest,
            IfcContainerImage = $"registry.invalid/ifc@sha256:{imageDigest}",
        };

        return await new WindowsNodeCapabilityProbe(
            options,
            environment).ProbeAsync(CancellationToken.None);
    }

    private sealed class StubCapabilityEnvironment : IWindowsCapabilityEnvironment
    {
        public bool IsWindows { get; init; }

        public List<(
            string FileName,
            IReadOnlyList<string> Arguments,
            TimeSpan Timeout,
            int MaximumOutputBytes)> Commands
        {
            get;
        } = [];

        public bool WorkspaceSecure { get; init; }

        public double AvailableMemoryFraction { get; init; }

        public double AvailableDiskFraction { get; init; }

        public HashSet<string> ExistingFiles { get; } =
            new(StringComparer.OrdinalIgnoreCase);

        public Queue<CapabilityCommandResult> Results { get; init; } = new();

        public bool FileExists(string path) => ExistingFiles.Contains(path);

        public bool IsReparsePoint(string path) => false;

        public string ComputeFileSha256(string path) => new string('0', 64);

        public bool IsWorkspaceRootSecure(string path, string serviceSid) =>
            WorkspaceSecure;

        public double GetAvailablePhysicalMemoryFraction() =>
            AvailableMemoryFraction;

        public double GetAvailableDiskFraction(string path) =>
            AvailableDiskFraction;

        public Task<CapabilityCommandResult> RunAsync(
            string fileName,
            IReadOnlyList<string> arguments,
            TimeSpan timeout,
            int maximumOutputBytes,
            CancellationToken cancellationToken)
        {
            Commands.Add((fileName, arguments, timeout, maximumOutputBytes));
            return Task.FromResult(
                Results.Count > 0
                    ? Results.Dequeue()
                    : new CapabilityCommandResult(1, string.Empty));
        }
    }
}
