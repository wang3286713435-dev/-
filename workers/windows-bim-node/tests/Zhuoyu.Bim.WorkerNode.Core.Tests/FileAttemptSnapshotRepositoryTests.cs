using System.Text;
using System.Security.AccessControl;
using System.Security.Principal;
using System.Runtime.Versioning;
using Zhuoyu.Bim.WorkerNode.Core;
using Xunit;

namespace Zhuoyu.Bim.WorkerNode.Core.Tests;

public sealed class FileAttemptSnapshotRepositoryTests : IDisposable
{
    private readonly string root = Path.Combine(
        Path.GetTempPath(),
        "zhuoyu-bim-node-tests",
        Guid.NewGuid().ToString("N"));

    [Fact]
    public void RepositoryCommitsEveryProtectedPayloadThroughTheDurablePort()
    {
        Directory.CreateDirectory(root);
        var atomic = new RecordingDurableAtomicFileSystem();
        FileAttemptSnapshotRepository repository =
            FileAttemptSnapshotRepository.CreateForTesting(
                root,
                new DeterministicProtector(),
                new MutableRevisionAnchor(),
                durableFileSystem: atomic);

        repository.Initialize(CreateCleanupAllowedSnapshot());

        Assert.Equal(4, atomic.Commits);
    }

    [Fact]
    public void RepositoryNeverCreatesAMissingProtectedRootAtRuntime()
    {
        string missingRoot = Path.Combine(root, "installer-owned-attempts");

        DirectoryNotFoundException error = Assert.Throws<DirectoryNotFoundException>(
            () => FileAttemptSnapshotRepository.CreateForTesting(
                missingRoot,
                new DeterministicProtector(),
                new MutableRevisionAnchor()));

        Assert.Contains("installer", error.Message, StringComparison.OrdinalIgnoreCase);
        Assert.False(Directory.Exists(missingRoot));
    }

    [Fact]
    public void ProtectedTemporaryExistsEmptyAndIsValidatedBeforePayloadWrite()
    {
        Directory.CreateDirectory(root);
        var security = new RecordingRepositoryFileSecurity();
        FileAttemptSnapshotRepository repository =
            FileAttemptSnapshotRepository.CreateForTesting(
                root,
                new DeterministicProtector(),
                new MutableRevisionAnchor(),
                security);

        repository.Initialize(CreateCleanupAllowedSnapshot());

        int prepared = security.Events.IndexOf("prepare:Temporary:0");
        int validated = security.Events.IndexOf("validate:Temporary:0");
        Assert.True(prepared >= 0);
        Assert.True(validated > prepared);
    }

    [Fact]
    public void RepositoryRehydratesAfterRestartWithoutPersistingRawCredential()
    {
        AttemptSnapshot expected = CreateCleanupAllowedSnapshot();
        var protector = new DeterministicProtector();
        FileAttemptSnapshotRepository first = CreateRepository(root, protector);

        VersionedAttemptSnapshot initialized = first.Initialize(expected);

        string persisted = File.ReadAllText(
            Assert.Single(Directory.EnumerateFiles(root, "*.json")));
        Assert.DoesNotContain(
            expected.CleanupAuthorization!.Credential,
            persisted,
            StringComparison.Ordinal);
        FileAttemptSnapshotRepository restarted = CreateRepository(root, protector);
        VersionedAttemptSnapshot recovered = restarted.Load(
            expected.Binding!.AttemptHandle);
        Assert.Equal(0, initialized.Revision);
        Assert.Equal(initialized, recovered);
        Assert.Equal(
            expected.CleanupAuthorization.Credential,
            recovered.Snapshot.CleanupAuthorization!.Credential);
    }

    [Fact]
    public void EnumeratesProtectedAttemptIdentityAfterWorkspaceWasRemoved()
    {
        AttemptSnapshot expected = CreateCleanupAllowedSnapshot();
        var protector = new DeterministicProtector();
        CreateRepository(root, protector).Initialize(expected);

        IReadOnlyList<string> attempts = CreateRepository(
            root,
            protector).EnumerateAttemptHandles();

        Assert.Equal([expected.Binding!.AttemptHandle], attempts);
        string identity = Assert.Single(
            Directory.EnumerateFiles(root, "*.identity"));
        Assert.DoesNotContain(
            expected.Binding.AttemptHandle,
            File.ReadAllText(identity),
            StringComparison.Ordinal);
    }

