using System.Runtime.Versioning;
using Xunit;
using Zhuoyu.Bim.WorkerNode.Core;
using Zhuoyu.Bim.WorkerNode.Protocol.V1;
using Zhuoyu.Bim.WorkerNode.WindowsService;

namespace Zhuoyu.Bim.WorkerNode.WindowsService.Tests;

public sealed class WindowsBimAttemptHostTests : IDisposable
{
    [Fact]
    public async Task PreparingAnExistingAttemptRestoresItsQuarantinedWorkspace()
    {
        WorkerAttemptDescription attempt = Attempt();
        var states = new MemoryStateStore();
        using var slots = new WorkerSlotManager(new WorkerSlotLimits(0, 1, 1, 1));
        WindowsAttemptWorkspace workspace = TestWorkspace();
        var host = new WindowsBimAttemptHost(
            ActiveRoot(),
            attempt.NodeId,
            workspace,
            new RecordingIfcAdapter(),
            states,
            slots,
            TimeProvider.System);
        WorkerPreparedWorkspace prepared = await host.PrepareWorkspaceAsync(
            attempt,
            CancellationToken.None);
        string marker = Path.Combine(
            ActiveRoot(),
            prepared.ArtifactRelativeDirectory,
            "preserved.txt");
        File.WriteAllText(marker, "preserved");
        await host.StopAndQuarantineAsync(
            new WorkerQuarantineRequest(attempt.AttemptHandle, "TEST_STOP"),
            CancellationToken.None);

        WorkerPreparedWorkspace restored = await host.PrepareWorkspaceAsync(
            attempt,
            CancellationToken.None);

        Assert.Equal(prepared, restored);
        Assert.True(File.Exists(marker));
        Assert.Empty(workspace.DiscoverQuarantined());
        Assert.Single(workspace.DiscoverActive());
    }

    private readonly string root = Path.Combine(
        Path.GetTempPath(),
        "zhuoyu-host-test-" + Guid.NewGuid().ToString("N"));

    [Fact]
    public async Task ImportFailureCarriesOneSafeStageCodeWithoutLeakingPaths()
    {
        WorkerAttemptDescription attempt = Attempt();
        var states = new MemoryStateStore();
        var adapter = new RecordingIfcAdapter
        {
            ImportFailure = new InvalidDataException(
                "simulated local path and helper output"),
        };
        using var slots = new WorkerSlotManager(
            new WorkerSlotLimits(0, 1, 1, 1));
        var host = new WindowsBimAttemptHost(
            ActiveRoot(),
            attempt.NodeId,
            TestWorkspace(),
            adapter,
            states,
            slots,
            TimeProvider.System);
        WorkerPreparedWorkspace prepared = await host.PrepareWorkspaceAsync(
            attempt,
            CancellationToken.None);
        string source = Path.Combine(ActiveRoot(), prepared.SourceRelativePath);
        File.WriteAllBytes(source, new byte[checked((int)attempt.SourceSizeBytes)]);

        InvalidDataException error = await Assert.ThrowsAsync<InvalidDataException>(
            () => host.ExecuteAsync(
                attempt,
                source,
                Path.Combine(ActiveRoot(), prepared.ArtifactRelativeDirectory),
                new Progress<WorkerAttemptProgress>(),
                CancellationToken.None));

        Assert.Equal(
            "IFC_HOST_IMPORT_FAILED",
            error.Data["BimWorkerSafeFailureCode"]);
    }

    [Fact]
    public async Task ConverterExitIsClassifiedAsOneRetryableAttemptFailure()
    {
        WorkerAttemptDescription attempt = Attempt();
        var states = new MemoryStateStore();
        var adapter = new RecordingIfcAdapter
        {
            ConversionFailure = new IfcHostOperationException(
                "CONVERSION_FAILED",
                "simulated converter exit"),
        };
        using var slots = new WorkerSlotManager(
            new WorkerSlotLimits(0, 1, 1, 1));
        var host = new WindowsBimAttemptHost(
            ActiveRoot(),
            attempt.NodeId,
            TestWorkspace(),
            adapter,
            states,
            slots,
            TimeProvider.System);
        WorkerPreparedWorkspace prepared = await host.PrepareWorkspaceAsync(
            attempt,
            CancellationToken.None);
        string source = Path.Combine(ActiveRoot(), prepared.SourceRelativePath);
        File.WriteAllBytes(source, new byte[checked((int)attempt.SourceSizeBytes)]);

        WorkerAttemptExecutionException failure = await Assert.ThrowsAsync<
            WorkerAttemptExecutionException>(() => host.ExecuteAsync(
                attempt,
                source,
                Path.Combine(ActiveRoot(), prepared.ArtifactRelativeDirectory),
                new Progress<WorkerAttemptProgress>(),
                CancellationToken.None));

        Assert.Equal(
            WorkerAttemptFailureDisposition.RETRYABLE,
            failure.Disposition);
        Assert.Equal("CONVERSION_FAILED", failure.FailureCode);
    }

    [Fact]
    public async Task ContainerProofIsSavedBeforeTheAdapterContinuesAfterRun()
    {
        WorkerAttemptDescription attempt = Attempt();
        var states = new MemoryStateStore();
        var adapter = new RecordingIfcAdapter
        {
            ConversionProofs =
            [
                new IfcHostContainerProof(Digest('d'), Digest('e')),
            ],
        };
        adapter.AfterEachProofPersisted = () =>
        {
            DurableIfcHostAttemptState persisted = states.Load(
                attempt.AttemptHandle);
            Assert.Equal(Digest('d'), persisted.Attempt.ContainerSpecDigest);
            Assert.Equal(Digest('e'), persisted.Attempt.ContainerIdDigest);
        };
        using var slots = new WorkerSlotManager(new WorkerSlotLimits(0, 1, 1, 1));
        var host = new WindowsBimAttemptHost(
            ActiveRoot(),
            attempt.NodeId,
            TestWorkspace(),
            adapter,
            states,
            slots,
            TimeProvider.System);
        WorkerPreparedWorkspace prepared = await host.PrepareWorkspaceAsync(
            attempt,
            CancellationToken.None);
        string source = Path.Combine(ActiveRoot(), prepared.SourceRelativePath);
        File.WriteAllBytes(
            source,
            new byte[checked((int)attempt.SourceSizeBytes)]);
        string output = Path.Combine(
            ActiveRoot(),
            prepared.ArtifactRelativeDirectory);

        await Assert.ThrowsAsync<InvalidOperationException>(() => host.ExecuteAsync(
            attempt,
            source,
            output,
            new Progress<WorkerAttemptProgress>(),
            CancellationToken.None));

        Assert.Equal(1, adapter.ProofsPersisted);
    }

    [Fact]
    public async Task RepeatedContainerProofCannotDriftAfterTheFirstSave()
    {
        WorkerAttemptDescription attempt = Attempt();
        var states = new MemoryStateStore();
        var adapter = new RecordingIfcAdapter
        {
            ConversionProofs =
            [
                new IfcHostContainerProof(Digest('d'), Digest('e')),
                new IfcHostContainerProof(Digest('d'), Digest('f')),
            ],
        };
        using var slots = new WorkerSlotManager(new WorkerSlotLimits(0, 1, 1, 1));
        var host = new WindowsBimAttemptHost(
            ActiveRoot(),
            attempt.NodeId,
            TestWorkspace(),
            adapter,
            states,
            slots,
            TimeProvider.System);
        WorkerPreparedWorkspace prepared = await host.PrepareWorkspaceAsync(
            attempt,
            CancellationToken.None);
        string source = Path.Combine(ActiveRoot(), prepared.SourceRelativePath);
        File.WriteAllBytes(
            source,
            new byte[checked((int)attempt.SourceSizeBytes)]);
        string output = Path.Combine(
            ActiveRoot(),
            prepared.ArtifactRelativeDirectory);

        await Assert.ThrowsAsync<InvalidDataException>(() => host.ExecuteAsync(
            attempt,
            source,
            output,
            new Progress<WorkerAttemptProgress>(),
            CancellationToken.None));

        DurableIfcHostAttemptState persisted = states.Load(attempt.AttemptHandle);
        Assert.Equal(Digest('d'), persisted.Attempt.ContainerSpecDigest);
        Assert.Equal(Digest('e'), persisted.Attempt.ContainerIdDigest);
        Assert.Equal(1, adapter.ProofsPersisted);
    }

