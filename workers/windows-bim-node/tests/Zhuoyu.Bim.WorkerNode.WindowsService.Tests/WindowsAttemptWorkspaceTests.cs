using System.Text.Json;
using Zhuoyu.Bim.WorkerNode.WindowsService;
using Xunit;

namespace Zhuoyu.Bim.WorkerNode.WindowsService.Tests;

public sealed class WindowsAttemptWorkspaceTests : IDisposable
{
    private readonly string root = Path.Combine(
        Path.GetTempPath(),
        "zhuoyu-worker-service-tests",
        Guid.NewGuid().ToString("N"));

    [Fact]
    public void CreatesOnePrivateDirectoryWithAnExactIdentityMarker()
    {
        var workspace = new WindowsAttemptWorkspace(
            Path.Combine(root, "active"),
            Path.Combine(root, "quarantine"),
            new RecordingWorkspaceSecurity());
        AttemptWorkspaceIdentity identity = CreateIdentity('a');

        AttemptWorkspaceLease lease = workspace.Create(identity);

        Assert.True(Directory.Exists(lease.DirectoryPath));
        Assert.True(File.Exists(lease.IdentityMarkerPath));
        Assert.Equal(identity.AttemptHandle, Path.GetFileName(lease.DirectoryPath));
        using JsonDocument marker = JsonDocument.Parse(
            File.ReadAllBytes(lease.IdentityMarkerPath));
        Assert.Equal(
            identity.AttemptHandle,
            marker.RootElement.GetProperty("attemptHandle").GetString());
        Assert.Equal(
            identity.SourceSha256,
            marker.RootElement.GetProperty("sourceSha256").GetString());
        Assert.Equal(
            identity.NodeId,
            marker.RootElement.GetProperty("nodeId").GetString());
        Assert.Equal(
            identity.LeaseEpoch,
            marker.RootElement.GetProperty("leaseEpoch").GetInt64());
        Assert.Equal(
            identity.FencingTokenDigest,
            marker.RootElement.GetProperty("fencingTokenDigest").GetString());
        Assert.DoesNotContain("credential", File.ReadAllText(lease.IdentityMarkerPath));
    }

    [Fact]
    public void AtomicallyMovesTheWholeAttemptIntoQuarantine()
    {
        string activeRoot = Path.Combine(root, "active");
        string quarantineRoot = Path.Combine(root, "quarantine");
        var workspace = new WindowsAttemptWorkspace(
            activeRoot,
            quarantineRoot,
            new RecordingWorkspaceSecurity());
        AttemptWorkspaceLease lease = workspace.Create(CreateIdentity('b'));
        File.WriteAllText(Path.Combine(lease.DirectoryPath, "model.ifc"), "IFC");

        QuarantinedAttemptWorkspace quarantined = workspace.Quarantine(lease);

        Assert.False(Directory.Exists(lease.DirectoryPath));
        Assert.Equal(
            Path.Combine(quarantineRoot, lease.Identity.AttemptHandle),
            quarantined.DirectoryPath);
        Assert.True(File.Exists(Path.Combine(quarantined.DirectoryPath, "model.ifc")));
        Assert.True(File.Exists(quarantined.IdentityMarkerPath));
    }

    [Fact]
    public void RefusesToQuarantineAWorkspaceContainingASymbolicLink()
    {
        if (OperatingSystem.IsWindows())
        {
            return;
        }

        var workspace = new WindowsAttemptWorkspace(
            Path.Combine(root, "active"),
            Path.Combine(root, "quarantine"),
            new RecordingWorkspaceSecurity());
        AttemptWorkspaceLease lease = workspace.Create(CreateIdentity('c'));
        string outside = Path.Combine(root, "outside");
        Directory.CreateDirectory(outside);
        Directory.CreateSymbolicLink(
            Path.Combine(lease.DirectoryPath, "escape"),
            outside);

        InvalidDataException error = Assert.Throws<InvalidDataException>(
            () => workspace.Quarantine(lease));

        Assert.Contains("symbolic", error.Message, StringComparison.OrdinalIgnoreCase);
        Assert.True(Directory.Exists(lease.DirectoryPath));
    }