    [Fact]
    public void IdentityOnlyInitializationCanBeEnumeratedAndResumedExactly()
    {
        AttemptSnapshot expected = CreateCleanupAllowedSnapshot();
        var protector = new DeterministicProtector();
        Directory.CreateDirectory(root);
        var failingAtomic = new FailBeforeCommitDurableAtomicFileSystem(
            failBeforeCommit: 2);
        FileAttemptSnapshotRepository interrupted =
            FileAttemptSnapshotRepository.CreateForTesting(
                root,
                protector,
                new MutableRevisionAnchor(),
                durableFileSystem: failingAtomic);

        Assert.Throws<SimulatedPowerLossException>(
            () => interrupted.Initialize(expected));
        Assert.Single(Directory.EnumerateFiles(root, "*.identity"));
        Assert.Empty(Directory.EnumerateFiles(root, "*.head"));
        Assert.Empty(Directory.EnumerateFiles(root, "*.json"));

        FileAttemptSnapshotRepository restarted =
            FileAttemptSnapshotRepository.CreateForTesting(
                root,
                protector,
                new MutableRevisionAnchor());
        Assert.Empty(restarted.EnumerateAttemptHandles());

        VersionedAttemptSnapshot initialized = restarted.Initialize(expected);

        Assert.Equal(0, initialized.Revision);
        Assert.Equal(expected, initialized.Snapshot);
        Assert.Equal(
            [expected.Binding!.AttemptHandle],
            restarted.EnumerateAttemptHandles());
        Assert.Equal(initialized, restarted.Load(expected.Binding.AttemptHandle));
    }

    [Fact]
    public void InitialPendingHeadWithoutSnapshotCanResumeAtTrustedFloorZero()
    {
        AttemptSnapshot expected = CreateCleanupAllowedSnapshot();
        var protector = new DeterministicProtector();
        var anchor = new MutableRevisionAnchor();
        Directory.CreateDirectory(root);
        var failingAtomic = new FailBeforeCommitDurableAtomicFileSystem(
            failBeforeCommit: 3);
        FileAttemptSnapshotRepository interrupted =
            FileAttemptSnapshotRepository.CreateForTesting(
                root,
                protector,
                anchor,
                durableFileSystem: failingAtomic);

        Assert.Throws<SimulatedPowerLossException>(
            () => interrupted.Initialize(expected));
        Assert.Single(Directory.EnumerateFiles(root, "*.identity"));
        Assert.Single(Directory.EnumerateFiles(root, "*.head"));
        Assert.Empty(Directory.EnumerateFiles(root, "*.json"));

        FileAttemptSnapshotRepository restarted =
            FileAttemptSnapshotRepository.CreateForTesting(
                root,
                protector,
                anchor);
        Assert.Empty(restarted.EnumerateAttemptHandles());

        VersionedAttemptSnapshot initialized = restarted.Initialize(expected);

        Assert.Equal(0, initialized.Revision);
        Assert.Equal(expected, initialized.Snapshot);
        Assert.Equal(initialized, restarted.Load(expected.Binding!.AttemptHandle));
    }

    [Fact]
    public void InitialPendingHeadAboveTheTrustedFloorFailsClosed()
    {
        AttemptSnapshot expected = CreateCleanupAllowedSnapshot();
        var protector = new DeterministicProtector();
        var anchor = new MutableRevisionAnchor();
        Directory.CreateDirectory(root);
        var failingAtomic = new FailBeforeCommitDurableAtomicFileSystem(
            failBeforeCommit: 3);
        FileAttemptSnapshotRepository interrupted =
            FileAttemptSnapshotRepository.CreateForTesting(
                root,
                protector,
                anchor,
                durableFileSystem: failingAtomic);
        Assert.Throws<SimulatedPowerLossException>(
            () => interrupted.Initialize(expected));
        anchor.MinimumAcceptedRevision = 1;
        FileAttemptSnapshotRepository restarted =
            FileAttemptSnapshotRepository.CreateForTesting(
                root,
                protector,
                anchor);

        InvalidDataException enumerationError =
            Assert.Throws<InvalidDataException>(
                restarted.EnumerateAttemptHandles);
        InvalidDataException initializationError =
            Assert.Throws<InvalidDataException>(
                () => restarted.Initialize(expected));

        Assert.Contains(
            "trusted revision",
            enumerationError.Message,
            StringComparison.OrdinalIgnoreCase);
        Assert.Contains(
            "trusted revision",
            initializationError.Message,
            StringComparison.OrdinalIgnoreCase);
    }

    [Fact]
    public void CommittedHeadWithoutSnapshotFailsClosed()
    {
        AttemptSnapshot expected = CreateCleanupAllowedSnapshot();
        var protector = new DeterministicProtector();
        FileAttemptSnapshotRepository repository = CreateRepository(
            root,
            protector);
        repository.Initialize(expected);
        File.Delete(Assert.Single(Directory.EnumerateFiles(root, "*.json")));

        InvalidDataException enumerationError =
            Assert.Throws<InvalidDataException>(
                repository.EnumerateAttemptHandles);
        InvalidDataException initializationError =
            Assert.Throws<InvalidDataException>(
                () => repository.Initialize(expected));

        Assert.Contains(
            "committed state",
            enumerationError.Message,
            StringComparison.OrdinalIgnoreCase);
        Assert.Contains(
            "committed state",
            initializationError.Message,
            StringComparison.OrdinalIgnoreCase);
    }