    [Fact]
    public async Task CompleteLocalPackageIsReusedWithoutRepeatingGeometryConversion()
    {
        WorkerAttemptDescription attempt = Attempt();
        var states = new MemoryStateStore();
        var adapter = new RecordingIfcAdapter();
        using var slots = new WorkerSlotManager(
            new WorkerSlotLimits(0, 1, 1, 1));
        var host = new WindowsBimAttemptHost(
            ActiveRoot(),
            attempt.NodeId,
            TestWorkspace(),
            adapter,
            states,
            slots,
            TimeProvider.System);
        WorkerPreparedWorkspace prepared = await host.PrepareWorkspaceAsync(
            attempt,
            CancellationToken.None);
        string source = Path.Combine(ActiveRoot(), prepared.SourceRelativePath);
        File.WriteAllBytes(source, new byte[checked((int)attempt.SourceSizeBytes)]);
        string output = Path.Combine(
            ActiveRoot(),
            prepared.ArtifactRelativeDirectory);
        string markerDigest = Digest('d');
        string packageRoot = Path.Combine(output, markerDigest);
        Directory.CreateDirectory(packageRoot);
        foreach ((string fileName, string content) in new[]
                 {
                     ("model.frag", "fragment"),
                     ("properties.json", "{}"),
                     ("relations.json", "{}"),
                     ("component-index.json", "{}"),
                     ("model-metadata.json", "{}"),
                     ("quality-report.json", "{}"),
                     ("thumbnail.png", "thumbnail"),
                     ("preview.png", "preview"),
                     ("manifest.json", "{}"),
                 })
        {
            File.WriteAllText(Path.Combine(packageRoot, fileName), content);
        }
        DurableIfcHostAttemptState persisted = states.Load(attempt.AttemptHandle);
        states.Save(persisted with
        {
            Imported = true,
        });

        WorkerArtifactPackage package = await host.ExecuteAsync(
            attempt,
            source,
            output,
            new Progress<WorkerAttemptProgress>(),
            CancellationToken.None);

        Assert.Equal(9, package.Members.Count);
        Assert.Equal(
            Enum.GetValues<WorkerArtifactSlot>(),
            package.Members.Select(member => member.Slot));
        Assert.All(package.Members, member => Assert.StartsWith(
            markerDigest + Path.DirectorySeparatorChar,
            member.RelativePath));
        Assert.Equal(0, adapter.ConvertCalls);
        Assert.Equal(
            markerDigest,
            states.Load(attempt.AttemptHandle).Attempt.MarkerDigest);
    }

    [Fact]
    public async Task StateDigestChangesWhenContainerProofBecomesDurable()
    {
        WorkerAttemptDescription attempt = Attempt();
        var states = new MemoryStateStore();
        using var slots = new WorkerSlotManager(new WorkerSlotLimits(0, 1, 1, 1));
        var host = new WindowsBimAttemptHost(
            ActiveRoot(),
            attempt.NodeId,
            TestWorkspace(),
            new RecordingIfcAdapter(),
            states,
            slots,
            TimeProvider.System);
        _ = await host.PrepareWorkspaceAsync(attempt, CancellationToken.None);
        string before = Assert.Single(await host.DiscoverWorkspacesAsync(
            CancellationToken.None)).LocalStateDigest;
        DurableIfcHostAttemptState persisted = states.Load(attempt.AttemptHandle);
        states.Save(persisted with
        {
            Attempt = persisted.Attempt with
            {
                ContainerSpecDigest = Digest('d'),
                ContainerIdDigest = Digest('e'),
            },
        });

        string after = Assert.Single(await host.DiscoverWorkspacesAsync(
            CancellationToken.None)).LocalStateDigest;

        Assert.NotEqual(before, after);
    }

    [Fact]
    public async Task DurableStateRejectsAnIncompleteContainerProofPair()
    {
        WorkerAttemptDescription attempt = Attempt();
        var states = new MemoryStateStore();
        using var slots = new WorkerSlotManager(new WorkerSlotLimits(0, 1, 1, 1));
        var host = new WindowsBimAttemptHost(
            ActiveRoot(),
            attempt.NodeId,
            TestWorkspace(),
            new RecordingIfcAdapter(),
            states,
            slots,
            TimeProvider.System);
        _ = await host.PrepareWorkspaceAsync(attempt, CancellationToken.None);
        DurableIfcHostAttemptState persisted = states.Load(attempt.AttemptHandle);
        states.Save(persisted with
        {
            Attempt = persisted.Attempt with
            {
                ContainerSpecDigest = Digest('d'),
                ContainerIdDigest = null,
            },
        });

        await Assert.ThrowsAsync<InvalidDataException>(() =>
            host.DiscoverWorkspacesAsync(CancellationToken.None));
    }

    [Fact]
    public async Task PlatformAcknowledgementCompletesTheDurableHostReceipt()
    {
        WorkerAttemptDescription attempt = Attempt();
        var states = new MemoryStateStore();
        var adapter = new RecordingIfcAdapter();
        using var slots = new WorkerSlotManager(new WorkerSlotLimits(0, 1, 1, 1));
        var host = new WindowsBimAttemptHost(
            ActiveRoot(),
            attempt.NodeId,
            TestWorkspace(),
            adapter,
            states,
            slots,
            TimeProvider.System,
            directoryLeases:
                new RecordingLocalAttemptDirectoryLeaseFactory());
        _ = await host.PrepareWorkspaceAsync(attempt, CancellationToken.None);
        string authorizationDigest = Digest('8');
        var cleanup = new WorkerCleanupRequest(
            attempt.AttemptHandle,
            attempt.JobHandle,
            attempt.NodeId,
            attempt.LeaseEpoch,
            attempt.FencingTokenDigest,
            WorkerCleanupAuthorizationKind.PUBLISHED_ARTIFACT,
            "bimcleanup_" + new string('7', 64),
            null,
            "bimpublication_" + new string('6', 64),
            "bimbatch_" + new string('5', 64),
            Digest('4'),
            authorizationDigest,
            DateTimeOffset.UtcNow.AddMinutes(-1),
            DateTimeOffset.UtcNow.AddMinutes(5));

        WorkerCleanupResult local = await host.CleanupAsync(
            cleanup,
            CancellationToken.None);

        Assert.Equal(WorkerCleanupOutcome.DELETED, local.Outcome);
        Assert.Equal(1, states.Count);
        Assert.False(adapter.Acknowledged);

        await host.ConfirmCleanupAcknowledgedAsync(
            new WorkerCleanupAcknowledgement(
                attempt.AttemptHandle,
                attempt.JobHandle,
                attempt.NodeId,
                attempt.LeaseEpoch,
                attempt.FencingTokenDigest,
                WorkerCleanupAuthorizationKind.PUBLISHED_ARTIFACT,
                cleanup.AuthorizationHandle,
                authorizationDigest,
                local.EvidenceDigest,
                Digest('3'),
                DateTimeOffset.UtcNow),
            CancellationToken.None);

        Assert.True(adapter.Acknowledged);
        Assert.Equal(1, states.Count);

        await host.FinalizeCompletedAsync(
            attempt.AttemptHandle,
            CancellationToken.None);

        Assert.Equal(0, states.Count);
    }