    [Fact]
    public void RepeatingQuarantineAfterRestartReturnsTheSameDirectory()
    {
        string activeRoot = Path.Combine(root, "active");
        string quarantineRoot = Path.Combine(root, "quarantine");
        var beforeRestart = new WindowsAttemptWorkspace(
            activeRoot,
            quarantineRoot,
            new RecordingWorkspaceSecurity());
        AttemptWorkspaceLease lease = beforeRestart.Create(CreateIdentity('d'));
        QuarantinedAttemptWorkspace first = beforeRestart.Quarantine(lease);
        var afterRestart = new WindowsAttemptWorkspace(
            activeRoot,
            quarantineRoot,
            new RecordingWorkspaceSecurity());

        QuarantinedAttemptWorkspace repeated = afterRestart.Quarantine(lease);

        Assert.Equal(first, repeated);
    }

    [Fact]
    public void RestoresTheExactQuarantinedWorkspaceForRecovery()
    {
        string activeRoot = Path.Combine(root, "active");
        string quarantineRoot = Path.Combine(root, "quarantine");
        var workspace = new WindowsAttemptWorkspace(
            activeRoot,
            quarantineRoot,
            new RecordingWorkspaceSecurity());
        AttemptWorkspaceLease lease = workspace.Create(CreateIdentity('7'));
        File.WriteAllText(Path.Combine(lease.DirectoryPath, "model.ifc"), "IFC");
        QuarantinedAttemptWorkspace quarantined = workspace.Quarantine(lease);

        AttemptWorkspaceLease restored = workspace.Restore(quarantined);

        Assert.Equal(lease, restored);
        Assert.True(File.Exists(Path.Combine(restored.DirectoryPath, "model.ifc")));
        Assert.Empty(workspace.DiscoverQuarantined());
        Assert.Equal([restored], workspace.DiscoverActive());
    }

    [Fact]
    public void RefusesToRestoreWhenTheAttemptAlsoExistsInTheActiveRoot()
    {
        string activeRoot = Path.Combine(root, "active");
        string quarantineRoot = Path.Combine(root, "quarantine");
        var workspace = new WindowsAttemptWorkspace(
            activeRoot,
            quarantineRoot,
            new RecordingWorkspaceSecurity());
        AttemptWorkspaceLease lease = workspace.Create(CreateIdentity('8'));
        QuarantinedAttemptWorkspace quarantined = workspace.Quarantine(lease);
        _ = workspace.Create(lease.Identity);

        IOException error = Assert.Throws<IOException>(
            () => workspace.Restore(quarantined));

        Assert.Contains("both", error.Message, StringComparison.OrdinalIgnoreCase);
    }

    [Fact]
    public void ConstructorRejectsOverlappingRootsEvenWithoutOptionsValidation()
    {
        string activeRoot = Path.Combine(root, "active");

        ArgumentException error = Assert.Throws<ArgumentException>(
            () => new WindowsAttemptWorkspace(
                activeRoot,
                Path.Combine(activeRoot, "quarantine"),
                new RecordingWorkspaceSecurity()));

        Assert.Contains("overlap", error.Message, StringComparison.OrdinalIgnoreCase);
    }

    [Fact]
    public void RejectsAForgedLeaseThatPointsOutsideTheActiveRoot()
    {
        var workspace = new WindowsAttemptWorkspace(
            Path.Combine(root, "active"),
            Path.Combine(root, "quarantine"),
            new RecordingWorkspaceSecurity());
        AttemptWorkspaceLease lease = workspace.Create(CreateIdentity('e'));
        string outside = Path.Combine(root, "outside");
        Directory.CreateDirectory(outside);
        AttemptWorkspaceLease forged = lease with
        {
            DirectoryPath = outside,
            IdentityMarkerPath = Path.Combine(outside, ".attempt-identity.json"),
        };

        InvalidDataException error = Assert.Throws<InvalidDataException>(
            () => workspace.Quarantine(forged));

        Assert.Contains("escaped", error.Message, StringComparison.OrdinalIgnoreCase);
        Assert.True(Directory.Exists(lease.DirectoryPath));
    }

