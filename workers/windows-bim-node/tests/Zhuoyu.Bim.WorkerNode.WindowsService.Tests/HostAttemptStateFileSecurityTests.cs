using System.Security.AccessControl;
using System.Security.Principal;
using Zhuoyu.Bim.WorkerNode.WindowsService;
using Xunit;

namespace Zhuoyu.Bim.WorkerNode.WindowsService.Tests;

public sealed class HostAttemptStateFileSecurityTests : IDisposable
{
    private readonly string root = Path.Combine(
        Path.GetTempPath(),
        "zhuoyu-host-attempt-state-security-tests",
        Guid.NewGuid().ToString("N"));

    [Fact]
    public void RootMustBePreCreatedByTheInstallerInsteadOfExposedThenHardened()
    {
        if (OperatingSystem.IsWindows()) return;

        string stateRoot = Path.Combine(root, "host-attempts");

        DirectoryNotFoundException error = Assert.Throws<DirectoryNotFoundException>(
            () => PortableHostAttemptStateFileSecurity.Instance.PreparePath(
                stateRoot,
                stateRoot,
                HostAttemptStatePathKind.Root));

        Assert.Contains("installer", error.Message, StringComparison.OrdinalIgnoreCase);
        Assert.False(Directory.Exists(stateRoot));
    }

    [Fact]
    public void TemporaryFileIsEmptyAndOwnerOnlyBeforeAnyPayloadWrite()
    {
        if (OperatingSystem.IsWindows()) return;

        string stateRoot = Path.Combine(root, "host-attempts");
        Directory.CreateDirectory(stateRoot);
        File.SetUnixFileMode(
            stateRoot,
            UnixFileMode.UserRead
                | UnixFileMode.UserWrite
                | UnixFileMode.UserExecute);
        string temporary = Path.Combine(stateRoot, "attempt.state.nonce.tmp");

        PortableHostAttemptStateFileSecurity.Instance.PreparePath(
            stateRoot,
            temporary,
            HostAttemptStatePathKind.Temporary);

        Assert.True(File.Exists(temporary));
        Assert.Equal(0, new FileInfo(temporary).Length);
        Assert.Equal(
            UnixFileMode.UserRead | UnixFileMode.UserWrite,
            File.GetUnixFileMode(temporary));
        PortableHostAttemptStateFileSecurity.Instance.ValidatePath(
            stateRoot,
            temporary,
            HostAttemptStatePathKind.Temporary);
    }

    [Fact]
    public void NtfsOnANonFixedDriveIsRejected()
    {
        InvalidDataException error = Assert.Throws<InvalidDataException>(() =>
            HostAttemptStateVolumeGuard.RequireFixedNtfs(
                isReady: true,
                driveFormat: "NTFS",
                driveType: DriveType.Network));

        Assert.Contains("fixed", error.Message, StringComparison.OrdinalIgnoreCase);
    }

    [Fact]
    public void AtomicWriterValidatesAnEmptyProtectedTemporaryBeforeWriting()
    {
        if (OperatingSystem.IsWindows()) return;

        string stateRoot = Path.Combine(root, "host-attempts");
        Directory.CreateDirectory(stateRoot);
        File.SetUnixFileMode(
            stateRoot,
            UnixFileMode.UserRead
                | UnixFileMode.UserWrite
                | UnixFileMode.UserExecute);
        var security = new RecordingStateFileSecurity();
        var writer = new HostAttemptStateAtomicFileWriter(stateRoot, security);
        string destination = Path.Combine(
            stateRoot,
            "bimattempt_" + new string('b', 64) + ".state");

        writer.Write(destination, [4, 5, 6]);

        Assert.Equal([4, 5, 6], File.ReadAllBytes(destination));
        Assert.Contains(
            "validate:Temporary:0",
            security.Events);
        Assert.True(
            security.Events.IndexOf("prepare:Temporary")
            < security.Events.IndexOf("validate:Temporary:0"));
        Assert.Equal(
            UnixFileMode.UserRead | UnixFileMode.UserWrite,
            File.GetUnixFileMode(destination));
    }