    [Fact]
    public async Task CleanupReplayReturnsTheExactPersistedOutcomeAndEvidence()
    {
        WorkerAttemptDescription attempt = Attempt();
        var states = new MemoryStateStore();
        var adapter = new RecordingIfcAdapter();
        using var slots = new WorkerSlotManager(new WorkerSlotLimits(0, 1, 1, 1));
        var host = new WindowsBimAttemptHost(
            ActiveRoot(),
            attempt.NodeId,
            TestWorkspace(),
            adapter,
            states,
            slots,
            TimeProvider.System,
            directoryLeases:
                new RecordingLocalAttemptDirectoryLeaseFactory());
        _ = await host.PrepareWorkspaceAsync(attempt, CancellationToken.None);
        var cleanup = new WorkerCleanupRequest(
            attempt.AttemptHandle,
            attempt.JobHandle,
            attempt.NodeId,
            attempt.LeaseEpoch,
            attempt.FencingTokenDigest,
            WorkerCleanupAuthorizationKind.PUBLISHED_ARTIFACT,
            "bimcleanup_" + new string('7', 64),
            null,
            "bimpublication_" + new string('6', 64),
            "bimbatch_" + new string('5', 64),
            Digest('4'),
            Digest('8'),
            DateTimeOffset.UtcNow.AddMinutes(-1),
            DateTimeOffset.UtcNow.AddMinutes(5));

        WorkerCleanupResult first = await host.CleanupAsync(
            cleanup,
            CancellationToken.None);
        WorkerCleanupResult replay = await host.CleanupAsync(
            cleanup,
            CancellationToken.None);

        Assert.Equal(WorkerCleanupOutcome.DELETED, first.Outcome);
        Assert.Equal(first, replay);
        Assert.Equal(1, adapter.DeleteCalls);
        DurableIfcHostAttemptState persisted = states.Load(
            attempt.AttemptHandle);
        Assert.Equal(first.Outcome, persisted.CleanupOutcome);
        Assert.Equal(first.CompletedAt, persisted.CleanupCompletedAt);
    }

    [Fact]
    public async Task CleanupAcceptsAPlatformRenewalAfterLocalDeletionCompleted()
    {
        WorkerAttemptDescription attempt = Attempt();
        var states = new MemoryStateStore();
        var adapter = new RecordingIfcAdapter();
        using var slots = new WorkerSlotManager(
            new WorkerSlotLimits(0, 1, 1, 1));
        var host = new WindowsBimAttemptHost(
            ActiveRoot(),
            attempt.NodeId,
            TestWorkspace(),
            adapter,
            states,
            slots,
            TimeProvider.System,
            directoryLeases:
                new RecordingLocalAttemptDirectoryLeaseFactory());
        _ = await host.PrepareWorkspaceAsync(attempt, CancellationToken.None);
        WorkerCleanupRequest original = Cleanup(attempt);
        WorkerCleanupResult first = await host.CleanupAsync(
            original,
            CancellationToken.None);
        WorkerCleanupRequest renewed = original with
        {
            AuthorizationHandle = "bimcleanup_" + new string('9', 64),
            AuthorizationDigest = Digest('9'),
            AuthorizationExpiresAt = original.AuthorizationExpiresAt.AddMinutes(1),
        };

        WorkerCleanupResult replay = await host.CleanupAsync(
            renewed,
            CancellationToken.None);
        await host.ConfirmCleanupAcknowledgedAsync(
            new WorkerCleanupAcknowledgement(
                attempt.AttemptHandle,
                attempt.JobHandle,
                attempt.NodeId,
                attempt.LeaseEpoch,
                attempt.FencingTokenDigest,
                WorkerCleanupAuthorizationKind.PUBLISHED_ARTIFACT,
                renewed.AuthorizationHandle,
                renewed.AuthorizationDigest,
                replay.EvidenceDigest,
                Digest('3'),
                DateTimeOffset.UtcNow),
            CancellationToken.None);

        Assert.Equal(first, replay);
        Assert.True(adapter.Acknowledged);
        Assert.Equal(
            original.AuthorizationDigest,
            states.Load(attempt.AttemptHandle)
                .CleanupIntent?.AuthorizationDigest);
        Assert.Equal(
            Digest('3'),
            states.Load(attempt.AttemptHandle)
                .DataHubAcknowledgementDigest);
    }

    [Fact]
    public async Task CleanupResumesFromPersistedIntentAfterWslDeleteBeforeReceiptSave()
    {
        WorkerAttemptDescription attempt = Attempt();
        var states = new MemoryStateStore();
        var adapter = new RecordingIfcAdapter();
        using var slots = new WorkerSlotManager(new WorkerSlotLimits(0, 1, 1, 1));
        var host = new WindowsBimAttemptHost(
            ActiveRoot(),
            attempt.NodeId,
            TestWorkspace(),
            adapter,
            states,
            slots,
            TimeProvider.System,
            directoryLeases:
                new RecordingLocalAttemptDirectoryLeaseFactory());
        _ = await host.PrepareWorkspaceAsync(attempt, CancellationToken.None);
        var cleanup = new WorkerCleanupRequest(
            attempt.AttemptHandle,
            attempt.JobHandle,
            attempt.NodeId,
            attempt.LeaseEpoch,
            attempt.FencingTokenDigest,
            WorkerCleanupAuthorizationKind.PUBLISHED_ARTIFACT,
            "bimcleanup_" + new string('7', 64),
            null,
            "bimpublication_" + new string('6', 64),
            "bimbatch_" + new string('5', 64),
            Digest('4'),
            Digest('8'),
            DateTimeOffset.UtcNow.AddMinutes(-1),
            DateTimeOffset.UtcNow.AddMinutes(5));
        states.FailNextReceiptSave = true;

        await Assert.ThrowsAsync<IOException>(() => host.CleanupAsync(
            cleanup,
            CancellationToken.None));

        DurableIfcHostAttemptState interrupted = states.Load(
            attempt.AttemptHandle);
        Assert.NotNull(interrupted.CleanupIntent);
        Assert.Null(interrupted.DeletionReceipt);
        Assert.Equal(1, adapter.DeleteCalls);

        WorkerCleanupResult resumed = await host.CleanupAsync(
            cleanup,
            CancellationToken.None);

        Assert.Equal(WorkerCleanupOutcome.DELETED, resumed.Outcome);
        Assert.Equal(2, adapter.DeleteCalls);
        DurableIfcHostAttemptState completed = states.Load(
            attempt.AttemptHandle);
        Assert.Equal(interrupted.CleanupIntent, completed.CleanupIntent);
        Assert.NotNull(completed.DeletionReceipt);
    }

    [Fact]
    public async Task CleanupRotatesAnExpiredIntentBeforeAnyDeletionStarted()
    {
        WorkerAttemptDescription attempt = Attempt();
        var states = new MemoryStateStore();
        var adapter = new RecordingIfcAdapter();
        using var slots = new WorkerSlotManager(
            new WorkerSlotLimits(0, 1, 1, 1));
        var host = new WindowsBimAttemptHost(
            ActiveRoot(),
            attempt.NodeId,
            TestWorkspace(),
            adapter,
            states,
            slots,
            TimeProvider.System,
            directoryLeases:
                new RecordingLocalAttemptDirectoryLeaseFactory());
        _ = await host.PrepareWorkspaceAsync(attempt, CancellationToken.None);
        WorkerCleanupRequest rotated = Cleanup(attempt) with
        {
            AuthorizationHandle = "bimcleanup_" + new string('9', 64),
            AuthorizationDigest = Digest('9'),
        };
        DurableIfcHostAttemptState prepared = states.Load(
            attempt.AttemptHandle);
        states.Save(prepared with
        {
            Attempt = prepared.Attempt with
            {
                MarkerDigest = Digest('d'),
                ContainerName = "zhuoyu-bim-ifc-test",
            },
            CleanupIntent = new IfcHostCleanupAuthorizationDigest(
                new WorkerBinding(
                    attempt.NodeId,
                    attempt.AttemptHandle,
                    attempt.LeaseEpoch,
                    attempt.FencingTokenDigest),
                attempt.JobHandle,
                Digest('8'),
                ServerAttemptStatus.SUCCEEDED,
                rotated.PublicationHandle,
                rotated.BatchHandle,
                rotated.ArtifactSetDigest,
                DateTimeOffset.UtcNow.AddMinutes(-10),
                DateTimeOffset.UtcNow.AddMinutes(-5)),
        });

        WorkerCleanupResult result = await host.CleanupAsync(
            rotated,
            CancellationToken.None);

        Assert.Equal(WorkerCleanupOutcome.DELETED, result.Outcome);
        DurableIfcHostAttemptState completed = states.Load(
            attempt.AttemptHandle);
        Assert.Equal(
            Digest('9'),
            completed.CleanupIntent?.AuthorizationDigest);
        Assert.NotNull(completed.DeletionReceipt);
    }