    [Fact]
    public void AdvancingHeadWithoutSnapshotFailsClosed()
    {
        AttemptSnapshot expected = CreateCleanupAllowedSnapshot();
        var protector = new DeterministicProtector();
        Directory.CreateDirectory(root);
        var failingAtomic = new FailBeforeCommitDurableAtomicFileSystem(
            failBeforeCommit: 3);
        FileAttemptSnapshotRepository interrupted =
            FileAttemptSnapshotRepository.CreateForTesting(
                root,
                protector,
                new MutableRevisionAnchor(),
                durableFileSystem: failingAtomic);
        Assert.Throws<SimulatedPowerLossException>(
            () => interrupted.Initialize(expected));
        File.WriteAllBytes(
            Assert.Single(Directory.EnumerateFiles(root, "*.head")),
            AttemptRevisionHeadPersistence.Serialize(
                new AttemptRevisionHead(0, 1),
                expected.Binding!.AttemptHandle,
                protector));
        FileAttemptSnapshotRepository restarted =
            FileAttemptSnapshotRepository.CreateForTesting(
                root,
                protector,
                new MutableRevisionAnchor());

        Assert.Throws<InvalidDataException>(
            restarted.EnumerateAttemptHandles);
        Assert.Throws<InvalidDataException>(
            () => restarted.Initialize(expected));
    }

    [Fact]
    public void CorruptInitialHeadWithoutSnapshotFailsClosed()
    {
        AttemptSnapshot expected = CreateCleanupAllowedSnapshot();
        var protector = new DeterministicProtector();
        Directory.CreateDirectory(root);
        var failingAtomic = new FailBeforeCommitDurableAtomicFileSystem(
            failBeforeCommit: 3);
        FileAttemptSnapshotRepository interrupted =
            FileAttemptSnapshotRepository.CreateForTesting(
                root,
                protector,
                new MutableRevisionAnchor(),
                durableFileSystem: failingAtomic);
        Assert.Throws<SimulatedPowerLossException>(
            () => interrupted.Initialize(expected));
        File.WriteAllText(
            Assert.Single(Directory.EnumerateFiles(root, "*.head")),
            "corrupt-head",
            Encoding.UTF8);
        FileAttemptSnapshotRepository restarted =
            FileAttemptSnapshotRepository.CreateForTesting(
                root,
                protector,
                new MutableRevisionAnchor());

        Assert.Throws<InvalidDataException>(
            restarted.EnumerateAttemptHandles);
        Assert.Throws<InvalidDataException>(
            () => restarted.Initialize(expected));
    }

    [Fact]
    public void EnumerationFailsClosedWhenProtectedIdentityIsMissing()
    {
        AttemptSnapshot expected = CreateCleanupAllowedSnapshot();
        var protector = new DeterministicProtector();
        FileAttemptSnapshotRepository repository = CreateRepository(
            root,
            protector);
        repository.Initialize(expected);
        File.Delete(Assert.Single(Directory.EnumerateFiles(root, "*.identity")));

        InvalidDataException error = Assert.Throws<InvalidDataException>(
            repository.EnumerateAttemptHandles);

        Assert.Contains("identity", error.Message, StringComparison.OrdinalIgnoreCase);
    }

    [Fact]
    public void SeparateRepositoryInstancesCannotBothCommitOneRevision()
    {
        AttemptSnapshot initial = CreateCleanupAllowedSnapshot();
        var protector = new DeterministicProtector();
        FileAttemptSnapshotRepository first = CreateRepository(root, protector);
        first.Initialize(initial);
        FileAttemptSnapshotRepository second = CreateRepository(root, protector);
        VersionedAttemptSnapshot firstRead = first.Load(
            initial.Binding!.AttemptHandle);
        VersionedAttemptSnapshot secondRead = second.Load(
            initial.Binding.AttemptHandle);
        DateTimeOffset observedAt =
            initial.CleanupAuthorization!.IssuedAt.AddMinutes(1);
        AttemptSnapshot firstNext = AttemptStateMachine.BeginLocalCleanup(
            firstRead.Snapshot,
            initial.Binding,
            observedAt);
        AttemptSnapshot secondNext = AttemptStateMachine.BeginLocalCleanup(
            secondRead.Snapshot,
            initial.Binding,
            observedAt);

        bool firstStored = first.TryCompareAndSwap(
            initial.Binding.AttemptHandle,
            firstRead.Revision,
            firstNext,
            out VersionedAttemptSnapshot committed);
        bool staleStored = second.TryCompareAndSwap(
            initial.Binding.AttemptHandle,
            secondRead.Revision,
            secondNext,
            out VersionedAttemptSnapshot rejected);

        Assert.True(firstStored);
        Assert.False(staleStored);
        Assert.Equal(1, committed.Revision);
        Assert.Equal(committed, rejected);
        Assert.Equal(AttemptState.CLEANING, rejected.Snapshot.State);
    }

    [Fact]
    public void RepositoryRejectsAProtectorThatEmbedsTheRawCredential()
    {
        AttemptSnapshot snapshot = CreateCleanupAllowedSnapshot();
        FileAttemptSnapshotRepository repository = CreateRepository(
            root,
            new PrefixOnlyProtector());

        InvalidOperationException error = Assert.Throws<InvalidOperationException>(
            () => repository.Initialize(snapshot));

        Assert.Contains("encrypt", error.Message, StringComparison.OrdinalIgnoreCase);
        Assert.Empty(Directory.EnumerateFiles(root, "*.json"));
    }

