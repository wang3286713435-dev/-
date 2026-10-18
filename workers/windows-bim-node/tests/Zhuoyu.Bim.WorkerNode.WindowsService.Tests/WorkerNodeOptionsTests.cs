using Zhuoyu.Bim.WorkerNode.WindowsService;
using Xunit;

namespace Zhuoyu.Bim.WorkerNode.WindowsService.Tests;

public sealed class WorkerNodeOptionsTests
{
    [Fact]
    public void AcceptsADedicatedLocalAccountSidForTheWorkerIdentity()
    {
        const string localAccountSid = "S-1-5-21-1-2-3-1005";

        string validated = WindowsNtfsAttemptWorkspaceSecurity
            .RequireWindowsServiceSid(localAccountSid);

        Assert.Equal(localAccountSid, validated);
    }

    [Fact]
    public void DedicatedLocalAccountUsesMachineBoundHostAttemptState()
    {
        System.Security.Cryptography.DataProtectionScope scope =
            DpapiIfcHostAttemptStateStore.DpapiScopeForWorkerIdentity(
                "S-1-5-21-1-2-3-1005");

        Assert.Equal(
            System.Security.Cryptography.DataProtectionScope.LocalMachine,
            scope);
    }

    [Fact]
    public void AcceptsOneLocalSameVolumeWorkspacePair()
    {
        string volumeRoot = Path.GetPathRoot(Path.GetTempPath())!;
        var options = new WorkerNodeOptions
        {
            NodeId = "bimnode_" + new string('a', 64),
            WorkspaceRoot = Path.Combine(volumeRoot, "zhuoyu-worker", "active"),
            QuarantineRoot = Path.Combine(volumeRoot, "zhuoyu-worker", "quarantine"),
            MaxConcurrentAttempts = 2,
        };

        WorkerNodeOptions validated = options.Validate();

        Assert.Same(options, validated);
    }

    [Fact]
    public void RejectsOverlappingWorkspaceAndQuarantineRoots()
    {
        string volumeRoot = Path.GetPathRoot(Path.GetTempPath())!;
        string workspace = Path.Combine(volumeRoot, "zhuoyu-worker", "active");
        var options = new WorkerNodeOptions
        {
            NodeId = "bimnode_" + new string('a', 64),
            WorkspaceRoot = workspace,
            QuarantineRoot = Path.Combine(workspace, "quarantine"),
        };

        ArgumentException error = Assert.Throws<ArgumentException>(options.Validate);

        Assert.Contains("overlap", error.Message, StringComparison.OrdinalIgnoreCase);
    }

    [Fact]
    public void RejectsRelativeRevitBridgeExecutablePath()
    {
        string volumeRoot = Path.GetPathRoot(Path.GetTempPath())!;
        var options = new WorkerNodeOptions
        {
            NodeId = "bimnode_" + new string('a', 64),
            WorkspaceRoot = Path.Combine(volumeRoot, "zhuoyu-worker", "active"),
            QuarantineRoot = Path.Combine(volumeRoot, "zhuoyu-worker", "quarantine"),
            RevitBridgeExecutablePath = Path.Combine("tools", "bridge.exe"),
        };

        ArgumentException error = Assert.Throws<ArgumentException>(options.Validate);

        Assert.Equal("RevitBridgeExecutablePath", error.ParamName);
    }

    [Fact]
    public void RejectsRelativeWslExecutablePath()
    {
        string volumeRoot = Path.GetPathRoot(Path.GetTempPath())!;
        var options = new WorkerNodeOptions
        {
            NodeId = "bimnode_" + new string('a', 64),
            WorkspaceRoot = Path.Combine(volumeRoot, "zhuoyu-worker", "active"),
            QuarantineRoot = Path.Combine(volumeRoot, "zhuoyu-worker", "quarantine"),
            WslExecutablePath = "wsl.exe",
        };

        ArgumentException error = Assert.Throws<ArgumentException>(options.Validate);

        Assert.Equal("WslExecutablePath", error.ParamName);
    }

    [Fact]
    public void RejectsRelativeDockerExecutablePath()
    {
        string volumeRoot = Path.GetPathRoot(Path.GetTempPath())!;
        var options = new WorkerNodeOptions
        {
            NodeId = "bimnode_" + new string('a', 64),
            WorkspaceRoot = Path.Combine(volumeRoot, "zhuoyu-worker", "active"),
            QuarantineRoot = Path.Combine(volumeRoot, "zhuoyu-worker", "quarantine"),
            DockerExecutablePath = "docker.exe",
        };

        ArgumentException error = Assert.Throws<ArgumentException>(options.Validate);

        Assert.Equal("DockerExecutablePath", error.ParamName);
    }

    [Fact]
    public void RejectsAnAmbiguousUnencryptedWorkspaceWaiver()
    {
        string volumeRoot = Path.GetPathRoot(Path.GetTempPath())!;
        var options = new WorkerNodeOptions
        {
            NodeId = "bimnode_" + new string('a', 64),
            WorkspaceRoot = Path.Combine(volumeRoot, "zhuoyu-worker", "active"),
            QuarantineRoot = Path.Combine(
                volumeRoot,
                "zhuoyu-worker",
                "quarantine"),
            UnencryptedWorkspaceRiskAcceptanceId = "yes",
        };

        ArgumentException error = Assert.Throws<ArgumentException>(
            options.Validate);

        Assert.Equal(
            "UnencryptedWorkspaceRiskAcceptanceId",
            error.ParamName);
    }
}