    [Fact]
    public async Task RestartCompletesReceiptBoundLocalDeletionAfterMarkerLoss()
    {
        WorkerAttemptDescription attempt = Attempt();
        var states = new MemoryStateStore();
        var adapter = new RecordingIfcAdapter();
        var leases = new RecordingLocalAttemptDirectoryLeaseFactory
        {
            InterruptFirstDelete = true,
        };
        using var slots = new WorkerSlotManager(new WorkerSlotLimits(0, 1, 1, 1));
        var host = new WindowsBimAttemptHost(
            ActiveRoot(),
            attempt.NodeId,
            TestWorkspace(),
            adapter,
            states,
            slots,
            TimeProvider.System,
            leases);
        _ = await host.PrepareWorkspaceAsync(attempt, CancellationToken.None);
        string activeAttempt = Path.Combine(
            ActiveRoot(),
            attempt.AttemptHandle);
        string nested = Path.Combine(activeAttempt, "nested");
        Directory.CreateDirectory(nested);
        File.WriteAllText(Path.Combine(nested, "already-removed.bin"), "first");
        File.WriteAllText(Path.Combine(nested, "still-present.bin"), "second");
        WorkerCleanupRequest cleanup = Cleanup(attempt);

        await Assert.ThrowsAsync<IOException>(() => host.CleanupAsync(
            cleanup,
            CancellationToken.None));

        DurableIfcHostAttemptState interrupted = states.Load(
            attempt.AttemptHandle);
        WindowsLocalDeletionCheckpoint checkpoint = Assert.IsType<
            WindowsLocalDeletionCheckpoint>(interrupted.LocalDeletion);
        Assert.Equal(
            WindowsLocalDeletionCheckpointState.DELETE_PENDING,
            checkpoint.State);
        Assert.NotNull(interrupted.DeletionReceipt);
        Assert.False(File.Exists(Path.Combine(
            checkpoint.QuarantineDirectoryPath,
            ".attempt-identity.json")));
        Assert.True(File.Exists(Path.Combine(
            checkpoint.QuarantineDirectoryPath,
            "nested",
            "still-present.bin")));

        var restarted = new WindowsBimAttemptHost(
            ActiveRoot(),
            attempt.NodeId,
            TestWorkspace(),
            adapter,
            states,
            slots,
            TimeProvider.System,
            leases);

        IReadOnlyList<WorkerWorkspaceObservation> discovered =
            await restarted.DiscoverWorkspacesAsync(CancellationToken.None);
        WorkerCleanupResult replay = await restarted.CleanupAsync(
            cleanup,
            CancellationToken.None);

        Assert.Single(discovered);
        Assert.False(Directory.Exists(checkpoint.QuarantineDirectoryPath));
        Assert.Equal(WorkerCleanupOutcome.DELETED, replay.Outcome);
        Assert.Equal(
            interrupted.DeletionReceipt!.DeletionTombstoneDigest,
            replay.EvidenceDigest);
        Assert.Equal(2, leases.DeleteCalls);
        Assert.Equal(
            WindowsLocalDeletionCheckpointState.DELETED,
            states.Load(attempt.AttemptHandle).LocalDeletion?.State);
        Assert.Equal(
            [
                "acquire",
                "read-identity",
                "read-identity",
                "delete-handle-bound",
                "dispose",
            ],
            leases.Events.TakeLast(5));
    }

    [Fact]
    public async Task MarkerlessReplayRejectsASameNameReplacementDirectory()
    {
        WorkerAttemptDescription attempt = Attempt();
        var states = new MemoryStateStore();
        var adapter = new RecordingIfcAdapter();
        var leases = new RecordingLocalAttemptDirectoryLeaseFactory
        {
            InterruptFirstDelete = true,
        };
        using var slots = new WorkerSlotManager(new WorkerSlotLimits(0, 1, 1, 1));
        var host = new WindowsBimAttemptHost(
            ActiveRoot(),
            attempt.NodeId,
            TestWorkspace(),
            adapter,
            states,
            slots,
            TimeProvider.System,
            leases);
        _ = await host.PrepareWorkspaceAsync(attempt, CancellationToken.None);

        await Assert.ThrowsAsync<IOException>(() => host.CleanupAsync(
            Cleanup(attempt),
            CancellationToken.None));
        WindowsLocalDeletionCheckpoint checkpoint = Assert.IsType<
            WindowsLocalDeletionCheckpoint>(
            states.Load(attempt.AttemptHandle).LocalDeletion);
        Directory.Delete(checkpoint.QuarantineDirectoryPath, recursive: true);
        Directory.CreateDirectory(checkpoint.QuarantineDirectoryPath);
        string replacement = Path.Combine(
            checkpoint.QuarantineDirectoryPath,
            "replacement-must-survive.txt");
        File.WriteAllText(replacement, "replacement");
        leases.DirectoryIdentity = new WindowsLocalAttemptDirectoryIdentity(7, 22);

        var restarted = new WindowsBimAttemptHost(
            ActiveRoot(),
            attempt.NodeId,
            TestWorkspace(),
            adapter,
            states,
            slots,
            TimeProvider.System,
            leases);

        await Assert.ThrowsAsync<InvalidDataException>(() =>
            restarted.DiscoverWorkspacesAsync(CancellationToken.None));

        Assert.True(File.Exists(replacement));
        Assert.Equal(1, leases.DeleteCalls);
    }

    [Fact]
    public async Task MarkerlessReplayRejectsAChangedQuarantineRoot()
    {
        WorkerAttemptDescription attempt = Attempt();
        var states = new MemoryStateStore();
        var adapter = new RecordingIfcAdapter();
        var leases = new RecordingLocalAttemptDirectoryLeaseFactory
        {
            InterruptFirstDelete = true,
        };
        using var slots = new WorkerSlotManager(new WorkerSlotLimits(0, 1, 1, 1));
        var host = new WindowsBimAttemptHost(
            ActiveRoot(),
            attempt.NodeId,
            TestWorkspace(),
            adapter,
            states,
            slots,
            TimeProvider.System,
            leases);
        _ = await host.PrepareWorkspaceAsync(attempt, CancellationToken.None);
        await Assert.ThrowsAsync<IOException>(() => host.CleanupAsync(
            Cleanup(attempt),
            CancellationToken.None));
        WindowsLocalDeletionCheckpoint checkpoint = Assert.IsType<
            WindowsLocalDeletionCheckpoint>(
            states.Load(attempt.AttemptHandle).LocalDeletion);
        string changedQuarantineRoot = Path.Combine(root, "changed-quarantine");

        var restarted = new WindowsBimAttemptHost(
            ActiveRoot(),
            attempt.NodeId,
            new WindowsAttemptWorkspace(
                ActiveRoot(),
                changedQuarantineRoot,
                new TestAttemptWorkspaceSecurity()),
            adapter,
            states,
            slots,
            TimeProvider.System,
            leases);

        await Assert.ThrowsAsync<InvalidDataException>(() =>
            restarted.DiscoverWorkspacesAsync(CancellationToken.None));

        Assert.True(Directory.Exists(checkpoint.QuarantineDirectoryPath));
        Assert.Equal(1, leases.DeleteCalls);
    }