    [Fact]
    public void OrchestratorContinuesFromThePersistedRevisionAfterRestart()
    {
        AttemptSnapshot initial = CreateCleanupAllowedSnapshot();
        var protector = new DeterministicProtector();
        FileAttemptSnapshotRepository beforeRestart =
            CreateRepository(root, protector);
        beforeRestart.Initialize(initial);
        var orchestrator = new AttemptCleanupOrchestrator(
            beforeRestart,
            new FixedTrustedClock(
                initial.CleanupAuthorization!.IssuedAt.AddMinutes(1)));
        VersionedAttemptSnapshot cleaning = orchestrator.BeginLocalCleanup(
            initial.Binding!);

        FileAttemptSnapshotRepository afterRestart =
            CreateRepository(root, protector);
        VersionedAttemptSnapshot recovered = afterRestart.Load(
            initial.Binding!.AttemptHandle);

        Assert.Equal(1, cleaning.Revision);
        Assert.Equal(cleaning, recovered);
        Assert.Equal(AttemptState.CLEANING, recovered.Snapshot.State);
        Assert.Empty(Directory.EnumerateFiles(root, "*.tmp"));
    }

    [Fact]
    public void SecureRehydratorRejectsAConsistentButUnsignedStateEdit()
    {
        AttemptSnapshot snapshot = CreateCleanupAllowedSnapshot();
        var protector = new DeterministicProtector();
        FileAttemptSnapshotRepository repository = CreateRepository(root, protector);
        repository.Initialize(snapshot);
        string path = Assert.Single(Directory.EnumerateFiles(root, "*.json"));
        string persisted = File.ReadAllText(path);
        File.WriteAllText(
            path,
            persisted.Replace(
                "CLEANUP_ALLOWED",
                "CLEANING",
                StringComparison.Ordinal));

        InvalidDataException error = Assert.Throws<InvalidDataException>(
            () => CreateRepository(root, protector).Load(
                snapshot.Binding!.AttemptHandle));

        Assert.Contains("integrity", error.Message, StringComparison.OrdinalIgnoreCase);
    }

    [Fact]
    public void SecureRehydratorRestoresTheCompleteAcknowledgedEvidenceChain()
    {
        AttemptSnapshot expected = CreateCompletedSnapshot();
        var protector = new DeterministicProtector();
        CreateRepository(root, protector).Initialize(expected);

        VersionedAttemptSnapshot recovered =
            CreateRepository(root, protector).Load(
                expected.Binding!.AttemptHandle);

        Assert.Equal(expected, recovered.Snapshot);
        Assert.Equal(AttemptState.COMPLETED, recovered.Snapshot.State);
        Assert.NotNull(recovered.Snapshot.CleanupAcknowledgement);
    }

    [Fact]
    public void SecureRehydratorRestoresTerminalCleanupCompletionEvidence()
    {
        AttemptBinding binding = new(
            Opaque("bimnode_", '1'),
            Opaque("bimattempt_", '2'),
            3,
            new string('4', 64));
        AttemptSnapshot failed = AttemptStateMachine.Advance(
            AttemptStateMachine.Claim(AttemptSnapshot.Unclaimed, binding),
            AttemptState.FAILED,
            binding);
        DateTimeOffset completedAt = DateTimeOffset.Parse(
            "2026-08-08T08:00:02Z");
        var completion = new TerminalCleanupCompletion(
            AttemptState.FAILED,
            binding,
            Opaque("bimjob_", '5'),
            Opaque("bimattemptcleanupauth_", '6'),
            new string('7', 64),
            Opaque("bimrequest_", '8'),
            Opaque("bimattemptcleanupack_", '9'),
            WorkerCleanupOutcome.DELETED,
            new string('a', 64),
            new string('b', 64),
            completedAt,
            completedAt.AddSeconds(1));
        AttemptSnapshot expected =
            AttemptStateMachine.ConfirmTerminalCleanupAcknowledged(
                failed,
                binding,
                completion);
        var protector = new DeterministicProtector();
        CreateRepository(root, protector).Initialize(expected);

        VersionedAttemptSnapshot recovered = CreateRepository(
            root,
            protector).Load(binding.AttemptHandle);

        Assert.Equal(expected, recovered.Snapshot);
        Assert.Equal(completion, recovered.Snapshot.TerminalCleanupCompletion);
    }