    [Fact]
    public void AtomicWriterFlushesBeforeUsingTheDurableCommitBoundary()
    {
        if (OperatingSystem.IsWindows()) return;

        string stateRoot = Path.Combine(root, "host-attempts");
        Directory.CreateDirectory(stateRoot);
        File.SetUnixFileMode(
            stateRoot,
            UnixFileMode.UserRead
                | UnixFileMode.UserWrite
                | UnixFileMode.UserExecute);
        var durableFileSystem = new RecordingDurableAtomicFileSystem();
        var writer = new HostAttemptStateAtomicFileWriter(
            stateRoot,
            PortableHostAttemptStateFileSecurity.Instance,
            durableFileSystem);
        string destination = Path.Combine(
            stateRoot,
            "bimattempt_" + new string('c', 64) + ".state");

        writer.Write(destination, [7, 8, 9]);

        Assert.Equal(["write-flush", "commit", "read"], durableFileSystem.Events);
        Assert.Equal([7, 8, 9], File.ReadAllBytes(destination));
    }

    [Fact]
    public void AtomicWriterFailsClosedWhenCommittedReadbackDiffers()
    {
        if (OperatingSystem.IsWindows()) return;

        string stateRoot = Path.Combine(root, "host-attempts");
        Directory.CreateDirectory(stateRoot);
        File.SetUnixFileMode(
            stateRoot,
            UnixFileMode.UserRead
                | UnixFileMode.UserWrite
                | UnixFileMode.UserExecute);
        var durableFileSystem = new RecordingDurableAtomicFileSystem
        {
            CorruptReadback = true,
        };
        var writer = new HostAttemptStateAtomicFileWriter(
            stateRoot,
            PortableHostAttemptStateFileSecurity.Instance,
            durableFileSystem);
        string destination = Path.Combine(
            stateRoot,
            "bimattempt_" + new string('d', 64) + ".state");

        InvalidDataException error = Assert.Throws<InvalidDataException>(() =>
            writer.Write(destination, [10, 11, 12]));

        Assert.Contains("exact readback", error.Message, StringComparison.OrdinalIgnoreCase);
        Assert.Equal(["write-flush", "commit", "read"], durableFileSystem.Events);
    }

    [Fact]
    public void AtomicWriterNeverCommitsWhenDurableFlushFails()
    {
        if (OperatingSystem.IsWindows()) return;

        string stateRoot = Path.Combine(root, "host-attempts");
        Directory.CreateDirectory(stateRoot);
        File.SetUnixFileMode(
            stateRoot,
            UnixFileMode.UserRead
                | UnixFileMode.UserWrite
                | UnixFileMode.UserExecute);
        var durableFileSystem = new RecordingDurableAtomicFileSystem
        {
            FailWriteAndFlush = true,
        };
        var writer = new HostAttemptStateAtomicFileWriter(
            stateRoot,
            PortableHostAttemptStateFileSecurity.Instance,
            durableFileSystem);
        string destination = Path.Combine(
            stateRoot,
            "bimattempt_" + new string('e', 64) + ".state");

        Assert.Throws<IOException>(() => writer.Write(destination, [13, 14, 15]));

        Assert.Equal(["write-flush"], durableFileSystem.Events);
        Assert.False(File.Exists(destination));
        Assert.Empty(Directory.EnumerateFiles(stateRoot, "*.tmp"));
    }

    [Fact]
    public void WindowsReplacementPolicyAlwaysIncludesWriteThrough()
    {
        Assert.Equal(
            0x00000001u | 0x00000008u,
            HostAttemptStateAtomicCommitPolicy.WindowsReplacementFlags);
    }

    [Fact]
    public void PortablePolicyRejectsAStateFileReplacedByASymbolicLink()
    {
        if (OperatingSystem.IsWindows()) return;

        string stateRoot = Path.Combine(root, "host-attempts");
        string outside = Path.Combine(root, "outside.state");
        Directory.CreateDirectory(stateRoot);
        File.WriteAllText(outside, "outside");
        string statePath = Path.Combine(stateRoot, "bimattempt_test.state");
        File.CreateSymbolicLink(statePath, outside);

        InvalidDataException error = Assert.Throws<InvalidDataException>(() =>
            PortableHostAttemptStateFileSecurity.Instance.ValidatePath(
                stateRoot,
                statePath,
                HostAttemptStatePathKind.State));

        Assert.Contains("symbolic", error.Message, StringComparison.OrdinalIgnoreCase);
    }

    [Fact]
    public void ProductionNtfsPolicyFailsClosedOutsideWindows()
    {
        if (OperatingSystem.IsWindows()) return;

        Assert.Throws<PlatformNotSupportedException>(() =>
            new WindowsNtfsHostAttemptStateFileSecurity(
                "S-1-5-80-1-2-3-4-5"));
    }