    [Fact]
    public async Task MarkerlessReplayRejectsAReplacedRootWhenTheChildIsAbsent()
    {
        WorkerAttemptDescription attempt = Attempt();
        var states = new MemoryStateStore();
        var adapter = new RecordingIfcAdapter();
        var leases = new RecordingLocalAttemptDirectoryLeaseFactory
        {
            InterruptFirstDelete = true,
        };
        using var slots = new WorkerSlotManager(new WorkerSlotLimits(0, 1, 1, 1));
        var host = new WindowsBimAttemptHost(
            ActiveRoot(),
            attempt.NodeId,
            TestWorkspace(),
            adapter,
            states,
            slots,
            TimeProvider.System,
            leases);
        _ = await host.PrepareWorkspaceAsync(attempt, CancellationToken.None);
        await Assert.ThrowsAsync<IOException>(() => host.CleanupAsync(
            Cleanup(attempt),
            CancellationToken.None));
        WindowsLocalDeletionCheckpoint checkpoint = Assert.IsType<
            WindowsLocalDeletionCheckpoint>(
            states.Load(attempt.AttemptHandle).LocalDeletion);
        Directory.Delete(checkpoint.QuarantineDirectoryPath, recursive: true);
        leases.RootIdentity = new WindowsLocalAttemptDirectoryIdentity(7, 99);
        leases.Events.Clear();

        var restarted = new WindowsBimAttemptHost(
            ActiveRoot(),
            attempt.NodeId,
            TestWorkspace(),
            adapter,
            states,
            slots,
            TimeProvider.System,
            leases);

        await Assert.ThrowsAsync<InvalidDataException>(() =>
            restarted.DiscoverWorkspacesAsync(CancellationToken.None));

        Assert.Equal(
            WindowsLocalDeletionCheckpointState.DELETE_PENDING,
            states.Load(attempt.AttemptHandle).LocalDeletion?.State);
    }

    [Fact]
    public async Task MarkerlessReplayFailsClosedWhenDirectoryIdentityIsUnavailable()
    {
        WorkerAttemptDescription attempt = Attempt();
        var states = new MemoryStateStore();
        var adapter = new RecordingIfcAdapter();
        var leases = new RecordingLocalAttemptDirectoryLeaseFactory
        {
            InterruptFirstDelete = true,
        };
        using var slots = new WorkerSlotManager(new WorkerSlotLimits(0, 1, 1, 1));
        var host = new WindowsBimAttemptHost(
            ActiveRoot(),
            attempt.NodeId,
            TestWorkspace(),
            adapter,
            states,
            slots,
            TimeProvider.System,
            leases);
        _ = await host.PrepareWorkspaceAsync(attempt, CancellationToken.None);
        await Assert.ThrowsAsync<IOException>(() => host.CleanupAsync(
            Cleanup(attempt),
            CancellationToken.None));
        WindowsLocalDeletionCheckpoint checkpoint = Assert.IsType<
            WindowsLocalDeletionCheckpoint>(
            states.Load(attempt.AttemptHandle).LocalDeletion);
        leases.Available = false;

        var restarted = new WindowsBimAttemptHost(
            ActiveRoot(),
            attempt.NodeId,
            TestWorkspace(),
            adapter,
            states,
            slots,
            TimeProvider.System,
            leases);

        await Assert.ThrowsAsync<InvalidDataException>(() =>
            restarted.DiscoverWorkspacesAsync(CancellationToken.None));

        Assert.True(Directory.Exists(checkpoint.QuarantineDirectoryPath));
        Assert.Equal(1, leases.DeleteCalls);
    }

    [Fact]
    public async Task ReceiptBoundLocalRecoveryRejectsAnotherAttemptIdentity()
    {
        WorkerAttemptDescription attempt = Attempt();
        var states = new MemoryStateStore();
        var adapter = new RecordingIfcAdapter();
        var leases = new RecordingLocalAttemptDirectoryLeaseFactory
        {
            InterruptFirstDelete = true,
        };
        using var slots = new WorkerSlotManager(new WorkerSlotLimits(0, 1, 1, 1));
        var host = new WindowsBimAttemptHost(
            ActiveRoot(),
            attempt.NodeId,
            TestWorkspace(),
            adapter,
            states,
            slots,
            TimeProvider.System,
            leases);
        _ = await host.PrepareWorkspaceAsync(attempt, CancellationToken.None);
        await Assert.ThrowsAsync<IOException>(() => host.CleanupAsync(
            Cleanup(attempt),
            CancellationToken.None));
        DurableIfcHostAttemptState interrupted = states.Load(
            attempt.AttemptHandle);
        WindowsLocalDeletionCheckpoint checkpoint = Assert.IsType<
            WindowsLocalDeletionCheckpoint>(interrupted.LocalDeletion);
        AttemptWorkspaceIdentity anotherIdentity = new(
            checkpoint.Identity.NodeId,
            "bimattempt_" + new string('f', 64),
            checkpoint.Identity.JobHandle,
            checkpoint.Identity.LeaseEpoch,
            checkpoint.Identity.FencingTokenDigest,
            checkpoint.Identity.SourceHandle,
            checkpoint.Identity.SourceBindingDigest,
            checkpoint.Identity.SourceSha256);
        states.Save(interrupted with
        {
            LocalDeletion = checkpoint with { Identity = anotherIdentity },
        });

        var restarted = new WindowsBimAttemptHost(
            ActiveRoot(),
            attempt.NodeId,
            TestWorkspace(),
            adapter,
            states,
            slots,
            TimeProvider.System,
            leases);

        await Assert.ThrowsAsync<InvalidDataException>(() =>
            restarted.DiscoverWorkspacesAsync(CancellationToken.None));

        Assert.True(Directory.Exists(checkpoint.QuarantineDirectoryPath));
        Assert.Equal(1, leases.DeleteCalls);
    }

    [Fact]
    public async Task MissingMarkerWithoutReceiptBoundCheckpointRemainsAnOrphanFailure()
    {
        WorkerAttemptDescription attempt = Attempt();
        var states = new MemoryStateStore();
        var adapter = new RecordingIfcAdapter();
        using var slots = new WorkerSlotManager(new WorkerSlotLimits(0, 1, 1, 1));
        var workspaces = new WindowsAttemptWorkspace(
            ActiveRoot(),
            QuarantineRoot(),
            new TestAttemptWorkspaceSecurity());
        var host = new WindowsBimAttemptHost(
            ActiveRoot(),
            attempt.NodeId,
            workspaces,
            adapter,
            states,
            slots,
            TimeProvider.System);
        _ = await host.PrepareWorkspaceAsync(attempt, CancellationToken.None);
        QuarantinedAttemptWorkspace quarantined = workspaces.Quarantine(
            Assert.Single(workspaces.DiscoverActive()));
        File.Delete(quarantined.IdentityMarkerPath);

        await Assert.ThrowsAsync<InvalidDataException>(() =>
            host.DiscoverWorkspacesAsync(CancellationToken.None));

        Assert.True(Directory.Exists(quarantined.DirectoryPath));
        Assert.Null(states.Load(attempt.AttemptHandle).LocalDeletion);
    }

    [Fact]
    public async Task ReceiptBoundRecoveryRejectsLinksInsideMarkerlessResiduals()
    {
        if (OperatingSystem.IsWindows()) return;

        WorkerAttemptDescription attempt = Attempt();
        var states = new MemoryStateStore();
        var adapter = new RecordingIfcAdapter();
        var leases = new RecordingLocalAttemptDirectoryLeaseFactory
        {
            InterruptFirstDelete = true,
        };
        using var slots = new WorkerSlotManager(new WorkerSlotLimits(0, 1, 1, 1));
        var host = new WindowsBimAttemptHost(
            ActiveRoot(),
            attempt.NodeId,
            TestWorkspace(),
            adapter,
            states,
            slots,
            TimeProvider.System,
            leases);
        _ = await host.PrepareWorkspaceAsync(attempt, CancellationToken.None);
        await Assert.ThrowsAsync<IOException>(() => host.CleanupAsync(
            Cleanup(attempt),
            CancellationToken.None));
        WindowsLocalDeletionCheckpoint checkpoint = Assert.IsType<
            WindowsLocalDeletionCheckpoint>(
            states.Load(attempt.AttemptHandle).LocalDeletion);
        string outside = Path.Combine(root, "outside-must-survive");
        Directory.CreateDirectory(outside);
        Directory.CreateSymbolicLink(
            Path.Combine(checkpoint.QuarantineDirectoryPath, "escape"),
            outside);

        var restarted = new WindowsBimAttemptHost(
            ActiveRoot(),
            attempt.NodeId,
            TestWorkspace(),
            adapter,
            states,
            slots,
            TimeProvider.System,
            leases);

        await Assert.ThrowsAsync<InvalidDataException>(() =>
            restarted.DiscoverWorkspacesAsync(CancellationToken.None));

        Assert.True(Directory.Exists(outside));
        Assert.True(Directory.Exists(checkpoint.QuarantineDirectoryPath));
        Assert.Equal(1, leases.DeleteCalls);
    }

