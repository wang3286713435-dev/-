using Microsoft.Extensions.Configuration;
using Xunit;
using Zhuoyu.Bim.WorkerNode.WindowsService;

namespace Zhuoyu.Bim.WorkerNode.WindowsService.Tests;

public sealed class ServiceConfigurationTests
{
    [Fact]
    public void RejectsMissingGatewayInsteadOfFallingBackToProduction()
    {
        IConfiguration configuration = new ConfigurationBuilder()
            .AddInMemoryCollection(new Dictionary<string, string?>
            {
                ["NodeId"] = "bimnode_" + new string('a', 64),
                ["StateRoot"] = LocalPath("state"),
                ["WorkspaceRoot"] = LocalPath("active"),
                ["QuarantineRoot"] = LocalPath("quarantine"),
                ["WindowsServiceSid"] = "S-1-5-80-1-2-3-4-5",
                ["CertificateThumbprint"] = new string('A', 40),
                ["AgentVersion"] = "1.0.0",
                ["AgentBuildDigest"] = new string('b', 64),
            })
            .Build();

        InvalidOperationException error = Assert.Throws<InvalidOperationException>(
            () => ServiceConfiguration.Load(configuration));

        Assert.Contains("GatewayBaseAddress", error.Message, StringComparison.Ordinal);
        Assert.DoesNotContain("datahub", error.Message, StringComparison.OrdinalIgnoreCase);
    }

    [Fact]
    public void DefaultsToDisabledWorkerWithNoConversionSlots()
    {
        ServiceConfiguration configured = ServiceConfiguration.Load(
            Configuration());

        Assert.False(configured.Enabled);
        Assert.Equal(0, configured.Slots.IfcConversions);
        Assert.Equal(0, configured.Slots.RvtConversions);
        Assert.Equal("https", configured.Client.GatewayBaseAddress.Scheme);
    }

    [Fact]
    public void ExplicitEnableAndIfcSlotAreBothRequiredToClaimWork()
    {
        Dictionary<string, string?> values = Values();
        values["Enabled"] = "true";
        values["MaxIfcSlots"] = "1";

        ServiceConfiguration configured = ServiceConfiguration.Load(
            new ConfigurationBuilder().AddInMemoryCollection(values).Build());

        Assert.True(configured.Enabled);
        Assert.Equal(1, configured.Slots.IfcConversions);
    }

    [Fact]
    public void RejectsAnIfcSlotWhenTheWorkerEnableGateIsClosed()
    {
        Dictionary<string, string?> values = Values();
        values["MaxIfcSlots"] = "1";

        InvalidOperationException error = Assert.Throws<InvalidOperationException>(
            () => ServiceConfiguration.Load(
                new ConfigurationBuilder()
                    .AddInMemoryCollection(values)
                    .Build()));

        Assert.Contains("Enabled", error.Message, StringComparison.Ordinal);
    }

    [Fact]
    public void RejectsAnyConfiguredRvtSlotEvenWithCompleteRevitConfiguration()
    {
        Dictionary<string, string?> values = Values();
        values["MaxIfcSlots"] = "0";
        values["MaxRvtSlots"] = "1";
        values["RevitBridgeExecutablePath"] = LocalPath("revit-bridge.exe");
        values["RevitBridgeExecutableSha256"] = new string('e', 64);
        values["RevitBridgeVersion"] = "1.0.0";
        values["RevitExporterVersion"] = "1.0.0";

        InvalidOperationException error = Assert.Throws<InvalidOperationException>(
            () => ServiceConfiguration.Load(
                new ConfigurationBuilder()
                    .AddInMemoryCollection(values)
                    .Build()));

        Assert.Contains("MaxRvtSlots", error.Message, StringComparison.Ordinal);
    }

    [Fact]
    public void RejectsAnUnencryptedGateway()
    {
        Dictionary<string, string?> values = Values();
        values["GatewayBaseAddress"] = "http://worker.invalid/";

        Assert.Throws<ArgumentException>(() => ServiceConfiguration.Load(
            new ConfigurationBuilder().AddInMemoryCollection(values).Build()));
    }

    [Fact]
    public void RejectsCurrentUserCertificateStoreForWindowsService()
    {
        Dictionary<string, string?> values = Values();
        values["CertificateStoreLocation"] = "CurrentUser";

        InvalidOperationException error = Assert.Throws<InvalidOperationException>(
            () => ServiceConfiguration.Load(
                new ConfigurationBuilder()
                    .AddInMemoryCollection(values)
                    .Build()));

        Assert.Contains(
            "CertificateStoreLocation",
            error.Message,
            StringComparison.Ordinal);
    }

    private static IConfiguration Configuration() =>
        new ConfigurationBuilder()
            .AddInMemoryCollection(Values())
            .Build();

    private static Dictionary<string, string?> Values() => new()
    {
        ["NodeId"] = "bimnode_" + new string('a', 64),
        ["StateRoot"] = LocalPath("state"),
        ["WorkspaceRoot"] = LocalPath("active"),
        ["QuarantineRoot"] = LocalPath("quarantine"),
        ["WindowsServiceSid"] = "S-1-5-80-1-2-3-4-5",
        ["CertificateThumbprint"] = new string('A', 40),
        ["AgentVersion"] = "1.0.0",
        ["AgentBuildDigest"] = new string('b', 64),
        ["GatewayBaseAddress"] = "https://worker.invalid/",
        ["PowerShellExecutablePath"] = LocalPath("powershell.exe"),
        ["WslExecutablePath"] = LocalPath("wsl.exe"),
        ["DedicatedWslDistribution"] = "ZhuoyuBimWorker",
        ["WslWorkspaceRoot"] = "/srv/zhuoyu-bim-worker",
        ["WslPythonExecutablePath"] = "/usr/bin/python3",
        ["WslDockerExecutablePath"] = "/usr/bin/docker",
        ["IfcHelperPath"] = "/opt/zhuoyu/ifc_helper.py",
        ["IfcHelperSha256"] = new string('c', 64),
        ["IfcContainerImage"] = "zhuoyu/ifc@sha256:" + new string('d', 64),
        ["IfcCanonicalConfigDirectory"] = LocalPath("ifc-configs"),
        ["IfcCanonicalConfigReleaseIdentity"] = "ifc-release-1",
    };

    private static string LocalPath(string name) =>
        Path.Combine(Path.GetPathRoot(Path.GetTempPath())!, "zhuoyu-test", name);
}