    [Fact]
    public void TerminalCompletionRejectsMixedPublishedCleanupResultAndRequestEvidence()
    {
        AttemptSnapshot cleanupAllowed = CreateCleanupAllowedSnapshot();
        AttemptBinding binding = cleanupAllowed.Binding!;
        PublicationReceipt publication = cleanupAllowed.Publication!;
        CleanupAuthorization authorization = cleanupAllowed.CleanupAuthorization!;
        AttemptSnapshot failed = AttemptStateMachine.Advance(
            cleanupAllowed,
            AttemptState.FAILED,
            binding);
        DateTimeOffset completedAt = authorization.IssuedAt.AddMinutes(2);
        var completion = new TerminalCleanupCompletion(
            AttemptState.FAILED,
            binding,
            Opaque("bimjob_", '5'),
            Opaque("bimattemptcleanupauth_", '6'),
            new string('7', 64),
            Opaque("bimrequest_", '8'),
            Opaque("bimattemptcleanupack_", '9'),
            WorkerCleanupOutcome.DELETED,
            new string('a', 64),
            new string('b', 64),
            completedAt,
            completedAt.AddSeconds(1));
        var impossibleResult = new LocalCleanupResult(
            authorization.AuthorizationId,
            binding,
            publication.PublicationId,
            publication.BatchHandle,
            publication.ArtifactSetDigest,
            LocalCleanupOutcome.DELETED,
            completedAt,
            new string('c', 64));
        var malformed = new AttemptSnapshot(
            AttemptState.COMPLETED,
            binding,
            publication,
            authorization,
            impossibleResult,
            cleanupAcknowledgement: null,
            Opaque("bimrequest_", 'd'),
            completion);

        Assert.Throws<InvalidDataException>(
            () => AttemptSnapshotPersistence.Validate(malformed));
    }

    [Fact]
    public void RestoringAnOlderSnapshotBehindTheProtectedLocalHeadIsRejected()
    {
        AttemptSnapshot initial = CreateCleanupAllowedSnapshot();
        var protector = new DeterministicProtector();
        var anchor = new MutableRevisionAnchor();
        Directory.CreateDirectory(root);
        FileAttemptSnapshotRepository repository =
            FileAttemptSnapshotRepository.CreateForTesting(
            root,
            protector,
            anchor);
        repository.Initialize(initial);
        string snapshotPath = Assert.Single(
            Directory.EnumerateFiles(root, "*.json"));
        byte[] oldSnapshot = File.ReadAllBytes(snapshotPath);
        VersionedAttemptSnapshot current = repository.Load(
            initial.Binding!.AttemptHandle);
        AttemptSnapshot next = AttemptStateMachine.BeginLocalCleanup(
            current.Snapshot,
            initial.Binding,
            initial.CleanupAuthorization!.IssuedAt.AddMinutes(1));
        Assert.True(
            repository.TryCompareAndSwap(
                initial.Binding.AttemptHandle,
                current.Revision,
                next,
                out VersionedAttemptSnapshot committed));
        Assert.Equal(1, committed.Revision);

        File.WriteAllBytes(snapshotPath, oldSnapshot);

        InvalidDataException error = Assert.Throws<InvalidDataException>(
            () => repository.Load(initial.Binding.AttemptHandle));
        Assert.Contains("rollback", error.Message, StringComparison.OrdinalIgnoreCase);
    }

    [Fact]
    public void RestoringBothLocalFilesBelowTheTrustedServerFloorIsRejected()
    {
        AttemptSnapshot initial = CreateCleanupAllowedSnapshot();
        var protector = new DeterministicProtector();
        var anchor = new MutableRevisionAnchor();
        Directory.CreateDirectory(root);
        FileAttemptSnapshotRepository repository =
            FileAttemptSnapshotRepository.CreateForTesting(
            root,
            protector,
            anchor);
        repository.Initialize(initial);
        string snapshotPath = Assert.Single(
            Directory.EnumerateFiles(root, "*.json"));
        string headPath = Assert.Single(
            Directory.EnumerateFiles(root, "*.head"));
        byte[] oldSnapshot = File.ReadAllBytes(snapshotPath);
        byte[] oldHead = File.ReadAllBytes(headPath);
        VersionedAttemptSnapshot current = repository.Load(
            initial.Binding!.AttemptHandle);
        AttemptSnapshot next = AttemptStateMachine.BeginLocalCleanup(
            current.Snapshot,
            initial.Binding,
            initial.CleanupAuthorization!.IssuedAt.AddMinutes(1));
        Assert.True(
            repository.TryCompareAndSwap(
                initial.Binding.AttemptHandle,
                current.Revision,
                next,
                out _));
        anchor.MinimumAcceptedRevision = 1;

        File.WriteAllBytes(snapshotPath, oldSnapshot);
        File.WriteAllBytes(headPath, oldHead);

        InvalidDataException error = Assert.Throws<InvalidDataException>(
            () => repository.Load(initial.Binding.AttemptHandle));
        Assert.Contains("trusted revision", error.Message, StringComparison.OrdinalIgnoreCase);
    }

    [Fact]
    public void EmptyLocalRepositoryCannotRestartAnAttemptBelowTheTrustedServerFloor()
    {
        AttemptSnapshot initial = CreateCleanupAllowedSnapshot();
        var anchor = new MutableRevisionAnchor
        {
            MinimumAcceptedRevision = 4,
        };
        Directory.CreateDirectory(root);
        FileAttemptSnapshotRepository repository =
            FileAttemptSnapshotRepository.CreateForTesting(
                root,
                new DeterministicProtector(),
                anchor);

        InvalidDataException error = Assert.Throws<InvalidDataException>(
            () => repository.Initialize(initial));

        Assert.Contains("trusted revision", error.Message, StringComparison.OrdinalIgnoreCase);
        Assert.Empty(Directory.EnumerateFiles(root, "*.json"));
        Assert.Empty(Directory.EnumerateFiles(root, "*.head"));
    }