    [Theory]
    [InlineData("root-junction")]
    [InlineData("root-identity-drift")]
    [InlineData("directory-identity-drift-between-checks")]
    [InlineData("concurrent-same-name-replacement")]
    public async Task MarkerlessReplayFailsClosedForHandleLeaseAttack(
        string attack)
    {
        WorkerAttemptDescription attempt = Attempt();
        var states = new MemoryStateStore();
        var adapter = new RecordingIfcAdapter();
        var leases = new RecordingLocalAttemptDirectoryLeaseFactory
        {
            InterruptFirstDelete = true,
        };
        using var slots = new WorkerSlotManager(new WorkerSlotLimits(0, 1, 1, 1));
        var host = new WindowsBimAttemptHost(
            ActiveRoot(),
            attempt.NodeId,
            TestWorkspace(),
            adapter,
            states,
            slots,
            TimeProvider.System,
            leases);
        _ = await host.PrepareWorkspaceAsync(attempt, CancellationToken.None);
        await Assert.ThrowsAsync<IOException>(() => host.CleanupAsync(
            Cleanup(attempt),
            CancellationToken.None));
        WindowsLocalDeletionCheckpoint checkpoint = Assert.IsType<
            WindowsLocalDeletionCheckpoint>(
            states.Load(attempt.AttemptHandle).LocalDeletion);
        string survivor = Path.Combine(
            checkpoint.QuarantineDirectoryPath,
            "must-survive.txt");
        File.WriteAllText(survivor, "survivor");
        switch (attack)
        {
            case "root-junction":
                leases.RejectRootJunction = true;
                break;
            case "root-identity-drift":
                leases.RootIdentity = new WindowsLocalAttemptDirectoryIdentity(7, 99);
                break;
            case "directory-identity-drift-between-checks":
                leases.DriftDirectoryIdentityBetweenChecks = true;
                break;
            case "concurrent-same-name-replacement":
                leases.RejectConcurrentReplacement = true;
                break;
            default:
                throw new InvalidOperationException("Unknown attack test case.");
        }
        leases.Events.Clear();

        var restarted = new WindowsBimAttemptHost(
            ActiveRoot(),
            attempt.NodeId,
            TestWorkspace(),
            adapter,
            states,
            slots,
            TimeProvider.System,
            leases);

        await Assert.ThrowsAsync<InvalidDataException>(() =>
            restarted.DiscoverWorkspacesAsync(CancellationToken.None));

        Assert.True(File.Exists(survivor));
        Assert.Equal(1, leases.DeleteCalls);
        Assert.Equal(
            WindowsLocalDeletionCheckpointState.DELETE_PENDING,
            states.Load(attempt.AttemptHandle).LocalDeletion?.State);
        Assert.Equal("acquire", leases.Events[0]);
        if (attack == "root-junction")
        {
            Assert.Equal(["acquire"], leases.Events);
        }
        else
        {
            Assert.Equal("dispose", leases.Events[^1]);
        }
    }

    [Fact]
    [SupportedOSPlatform("windows")]
    public void WindowsHandleLeaseBlocksReplacementAndDisposesTheExactDirectory()
    {
        if (!OperatingSystem.IsWindows()) return;
        string quarantineRoot = QuarantineRoot();
        string directory = Path.Combine(quarantineRoot, "leased-attempt");
        string replacement = Path.Combine(quarantineRoot, "replacement");
        Directory.CreateDirectory(directory);
        File.WriteAllText(Path.Combine(directory, "payload.bin"), "payload");

        using IWindowsLocalAttemptDirectoryLease lease =
            WindowsNtfsLocalAttemptDirectoryLeaseFactory.Instance.Acquire(
                quarantineRoot,
                directory);
        WindowsLocalAttemptDirectoryLeaseIdentity first = lease.ReadIdentity();

        Assert.ThrowsAny<IOException>(() =>
            Directory.Move(directory, replacement));
        Assert.Equal(first, lease.ReadIdentity());

        lease.DeleteRecursively();

        Assert.False(Directory.Exists(directory));
        Assert.False(Directory.Exists(replacement));
    }

    [Fact]
    public async Task CleanupRejectsAnAuthorizationThatIsNotYetValid()
    {
        WorkerAttemptDescription attempt = Attempt();
        var states = new MemoryStateStore();
        var adapter = new RecordingIfcAdapter();
        using var slots = new WorkerSlotManager(new WorkerSlotLimits(0, 1, 1, 1));
        var host = new WindowsBimAttemptHost(
            ActiveRoot(),
            attempt.NodeId,
            TestWorkspace(),
            adapter,
            states,
            slots,
            TimeProvider.System);
        _ = await host.PrepareWorkspaceAsync(attempt, CancellationToken.None);
        DateTimeOffset now = DateTimeOffset.UtcNow;
        var cleanup = new WorkerCleanupRequest(
            attempt.AttemptHandle,
            attempt.JobHandle,
            attempt.NodeId,
            attempt.LeaseEpoch,
            attempt.FencingTokenDigest,
            WorkerCleanupAuthorizationKind.PUBLISHED_ARTIFACT,
            "bimcleanup_" + new string('7', 64),
            null,
            "bimpublication_" + new string('6', 64),
            "bimbatch_" + new string('5', 64),
            Digest('4'),
            Digest('8'),
            now.AddMinutes(5),
            now.AddMinutes(10));

        await Assert.ThrowsAsync<InvalidOperationException>(() =>
            host.CleanupAsync(cleanup, CancellationToken.None));

        Assert.Null(states.Load(attempt.AttemptHandle).CleanupIntent);
        Assert.Equal(0, adapter.DeleteCalls);
    }

    [Fact]
    public async Task RejectsAClaimForAnotherNodeBeforeCreatingWorkspace()
    {
        WorkerAttemptDescription attempt = Attempt() with
        {
            NodeId = "bimnode_" + new string('9', 64),
        };
        var states = new MemoryStateStore();
        using var slots = new WorkerSlotManager(new WorkerSlotLimits(0, 1, 1, 1));
        var host = new WindowsBimAttemptHost(
            ActiveRoot(),
            "bimnode_" + new string('1', 64),
            TestWorkspace(),
            new RecordingIfcAdapter(),
            states,
            slots,
            TimeProvider.System);

        await Assert.ThrowsAsync<InvalidDataException>(() =>
            host.PrepareWorkspaceAsync(attempt, CancellationToken.None));

        Assert.Equal(0, states.Count);
        Assert.False(Directory.Exists(
            Path.Combine(ActiveRoot(), attempt.AttemptHandle)));
    }

    [Fact]
    public async Task RejectsMismatchedDurableSourceIdentityBeforeCleanup()
    {
        WorkerAttemptDescription attempt = Attempt();
        var states = new MemoryStateStore();
        var adapter = new RecordingIfcAdapter();
        using var slots = new WorkerSlotManager(new WorkerSlotLimits(0, 1, 1, 1));
        var host = new WindowsBimAttemptHost(
            ActiveRoot(),
            attempt.NodeId,
            TestWorkspace(),
            adapter,
            states,
            slots,
            TimeProvider.System);
        _ = await host.PrepareWorkspaceAsync(attempt, CancellationToken.None);
        DurableIfcHostAttemptState persisted = states.Load(
            attempt.AttemptHandle);
        states.Save(persisted with
        {
            Identity = new AttemptWorkspaceIdentity(
                attempt.NodeId,
                attempt.AttemptHandle,
                attempt.JobHandle,
                attempt.LeaseEpoch,
                attempt.FencingTokenDigest,
                "bimsource_" + new string('f', 64),
                Digest('e'),
                attempt.SourceContentSha256),
        });
        var cleanup = new WorkerCleanupRequest(
            attempt.AttemptHandle,
            attempt.JobHandle,
            attempt.NodeId,
            attempt.LeaseEpoch,
            attempt.FencingTokenDigest,
            WorkerCleanupAuthorizationKind.PUBLISHED_ARTIFACT,
            "bimcleanup_" + new string('7', 64),
            null,
            "bimpublication_" + new string('6', 64),
            "bimbatch_" + new string('5', 64),
            Digest('4'),
            Digest('8'),
            DateTimeOffset.UtcNow.AddMinutes(-1),
            DateTimeOffset.UtcNow.AddMinutes(5));

        InvalidDataException error = await Assert.ThrowsAsync<InvalidDataException>(() =>
            host.CleanupAsync(cleanup, CancellationToken.None));

        Assert.Equal(
            "RECOVERY_HOST_STATE_INVALID",
            error.Data["BimWorkerSafeFailureCode"]);
        Assert.False(adapter.Deleted);
        Assert.Equal(1, states.Count);
    }