    [Fact]
    public void AppliesAndRevalidatesSecurityAcrossCreateAndQuarantine()
    {
        var security = new RecordingWorkspaceSecurity();
        string activeRoot = Path.Combine(root, "active");
        string quarantineRoot = Path.Combine(root, "quarantine");
        var workspace = new WindowsAttemptWorkspace(
            activeRoot,
            quarantineRoot,
            security);

        AttemptWorkspaceLease lease = workspace.Create(CreateIdentity('f'));
        _ = workspace.Quarantine(lease);

        Assert.Contains(
            $"prepare:Root:{activeRoot}",
            security.Events);
        Assert.Contains(
            $"prepare:Root:{quarantineRoot}",
            security.Events);
        Assert.Contains(
            $"prepare:AttemptDirectory:{lease.DirectoryPath}",
            security.Events);
        Assert.Contains(
            $"prepare:IdentityMarker:{lease.IdentityMarkerPath}",
            security.Events);
        Assert.Contains(
            $"validate:AttemptDirectory:{lease.DirectoryPath}",
            security.Events);
        Assert.Contains(
            $"validate:IdentityMarker:{lease.IdentityMarkerPath}",
            security.Events);
        Assert.Contains(
            $"validate:AttemptDirectory:{Path.Combine(quarantineRoot, lease.Identity.AttemptHandle)}",
            security.Events);
    }

    [Fact]
    public void RejectsAnOversizedIdentityMarkerBeforeJsonParsing()
    {
        var security = new RecordingWorkspaceSecurity();
        var workspace = new WindowsAttemptWorkspace(
            Path.Combine(root, "active"),
            Path.Combine(root, "quarantine"),
            security);
        AttemptWorkspaceIdentity identity = CreateIdentity('1');
        AttemptWorkspaceLease lease = workspace.Create(identity);
        File.WriteAllBytes(lease.IdentityMarkerPath, new byte[4097]);

        InvalidDataException error = Assert.Throws<InvalidDataException>(
            () => workspace.Create(identity));

        Assert.Contains("size", error.Message, StringComparison.OrdinalIgnoreCase);
    }

    [Fact]
    public void DiscoversValidatedActiveAndQuarantinedAttemptsAfterRestart()
    {
        string activeRoot = Path.Combine(root, "active");
        string quarantineRoot = Path.Combine(root, "quarantine");
        var beforeRestart = new WindowsAttemptWorkspace(
            activeRoot,
            quarantineRoot,
            new RecordingWorkspaceSecurity());
        AttemptWorkspaceLease first = beforeRestart.Create(CreateIdentity('2'));
        AttemptWorkspaceLease second = beforeRestart.Create(CreateIdentity('3'));
        _ = beforeRestart.Quarantine(second);

        var afterRestart = new WindowsAttemptWorkspace(
            activeRoot,
            quarantineRoot,
            new RecordingWorkspaceSecurity());

        Assert.Equal([first], afterRestart.DiscoverActive());
        Assert.Equal(
            [
                new QuarantinedAttemptWorkspace(
                    second.Identity,
                    Path.Combine(quarantineRoot, second.Identity.AttemptHandle),
                    Path.Combine(
                        quarantineRoot,
                        second.Identity.AttemptHandle,
                        ".attempt-identity.json")),
            ],
            afterRestart.DiscoverQuarantined());
    }

    [Fact]
    public void DiscoveryFailsClosedForAnUnknownRootEntry()
    {
        string activeRoot = Path.Combine(root, "active");
        var workspace = new WindowsAttemptWorkspace(
            activeRoot,
            Path.Combine(root, "quarantine"),
            new RecordingWorkspaceSecurity());
        _ = workspace.Create(CreateIdentity('4'));
        Directory.CreateDirectory(Path.Combine(activeRoot, "unowned-directory"));

        InvalidDataException error = Assert.Throws<InvalidDataException>(
            () => workspace.DiscoverActive());

        Assert.Contains("unknown", error.Message, StringComparison.OrdinalIgnoreCase);
    }

    public void Dispose()
    {
        if (Directory.Exists(root))
        {
            Directory.Delete(root, recursive: true);
        }
    }

    private static AttemptWorkspaceIdentity CreateIdentity(char value) => new(
        "bimnode_" + new string(value, 64),
        "bimattempt_" + new string(value, 64),
        "bimjob_" + new string(value, 64),
        1,
        new string(value, 64),
        "bimsource_" + new string(value, 64),
        new string(value, 64),
        new string(value, 64));

    private sealed class RecordingWorkspaceSecurity
        : IAttemptWorkspaceSecurity
    {
        public List<string> Events { get; } = [];

        public void Prepare(
            string rootDirectory,
            string path,
            AttemptWorkspacePathKind kind)
        {
            Events.Add($"prepare:{kind}:{path}");
            if (kind == AttemptWorkspacePathKind.Root)
            {
                Directory.CreateDirectory(path);
            }
        }

        public void Validate(
            string rootDirectory,
            string path,
            AttemptWorkspacePathKind kind) =>
            Events.Add($"validate:{kind}:{path}");
    }
}