    [Fact]
    public void RepositoryValidatesRootLockSnapshotHeadAndTemporaryPaths()
    {
        AttemptSnapshot initial = CreateCleanupAllowedSnapshot();
        var security = new RecordingRepositoryFileSecurity();
        Directory.CreateDirectory(root);
        FileAttemptSnapshotRepository repository =
            FileAttemptSnapshotRepository.CreateForTesting(
                root,
                new DeterministicProtector(),
                new MutableRevisionAnchor(),
                security);

        repository.Initialize(initial);
        VersionedAttemptSnapshot current = repository.Load(
            initial.Binding!.AttemptHandle);
        AttemptSnapshot next = AttemptStateMachine.BeginLocalCleanup(
            current.Snapshot,
            initial.Binding,
            initial.CleanupAuthorization!.IssuedAt.AddMinutes(1));
        Assert.True(
            repository.TryCompareAndSwap(
                initial.Binding.AttemptHandle,
                current.Revision,
                next,
                out _));

        foreach (AttemptRepositoryPathKind expected in Enum.GetValues<AttemptRepositoryPathKind>())
        {
            Assert.Contains(expected, security.PreparedKinds);
            Assert.Contains(expected, security.ValidatedKinds);
        }
    }

    [Fact]
    public void RepositoryRejectsUncAndReparseRootsEvenForTesting()
    {
        Assert.Throws<InvalidDataException>(
            () => FileAttemptSnapshotRepository.CreateForTesting(
                @"\\server\share\worker-state",
                new DeterministicProtector(),
                new MutableRevisionAnchor()));

        Directory.CreateDirectory(root);
        string target = Path.Combine(root, "target");
        string link = Path.Combine(root, "link");
        Directory.CreateDirectory(target);
        Directory.CreateSymbolicLink(link, target);

        Assert.Throws<InvalidDataException>(
            () => FileAttemptSnapshotRepository.CreateForTesting(
                link,
                new DeterministicProtector(),
                new MutableRevisionAnchor()));
    }

    [Fact]
    public void ProductionAssemblyDoesNotAcceptAnArbitraryProtector()
    {
        Assert.Empty(
            typeof(FileAttemptSnapshotRepository).GetConstructors(
                System.Reflection.BindingFlags.Public
                    | System.Reflection.BindingFlags.Instance));
        Assert.DoesNotContain(
            typeof(FileAttemptSnapshotRepository).GetMethods(
                System.Reflection.BindingFlags.Public
                    | System.Reflection.BindingFlags.Static),
            method => method.GetParameters().Any(
                parameter => parameter.ParameterType
                    == typeof(ISensitiveValueProtector)));

        if (!OperatingSystem.IsWindows())
        {
            Assert.Throws<PlatformNotSupportedException>(
                () => FileAttemptSnapshotRepository.CreateProduction(
                    root,
                    WindowsDpapiScope.CurrentUser,
                    "S-1-5-18",
                    new MutableRevisionAnchor()));
        }
    }

    [Fact]
    public void ProductionRepositoryRejectsNtfsOnANonFixedDrive()
    {
        InvalidDataException error = Assert.Throws<InvalidDataException>(() =>
            AttemptRepositoryVolumeGuard.RequireFixedNtfs(
                isReady: true,
                driveFormat: "NTFS",
                driveType: DriveType.Network));

        Assert.Contains("fixed", error.Message, StringComparison.OrdinalIgnoreCase);
    }

    [Fact]
    public void ProductionFileSecurityRejectsAnArbitraryWindowsAccountSid()
    {
        ArgumentException error = Assert.Throws<ArgumentException>(
            () => AttemptRepositoryPathGuard.RequireWindowsServiceSid(
                "S-1-5-18"));

        Assert.Contains("service SID", error.Message, StringComparison.OrdinalIgnoreCase);
    }

    [Fact]
    public void ProductionFileSecurityAcceptsADedicatedLocalAccountSid()
    {
        const string localAccountSid = "S-1-5-21-1-2-3-1005";

        string validated = AttemptRepositoryPathGuard.RequireWindowsServiceSid(
            localAccountSid);

        Assert.Equal(localAccountSid, validated);
    }

    [Fact]
    public void DedicatedLocalAccountUsesMachineBoundDpapiState()
    {
        WindowsDpapiScope scope = DurableWorkerState
            .DpapiScopeForWorkerIdentity("S-1-5-21-1-2-3-1005");

        Assert.Equal(WindowsDpapiScope.LocalMachine, scope);
    }