    [Fact]
    public async Task RejectsMismatchedDurableLogicalModelBeforeRecreatingMissingWorkspace()
    {
        WorkerAttemptDescription attempt = Attempt();
        var states = new MemoryStateStore();
        using var slots = new WorkerSlotManager(new WorkerSlotLimits(0, 1, 1, 1));
        var host = new WindowsBimAttemptHost(
            ActiveRoot(),
            attempt.NodeId,
            TestWorkspace(),
            new RecordingIfcAdapter(),
            states,
            slots,
            TimeProvider.System);
        _ = await host.PrepareWorkspaceAsync(attempt, CancellationToken.None);
        Directory.Delete(
            Path.Combine(ActiveRoot(), attempt.AttemptHandle),
            recursive: true);
        WorkerAttemptDescription differentModel = attempt with
        {
            ModelHandle = "bimmodel_" + new string('f', 64),
        };

        await Assert.ThrowsAsync<InvalidDataException>(() =>
            host.PrepareWorkspaceAsync(differentModel, CancellationToken.None));

        Assert.False(Directory.Exists(Path.Combine(
            ActiveRoot(),
            attempt.AttemptHandle)));
    }

    [Fact]
    public async Task RejectsLegacyDurableSchemaBeforeRecreatingMissingWorkspace()
    {
        WorkerAttemptDescription attempt = Attempt();
        var states = new MemoryStateStore();
        using var slots = new WorkerSlotManager(new WorkerSlotLimits(0, 1, 1, 1));
        var host = new WindowsBimAttemptHost(
            ActiveRoot(),
            attempt.NodeId,
            TestWorkspace(),
            new RecordingIfcAdapter(),
            states,
            slots,
            TimeProvider.System);
        _ = await host.PrepareWorkspaceAsync(attempt, CancellationToken.None);
        DurableIfcHostAttemptState persisted = states.Load(attempt.AttemptHandle);
        states.Save(persisted with { SchemaVersion = "windows-ifc-host-state/2" });
        Directory.Delete(
            Path.Combine(ActiveRoot(), attempt.AttemptHandle),
            recursive: true);

        await Assert.ThrowsAsync<InvalidDataException>(() =>
            host.PrepareWorkspaceAsync(attempt, CancellationToken.None));

        Assert.False(Directory.Exists(Path.Combine(
            ActiveRoot(),
            attempt.AttemptHandle)));
    }

    public void Dispose()
    {
        if (Directory.Exists(root)) Directory.Delete(root, recursive: true);
    }

    private string ActiveRoot() => Path.Combine(root, "active");

    private string QuarantineRoot() => Path.Combine(root, "quarantine");

    private WindowsAttemptWorkspace TestWorkspace() => new(
        ActiveRoot(),
        QuarantineRoot(),
        new TestAttemptWorkspaceSecurity());

    private static WorkerAttemptDescription Attempt() => new(
        "bimnode_" + new string('1', 64),
        "bimattempt_" + new string('2', 64),
        "bimjob_" + new string('3', 64),
        4,
        Digest('4'),
        "bimsource_" + new string('5', 64),
        Digest('5'),
        WorkerNodeCapability.IFC_OPEN_SOURCE,
        "bimproject_" + new string('6', 64),
        "bimmodel_" + new string('7', 64),
        "bimfile_" + new string('8', 64),
        "bimrevision_" + new string('9', 64),
        WorkerSourceFormat.IFC,
        1024,
        Digest('a'),
        WorkerBimProfile.BIM_VIEW,
        "IFC_OPEN_SOURCE",
        Digest('b'),
        Digest('c'),
        "bim-lw-package/v2");

    private static WorkerCleanupRequest Cleanup(
        WorkerAttemptDescription attempt) => new(
        attempt.AttemptHandle,
        attempt.JobHandle,
        attempt.NodeId,
        attempt.LeaseEpoch,
        attempt.FencingTokenDigest,
        WorkerCleanupAuthorizationKind.PUBLISHED_ARTIFACT,
        "bimcleanup_" + new string('7', 64),
        null,
        "bimpublication_" + new string('6', 64),
        "bimbatch_" + new string('5', 64),
        Digest('4'),
        Digest('8'),
        DateTimeOffset.UtcNow.AddMinutes(-1),
        DateTimeOffset.UtcNow.AddMinutes(5));

    private static string Digest(char value) => new(value, 64);

    private sealed class TestAttemptWorkspaceSecurity : IAttemptWorkspaceSecurity
    {
        public void Prepare(
            string rootDirectory,
            string path,
            AttemptWorkspacePathKind kind)
        {
            if (kind == AttemptWorkspacePathKind.Root)
            {
                Directory.CreateDirectory(path);
            }
        }

        public void Validate(
            string rootDirectory,
            string path,
            AttemptWorkspacePathKind kind)
        {
        }
    }

    private sealed class MemoryStateStore : IIfcHostAttemptStateStore
    {
        private readonly Dictionary<string, DurableIfcHostAttemptState> values =
            new(StringComparer.Ordinal);

        public int Count => values.Count;

        public bool FailNextReceiptSave { get; set; }

        public IReadOnlyList<DurableIfcHostAttemptState> Enumerate() =>
            values.Values.ToArray();

        public DurableIfcHostAttemptState Load(string attemptHandle) =>
            values[attemptHandle];

        public void Save(DurableIfcHostAttemptState state)
        {
            if (FailNextReceiptSave && state.DeletionReceipt is not null)
            {
                FailNextReceiptSave = false;
                throw new IOException("simulated crash before receipt persistence");
            }
            values[state.Attempt.AttemptHandle] = state;
        }

        public void Delete(string attemptHandle) => values.Remove(attemptHandle);
    }

    private sealed class RecordingIfcAdapter : IIfcHostAdapter
    {
        public bool Acknowledged { get; private set; }

        public bool Deleted { get; private set; }

        public int DeleteCalls { get; private set; }

        public IReadOnlyList<IfcHostContainerProof> ConversionProofs { get; init; } = [];

        public int ProofsPersisted { get; private set; }

        public int ConvertCalls { get; private set; }

        public Action? AfterEachProofPersisted { get; set; }

        public Exception? ImportFailure { get; init; }

        public Exception? ConversionFailure { get; init; }

        private string? AcknowledgementDigest { get; set; }

        public Task<IfcHostAttempt> RehydrateAndVerifyAsync(
            IfcHostAttempt persistedAttempt,
            CancellationToken cancellationToken) => Task.FromResult(
                persistedAttempt with
                {
                    MarkerDigest = Digest('d'),
                    ContainerName = "zhuoyu-bim-ifc-test",
                });

        public Task<IfcHostAttempt> BindForCleanupAsync(
            IfcHostAttempt persistedAttempt,
            IfcHostCleanupAuthorizationDigest cleanupAuthorization,
            CancellationToken cancellationToken) => Task.FromResult(
                persistedAttempt with
                {
                    MarkerDigest = Digest('d'),
                    ContainerName = "zhuoyu-bim-ifc-test",
                });