    [Fact]
    public void WindowsPolicyNeverCreatesAMissingInstallerRoot()
    {
        if (!OperatingSystem.IsWindows()) return;

        string stateRoot = Path.Combine(root, "host-attempts");
        var security = new WindowsNtfsHostAttemptStateFileSecurity(
            "S-1-5-80-1-2-3-4-5");

        Assert.Throws<DirectoryNotFoundException>(() =>
            security.PreparePath(
                stateRoot,
                stateRoot,
                HostAttemptStatePathKind.Root));
        Assert.False(Directory.Exists(stateRoot));
    }

    [Fact]
    public void WindowsHarnessAppliesAndRevalidatesExclusiveServiceSidAcls()
    {
        if (!OperatingSystem.IsWindows()) return;
        string? serviceSid = Environment.GetEnvironmentVariable(
            "ZHUOYU_TEST_WINDOWS_SERVICE_SID");
        if (string.IsNullOrWhiteSpace(serviceSid)) return;

        string stateRoot = Path.Combine(root, "host-attempts");
        string statePath = Path.Combine(
            stateRoot,
            "bimattempt_" + new string('a', 64) + ".state");
        var identity = new SecurityIdentifier(serviceSid);
        var installerAcl = new DirectorySecurity();
        installerAcl.SetOwner(identity);
        installerAcl.SetAccessRuleProtection(
            isProtected: true,
            preserveInheritance: false);
        installerAcl.AddAccessRule(
            new FileSystemAccessRule(
                identity,
                FileSystemRights.FullControl,
                InheritanceFlags.ContainerInherit | InheritanceFlags.ObjectInherit,
                PropagationFlags.None,
                AccessControlType.Allow));
        Directory.CreateDirectory(stateRoot);
        new DirectoryInfo(stateRoot).SetAccessControl(installerAcl);
        var security = new WindowsNtfsHostAttemptStateFileSecurity(serviceSid);

        security.PreparePath(
            stateRoot,
            stateRoot,
            HostAttemptStatePathKind.Root);
        security.ValidatePath(
            stateRoot,
            stateRoot,
            HostAttemptStatePathKind.Root);
        File.WriteAllBytes(statePath, [1, 2, 3]);
        security.PreparePath(
            stateRoot,
            statePath,
            HostAttemptStatePathKind.State);
        security.ValidatePath(
            stateRoot,
            statePath,
            HostAttemptStatePathKind.State);
    }

    public void Dispose()
    {
        if (Directory.Exists(root)) Directory.Delete(root, recursive: true);
    }

    private sealed class RecordingStateFileSecurity
        : IHostAttemptStateFileSecurity
    {
        internal List<string> Events { get; } = [];

        public void PreparePath(
            string rootDirectory,
            string path,
            HostAttemptStatePathKind kind)
        {
            Events.Add($"prepare:{kind}");
            PortableHostAttemptStateFileSecurity.Instance.PreparePath(
                rootDirectory,
                path,
                kind);
        }

        public void ValidatePath(
            string rootDirectory,
            string path,
            HostAttemptStatePathKind kind)
        {
            long length = kind == HostAttemptStatePathKind.Temporary
                && File.Exists(path)
                    ? new FileInfo(path).Length
                    : -1;
            Events.Add(kind == HostAttemptStatePathKind.Temporary
                ? $"validate:{kind}:{length}"
                : $"validate:{kind}");
            PortableHostAttemptStateFileSecurity.Instance.ValidatePath(
                rootDirectory,
                path,
                kind);
        }
    }

    private sealed class RecordingDurableAtomicFileSystem
        : IHostAttemptStateDurableAtomicFileSystem
    {
        internal List<string> Events { get; } = [];
        internal bool CorruptReadback { get; init; }
        internal bool FailWriteAndFlush { get; init; }

        public void WriteAndFlush(string temporaryPath, byte[] payload)
        {
            Events.Add("write-flush");
            if (FailWriteAndFlush)
            {
                throw new IOException("Injected durable flush failure.");
            }
            using var output = new FileStream(
                temporaryPath,
                FileMode.Open,
                FileAccess.Write,
                FileShare.None,
                4096,
                FileOptions.WriteThrough);
            output.Write(payload);
            output.Flush(flushToDisk: true);
        }

        public void Commit(string temporaryPath, string destinationPath)
        {
            Events.Add("commit");
            File.Move(temporaryPath, destinationPath, overwrite: true);
        }

        public byte[] ReadAllBytes(string path)
        {
            Events.Add("read");
            byte[] result = File.ReadAllBytes(path);
            if (CorruptReadback) result[0] ^= 0xff;
            return result;
        }
    }
}