    [Fact]
    [SupportedOSPlatform("windows")]
    public void WindowsProductionPolicyNeverCreatesAMissingInstallerRoot()
    {
        if (!OperatingSystem.IsWindows()) return;

        string missingRoot = Path.Combine(root, "attempts");
        var security = new WindowsNtfsAttemptRepositoryFileSecurity(
            "S-1-5-80-1-2-3-4-5");

        Assert.Throws<DirectoryNotFoundException>(() =>
            security.PreparePath(
                missingRoot,
                missingRoot,
                AttemptRepositoryPathKind.Root));
        Assert.False(Directory.Exists(missingRoot));
    }

    [Fact]
    [SupportedOSPlatform("windows")]
    public void WindowsHarnessCreatesAnEmptyExclusiveServiceSidTemporary()
    {
        if (!OperatingSystem.IsWindows()) return;
        string? serviceSid = Environment.GetEnvironmentVariable(
            "ZHUOYU_TEST_WINDOWS_SERVICE_SID");
        if (string.IsNullOrWhiteSpace(serviceSid)) return;

        string stateRoot = Path.Combine(root, "attempts");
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
        var security = new WindowsNtfsAttemptRepositoryFileSecurity(serviceSid);
        string temporary = Path.Combine(stateRoot, "attempt.snapshot.nonce.tmp");

        security.PreparePath(
            stateRoot,
            temporary,
            AttemptRepositoryPathKind.Temporary);
        security.ValidatePath(
            stateRoot,
            temporary,
            AttemptRepositoryPathKind.Temporary);

        Assert.Equal(0, new FileInfo(temporary).Length);
        var fileAcl = new FileInfo(temporary).GetAccessControl();
        Assert.True(fileAcl.AreAccessRulesProtected);
        Assert.Equal(
            identity,
            fileAcl.GetOwner(typeof(SecurityIdentifier)));
    }

    [Fact]
    public void WindowsDpapiSupportsCurrentUserAndLocalMachineScopes()
    {
        if (!OperatingSystem.IsWindows())
        {
            Assert.Throws<PlatformNotSupportedException>(
                () => new WindowsDpapiSensitiveValueProtector(
                        WindowsDpapiScope.CurrentUser)
                    .Protect("secret", "purpose"));
            return;
        }

        foreach (WindowsDpapiScope scope in Enum.GetValues<WindowsDpapiScope>())
        {
            var protector = new WindowsDpapiSensitiveValueProtector(scope);
            string protectedValue = protector.Protect("secret", "purpose");

            Assert.DoesNotContain("secret", protectedValue, StringComparison.Ordinal);
            Assert.Equal(
                "secret",
                protector.Unprotect(protectedValue, "purpose"));
        }
    }

    public void Dispose()
    {
        if (Directory.Exists(root))
        {
            Directory.Delete(root, recursive: true);
        }
    }

    private static AttemptSnapshot CreateCleanupAllowedSnapshot()
    {
        var binding = new AttemptBinding(
            Opaque("bimnode_", '1'),
            Opaque("bimattempt_", '2'),
            7,
            new string('a', 64));
        DateTimeOffset publishedAt = DateTimeOffset.Parse(
            "2026-08-08T08:00:00Z");
        var publication = new PublicationReceipt(
            binding,
            Opaque("bimpublication_", '5'),
            Opaque("bimbatch_", '6'),
            new string('7', 64),
            publishedAt);
        var authorization = new CleanupAuthorization(
            Opaque("bimcleanupauth_", '3'),
            Opaque("bimcleanup_", '4'),
            binding,
            publication.PublicationId,
            publication.BatchHandle,
            publication.ArtifactSetDigest,
            publishedAt.AddMinutes(1),
            publishedAt.AddMinutes(6));
        AttemptSnapshot snapshot = AttemptStateMachine.Claim(
            AttemptSnapshot.Unclaimed,
            binding);
        foreach (AttemptState next in new[]
                 {
                     AttemptState.DOWNLOADING,
                     AttemptState.CONVERTING,
                     AttemptState.UPLOADING,
                     AttemptState.AWAITING_PUBLICATION,
                 })
        {
            snapshot = AttemptStateMachine.Advance(snapshot, next, binding);
        }

        snapshot = AttemptStateMachine.ConfirmServerPublicationReady(
            snapshot,
            binding,
            publication);
        return AttemptStateMachine.ConfirmServerCleanupAuthorized(
            snapshot,
            binding,
            authorization,
            authorization.IssuedAt.AddMinutes(1));
    }

    private static AttemptSnapshot CreateCompletedSnapshot()
    {
        AttemptSnapshot snapshot = CreateCleanupAllowedSnapshot();
        AttemptBinding binding = snapshot.Binding!;
        CleanupAuthorization authorization = snapshot.CleanupAuthorization!;
        PublicationReceipt publication = snapshot.Publication!;
        DateTimeOffset completedAt = authorization.IssuedAt.AddMinutes(2);
        snapshot = AttemptStateMachine.BeginLocalCleanup(
            snapshot,
            binding,
            authorization.IssuedAt.AddMinutes(1));
        var result = new LocalCleanupResult(
            authorization.AuthorizationId,
            binding,
            publication.PublicationId,
            publication.BatchHandle,
            publication.ArtifactSetDigest,
            LocalCleanupOutcome.DELETED,
            completedAt,
            new string('8', 64));
        snapshot = AttemptStateMachine.RecordLocalCleanupResult(
            snapshot,
            binding,
            result);
        string requestId = Opaque("bimrequest_", 'a');
        snapshot = AttemptStateMachine.RegisterCleanupAcknowledgementRequest(
            snapshot,
            binding,
            requestId);
        var acknowledgement = new CleanupAcknowledgement(
            Opaque("bimcleanupack_", '9'),
            requestId,
            authorization.AuthorizationId,
            binding,
            publication.PublicationId,
            publication.BatchHandle,
            publication.ArtifactSetDigest,
            result.EvidenceDigest,
            completedAt.AddSeconds(1));
        return AttemptStateMachine.ConfirmServerCleanupAcknowledged(
            snapshot,
            binding,
            acknowledgement);
    }