        public Task<IfcHostDeletionReceiptIdentity> QuarantineAndDeleteAsync(
            IfcHostAttempt attempt,
            IfcHostCleanupAuthorizationDigest cleanupAuthorization,
            CancellationToken cancellationToken)
        {
            Deleted = true;
            DeleteCalls++;
            return Task.FromResult(new IfcHostDeletionReceiptIdentity(
                    cleanupAuthorization.Binding.NodeId,
                    cleanupAuthorization.JobHandle,
                    cleanupAuthorization.Binding.AttemptHandle,
                    cleanupAuthorization.Binding.LeaseEpoch,
                    cleanupAuthorization.Binding.FencingTokenDigest,
                    Digest('d'),
                    cleanupAuthorization.AuthorizationDigest,
                    Digest('e')));
        }

        public Task<IfcHostDeletionReceipt> QueryDeletionReceiptAsync(
            IfcHostDeletionReceiptIdentity identity,
            CancellationToken cancellationToken) => Task.FromResult(new
                IfcHostDeletionReceipt(
                    Acknowledged
                        ? IfcHostDeletionReceiptState.ACKNOWLEDGED
                        : IfcHostDeletionReceiptState.DELETED,
                    identity,
                    AcknowledgementDigest));

        public Task<IfcHostDeletionReceipt> AcknowledgeDeletionReceiptAsync(
            IfcHostDeletionReceiptIdentity identity,
            string dataHubAcknowledgementDigest,
            CancellationToken cancellationToken)
        {
            Acknowledged = true;
            AcknowledgementDigest = dataHubAcknowledgementDigest;
            return Task.FromResult(new IfcHostDeletionReceipt(
                IfcHostDeletionReceiptState.ACKNOWLEDGED,
                identity,
                dataHubAcknowledgementDigest));
        }

        public Task<IfcHostAttempt> PrepareAndImportAsync(
            IfcHostAttempt attempt,
            string sourcePath,
            Stream source,
            CancellationToken cancellationToken) => ImportFailure is null
                ? Task.FromResult(attempt with
                {
                    MarkerDigest = Digest('d'),
                    ContainerName = "zhuoyu-bim-ifc-test",
                })
                : Task.FromException<IfcHostAttempt>(ImportFailure);

        public async Task<IfcArtifactPackage> ConvertAndExportAsync(
            IfcHostAttempt attempt,
            Func<IfcHostContainerProof, CancellationToken, Task> persistContainerProofAsync,
            CancellationToken cancellationToken)
        {
            ConvertCalls++;
            foreach (IfcHostContainerProof proof in ConversionProofs)
            {
                await persistContainerProofAsync(proof, cancellationToken);
                ProofsPersisted++;
                AfterEachProofPersisted?.Invoke();
            }
            if (ConversionFailure is not null)
            {
                throw ConversionFailure;
            }
            throw new InvalidOperationException(
                "simulated stop after container proof persistence");
        }

        public Task CancelAndConfirmStoppedAsync(
            IfcHostAttempt attempt,
            CancellationToken cancellationToken) => throw new NotSupportedException();
    }

    private sealed class RecordingLocalAttemptDirectoryLeaseFactory
        : IWindowsLocalAttemptDirectoryLeaseFactory
    {
        public int DeleteCalls { get; private set; }

        public bool InterruptFirstDelete { get; init; }

        public bool Available { get; set; } = true;

        public bool RejectRootJunction { get; set; }

        public bool RejectConcurrentReplacement { get; set; }

        public bool DriftDirectoryIdentityBetweenChecks { get; set; }

        public WindowsLocalAttemptDirectoryIdentity RootIdentity { get; set; } =
            new(7, 20);

        public WindowsLocalAttemptDirectoryIdentity DirectoryIdentity { get; set; } =
            new(7, 21);

        public List<string> Events { get; } = [];

        public IWindowsLocalAttemptDirectoryLease Acquire(
            string quarantineRootPath,
            string directoryPath)
        {
            Events.Add("acquire");
            if (!Available)
            {
                throw new InvalidDataException(
                    "simulated unavailable NTFS directory lease");
            }
            if (RejectRootJunction)
            {
                throw new InvalidDataException(
                    "simulated quarantine root junction");
            }
            return new RecordingLease(this, directoryPath);
        }

        public IWindowsLocalAttemptRootLease AcquireRoot(
            string quarantineRootPath)
        {
            Events.Add("acquire-root");
            if (!Available)
            {
                throw new InvalidDataException(
                    "simulated unavailable NTFS root lease");
            }
            if (RejectRootJunction)
            {
                throw new InvalidDataException(
                    "simulated quarantine root junction");
            }
            return new RecordingRootLease(this, quarantineRootPath);
        }

        private sealed class RecordingLease(
            RecordingLocalAttemptDirectoryLeaseFactory owner,
            string directoryPath) : IWindowsLocalAttemptDirectoryLease
        {
            private int reads;
            private bool disposed;

            public WindowsLocalAttemptDirectoryLeaseIdentity ReadIdentity()
            {
                ObjectDisposedException.ThrowIf(disposed, this);
                owner.Events.Add("read-identity");
                reads++;
                WindowsLocalAttemptDirectoryIdentity directoryIdentity =
                    owner.DriftDirectoryIdentityBetweenChecks && reads > 1
                        ? new WindowsLocalAttemptDirectoryIdentity(
                            owner.DirectoryIdentity.VolumeSerialNumber,
                            owner.DirectoryIdentity.FileId + 1)
                        : owner.DirectoryIdentity;
                return new WindowsLocalAttemptDirectoryLeaseIdentity(
                    owner.RootIdentity,
                    directoryIdentity);
            }

            public void DeleteRecursively()
            {
                ObjectDisposedException.ThrowIf(disposed, this);
                owner.Events.Add("delete-handle-bound");
                if (owner.RejectConcurrentReplacement)
                {
                    throw new InvalidDataException(
                        "simulated concurrent same-name replacement");
                }
                owner.DeleteCalls++;
                if (owner.InterruptFirstDelete && owner.DeleteCalls == 1)
                {
                    File.Delete(Path.Combine(
                        directoryPath,
                        ".attempt-identity.json"));
                    string partiallyDeleted = Path.Combine(
                        directoryPath,
                        "nested",
                        "already-removed.bin");
                    if (File.Exists(partiallyDeleted)) File.Delete(partiallyDeleted);
                    throw new IOException(
                        "simulated interrupted handle-bound recursive deletion");
                }

                WorkspacePathGuard.RejectExistingLinks(directoryPath);
                WorkspacePathGuard.RejectLinksRecursively(directoryPath);
                Directory.Delete(directoryPath, recursive: true);
            }

            public void Dispose()
            {
                if (disposed) return;
                disposed = true;
                owner.Events.Add("dispose");
            }
        }

        private sealed class RecordingRootLease(
            RecordingLocalAttemptDirectoryLeaseFactory owner,
            string quarantineRootPath) : IWindowsLocalAttemptRootLease
        {
            private bool disposed;

            public WindowsLocalAttemptDirectoryIdentity ReadIdentity()
            {
                ObjectDisposedException.ThrowIf(disposed, this);
                owner.Events.Add("read-root-identity");
                return owner.RootIdentity;
            }

            public bool ChildExists(string directoryPath)
            {
                ObjectDisposedException.ThrowIf(disposed, this);
                owner.Events.Add("read-root-child");
                string expectedParent = Path.TrimEndingDirectorySeparator(
                    Path.GetFullPath(quarantineRootPath));
                string? actualParent = Path.GetDirectoryName(
                    Path.GetFullPath(directoryPath));
                if (actualParent is null
                    || !StringComparer.OrdinalIgnoreCase.Equals(
                        expectedParent,
                        Path.TrimEndingDirectorySeparator(
                            Path.GetFullPath(actualParent))))
                {
                    throw new InvalidDataException(
                        "simulated root lease child escaped quarantine");
                }
                return Directory.Exists(directoryPath)
                    || File.Exists(directoryPath);
            }

            public void Dispose()
            {
                if (disposed) return;
                disposed = true;
                owner.Events.Add("dispose-root");
            }
        }
    }
}