    private static string Opaque(string prefix, char value)
    {
        return prefix + new string(value, 64);
    }

    private static FileAttemptSnapshotRepository CreateRepository(
        string rootDirectory,
        ISensitiveValueProtector protector)
    {
        Directory.CreateDirectory(rootDirectory);
        return FileAttemptSnapshotRepository.CreateForTesting(
            rootDirectory,
            protector,
            new MutableRevisionAnchor());
    }

    private sealed class MutableRevisionAnchor : ITrustedAttemptRevisionAnchor
    {
        public long MinimumAcceptedRevision { get; set; }

        public long ReadMinimumAcceptedRevision(string attemptHandle)
        {
            return MinimumAcceptedRevision;
        }
    }

    private sealed class RecordingRepositoryFileSecurity
        : IAttemptRepositoryFileSecurity
    {
        public List<string> Events { get; } = [];

        public HashSet<AttemptRepositoryPathKind> PreparedKinds { get; } = [];

        public HashSet<AttemptRepositoryPathKind> ValidatedKinds { get; } = [];

        public void PreparePath(string rootDirectory, string path, AttemptRepositoryPathKind kind)
        {
            PreparedKinds.Add(kind);
            PortableAttemptRepositoryFileSecurity.Instance.PreparePath(
                rootDirectory,
                path,
                kind);
            long length = File.Exists(path) ? new FileInfo(path).Length : -1;
            Events.Add($"prepare:{kind}:{length}");
        }

        public void ValidatePath(string rootDirectory, string path, AttemptRepositoryPathKind kind)
        {
            ValidatedKinds.Add(kind);
            PortableAttemptRepositoryFileSecurity.Instance.ValidatePath(
                rootDirectory,
                path,
                kind);
            long length = File.Exists(path) ? new FileInfo(path).Length : -1;
            Events.Add($"validate:{kind}:{length}");
        }
    }

    private sealed class RecordingDurableAtomicFileSystem
        : IDurableAtomicFileSystem
    {
        public int Commits { get; private set; }

        public void Commit(string temporaryPath, string destinationPath)
        {
            Commits++;
            PortableDurableAtomicFileSystem.Instance.Commit(
                temporaryPath,
                destinationPath);
        }

        public void Retire(string path, string retiredPath) =>
            PortableDurableAtomicFileSystem.Instance.Retire(path, retiredPath);
    }

    private sealed class FailBeforeCommitDurableAtomicFileSystem(
        int failBeforeCommit)
        : IDurableAtomicFileSystem
    {
        private int commits;

        public void Commit(string temporaryPath, string destinationPath)
        {
            commits++;
            if (commits == failBeforeCommit)
            {
                throw new SimulatedPowerLossException();
            }

            PortableDurableAtomicFileSystem.Instance.Commit(
                temporaryPath,
                destinationPath);
        }

        public void Retire(string path, string retiredPath) =>
            PortableDurableAtomicFileSystem.Instance.Retire(path, retiredPath);
    }

    private sealed class SimulatedPowerLossException : Exception;

    private sealed class DeterministicProtector : ISensitiveValueProtector
    {
        public string Protect(string plaintext, string purpose)
        {
            return "test-protected:"
                + Convert.ToBase64String(
                    Encoding.UTF8.GetBytes(purpose + "\n" + plaintext));
        }

        public string Unprotect(string protectedValue, string purpose)
        {
            const string Prefix = "test-protected:";
            Assert.StartsWith(Prefix, protectedValue, StringComparison.Ordinal);
            string decoded = Encoding.UTF8.GetString(
                Convert.FromBase64String(protectedValue[Prefix.Length..]));
            Assert.StartsWith(purpose + "\n", decoded, StringComparison.Ordinal);
            return decoded[(purpose.Length + 1)..];
        }
    }

    private sealed class PrefixOnlyProtector : ISensitiveValueProtector
    {
        public string Protect(string plaintext, string purpose)
        {
            return "not-encrypted:" + plaintext;
        }

        public string Unprotect(string protectedValue, string purpose)
        {
            return protectedValue["not-encrypted:".Length..];
        }
    }

    private sealed class FixedTrustedClock(DateTimeOffset utcNow) : ITrustedClock
    {
        public DateTimeOffset UtcNow { get; } = utcNow;
    }
}
