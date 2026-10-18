using System.Security.Cryptography;
using System.Text;
using Xunit;
using Wire = Zhuoyu.Bim.WorkerNode.Protocol.V1;

namespace Zhuoyu.Bim.WorkerNode.Core.Tests;

public sealed class BimWorkerNodeRuntimeTests : IDisposable
{
    private readonly string root = Path.Combine(
        Path.GetTempPath(),
        "zhuoyu-runtime-" + Guid.NewGuid().ToString("N"));

    [Fact]
    public async Task RunsClaimThroughAuthorizedCleanupAndAcknowledgement()
    {
        RuntimeFixture fixture = CreateFixture();
        await fixture.Runtime.RegisterAsync(
            CapabilityReport(),
            CancellationToken.None);
        Assert.Empty(await fixture.Runtime.RecoverAsync(CancellationToken.None));

        WorkerCycleResult result = await fixture.Runtime.TryRunOneAsync(
            new WorkerClaimCapacity(
                [WorkerNodeCapability.IFC_OPEN_SOURCE],
                AvailableRvtSlots: 0,
                AvailableIfcSlots: 1),
            CancellationToken.None);

        Assert.Equal(WorkerCycleDisposition.COMPLETED, result.Disposition);
        Assert.Equal(fixture.Remote.AttemptHandle, result.AttemptHandle);
        Assert.Equal(
            AttemptState.COMPLETED,
            fixture.Snapshots.Load(fixture.Remote.AttemptHandle).Snapshot.State);
        Assert.Equal(1, fixture.Host.PrepareCalls);
        Assert.Equal(1, fixture.Host.ExecuteCalls);
        Assert.Equal(1, fixture.Host.CleanupCalls);
        Assert.True(fixture.Remote.RenewCalls >= 4);
        Assert.Equal(1, fixture.Remote.UploadCalls);
        Assert.Equal(1, fixture.Remote.AcknowledgementCalls);
        Assert.All(
            fixture.Remote.LastUpload!.Files,
            file => Assert.StartsWith("attempt/artifacts/", file.RelativePath));
        Assert.NotNull(fixture.Host.LastCleanup);
        Assert.NotEqual(
            fixture.Remote.CleanupCredential,
            fixture.Host.LastCleanup!.AuthorizationDigest);
        Assert.Equal(64, fixture.Host.LastCleanup.AuthorizationDigest.Length);
        Assert.Equal(
            fixture.Time.GetUtcNow(),
            fixture.Host.LastCleanup.AuthorizationIssuedAt);
        Assert.NotNull(fixture.Host.LastAttempt);
        Assert.Equal(fixture.Remote.NodeId, fixture.Host.LastAttempt!.NodeId);
        Assert.Equal(1, fixture.Host.LastAttempt.LeaseEpoch);
        Assert.Equal(Digest('d'), fixture.Host.LastAttempt.FencingTokenDigest);
        Assert.Equal(Handle("bimsource_", '4'), fixture.Host.LastAttempt!.SourceHandle);
        Assert.Equal(Digest('9'), fixture.Host.LastAttempt.SourceBindingDigest);
        Assert.Equal(Digest('f'), fixture.Host.LastAttempt.ConfigDigest);
        Assert.Equal(Digest('e'), fixture.Host.LastAttempt.PackagePlanDigest);
        Assert.Equal(1, fixture.Host.CleanupAcknowledgementCalls);
        Assert.Equal(1, fixture.Host.FinalizeCalls);
        Assert.Equal(
            fixture.Host.LastCleanup.AuthorizationDigest,
            fixture.Host.LastCleanupAcknowledgement!.AuthorizationDigest);
    }

    [Fact]
    public async Task FinalizeOutcomeUnknownAdvancesToPublicationReconciliation()
    {
        RuntimeFixture fixture = CreateFixture();
        fixture.Remote.UploadState = Wire.FinalizeState.OUTCOME_UNKNOWN;
        await fixture.Runtime.RegisterAsync(
            CapabilityReport(),
            CancellationToken.None);
        Assert.Empty(await fixture.Runtime.RecoverAsync(CancellationToken.None));

        WorkerCycleResult result = await fixture.Runtime.TryRunOneAsync(
            ClaimCapacity(),
            CancellationToken.None);

        Assert.Equal(WorkerCycleDisposition.COMPLETED, result.Disposition);
        Assert.Equal(1, fixture.Remote.UploadCalls);
        Assert.Equal(
            AttemptState.COMPLETED,
            fixture.Snapshots.Load(fixture.Remote.AttemptHandle).Snapshot.State);
    }

    [Fact]
    public async Task LeaseCancellationStopsHostAndPreventsArtifactUpload()
    {
        RuntimeFixture fixture = CreateFixture();
        fixture.Remote.CancelOnPhase = Wire.LocalAttemptPhase.CONVERTING;
        fixture.Host.BlockExecutionUntilCanceled = true;
        await fixture.Runtime.RegisterAsync(
            CapabilityReport(),
            CancellationToken.None);
        await fixture.Runtime.RecoverAsync(CancellationToken.None);

        WorkerCycleResult result = await fixture.Runtime.TryRunOneAsync(
            new WorkerClaimCapacity(
                [WorkerNodeCapability.IFC_OPEN_SOURCE],
                AvailableRvtSlots: 0,
                AvailableIfcSlots: 1),
            CancellationToken.None);

        Assert.Equal(WorkerCycleDisposition.CANCELED, result.Disposition);
        Assert.Equal(0, fixture.Remote.UploadCalls);
        Assert.Equal(1, fixture.Remote.CancelAcknowledgementCalls);
        Assert.Equal(1, fixture.Host.QuarantineCalls);
        Assert.Equal(
            AttemptState.CANCELLED,
            fixture.Snapshots.Load(fixture.Remote.AttemptHandle).Snapshot.State);
    }

    [Fact]
    public async Task InitialLeaseRenewalFailureQuarantinesBeforeConversion()
    {
        RuntimeFixture fixture = CreateFixture();
        fixture.Remote.FailRenewOnPhase = Wire.LocalAttemptPhase.DOWNLOADING;
        await fixture.Runtime.RegisterAsync(
            CapabilityReport(),
            CancellationToken.None);
        await fixture.Runtime.RecoverAsync(CancellationToken.None);

        await Assert.ThrowsAsync<InvalidOperationException>(() =>
            fixture.Runtime.TryRunOneAsync(
                ClaimCapacity(),
                CancellationToken.None));

        Assert.Equal(0, fixture.Host.ExecuteCalls);
        Assert.Equal(0, fixture.Remote.UploadCalls);
        Assert.Equal(1, fixture.Host.QuarantineCalls);
    }

    [Fact]
    public async Task HostFailureStopsLeaseMonitorAndPreservesOriginalError()
    {
        RuntimeFixture fixture = CreateFixture();
        fixture.Host.FailExecution = true;
        await fixture.Runtime.RegisterAsync(
            CapabilityReport(),
            CancellationToken.None);
        await fixture.Runtime.RecoverAsync(CancellationToken.None);

        InvalidOperationException error = await Assert.ThrowsAsync<
            InvalidOperationException>(() => fixture.Runtime.TryRunOneAsync(
                ClaimCapacity(),
                CancellationToken.None).WaitAsync(TimeSpan.FromSeconds(2)));

        Assert.Equal("HOST_EXECUTION_FAILED", error.Message);
        Assert.Equal(0, fixture.Remote.UploadCalls);
    }

    [Fact]
    public async Task RetryableConversionFailureIsReportedAndCleanedBeforeRetry()
    {
        RuntimeFixture fixture = CreateFixture();
        fixture.Host.RetryableExecutionFailure = true;
        await fixture.Runtime.RegisterAsync(
            CapabilityReport(),
            CancellationToken.None);
        await fixture.Runtime.RecoverAsync(CancellationToken.None);

        WorkerCycleResult result = await fixture.Runtime.TryRunOneAsync(
            ClaimCapacity(),
            CancellationToken.None);

        Assert.Equal(WorkerCycleDisposition.FAILED, result.Disposition);
        Assert.Equal(1, fixture.Remote.FinalReportCalls);
        Assert.Equal(
            Wire.ServerAttemptStatus.RETRYABLE_FAILED,
            fixture.Remote.LastFinalReport!.Status);
        Assert.Equal(
            "CONVERSION_FAILED",
            fixture.Remote.LastFinalReport.FailureCode);
        Assert.Equal(1, fixture.Remote.TerminalCleanupAuthorizationCalls);
        Assert.Equal(1, fixture.Remote.TerminalCleanupAcknowledgementCalls);
        Assert.Equal(1, fixture.Host.CleanupCalls);
        Assert.Equal(
            WorkerCleanupAuthorizationKind.TERMINAL_ATTEMPT,
            fixture.Host.LastCleanup!.AuthorizationKind);
        Assert.Equal(0, fixture.Remote.UploadCalls);
        Assert.Equal(
            AttemptState.COMPLETED,
            fixture.Snapshots.Load(fixture.Remote.AttemptHandle).Snapshot.State);
    }

    [Fact]
    public async Task PublicationReadyWinsOneLateTerminalLeaseRejection()
    {
        RuntimeFixture fixture = CreateFixture();
        fixture.Remote.LeaseDuration = TimeSpan.FromMilliseconds(90);
        fixture.Remote.BlockPublicationMonitorRenewal = true;
        await fixture.Runtime.RegisterAsync(
            CapabilityReport(),
            CancellationToken.None);
        await fixture.Runtime.RecoverAsync(CancellationToken.None);

        Task<WorkerCycleResult> cycle = fixture.Runtime.TryRunOneAsync(
            ClaimCapacity(),
            CancellationToken.None);
        await fixture.Remote.PublicationMonitorRenewalStarted.Task.WaitAsync(
            TimeSpan.FromSeconds(2));
        await fixture.Remote.PublicationReadyResponseStarted.Task.WaitAsync(
            TimeSpan.FromSeconds(2));

        // Let the READY response complete before releasing the already in-flight
        // renewal. This is the production race: READY terminalizes the attempt,
        // so the platform correctly rejects that trailing renewal.
        await Task.Delay(TimeSpan.FromMilliseconds(50));
        fixture.Remote.ReleasePublicationMonitorRenewalFailure();

        WorkerCycleResult result = await cycle.WaitAsync(
            TimeSpan.FromSeconds(2));

        Assert.Equal(WorkerCycleDisposition.COMPLETED, result.Disposition);
        Assert.Equal(1, fixture.Host.CleanupCalls);
        Assert.Equal(1, fixture.Remote.AcknowledgementCalls);
        Assert.Equal(0, fixture.Host.QuarantineCalls);
        Assert.Equal(
            AttemptState.COMPLETED,
            fixture.Snapshots.Load(fixture.Remote.AttemptHandle).Snapshot.State);
    }

    [Fact]
    public async Task PublicationReadyDoesNotWaitForeverForLateTerminalLeaseRenewal()
    {
        RuntimeFixture fixture = CreateFixture();
        fixture.Remote.LeaseDuration = TimeSpan.FromMilliseconds(90);
        fixture.Remote.BlockPublicationMonitorRenewal = true;
        await fixture.Runtime.RegisterAsync(
            CapabilityReport(),
            CancellationToken.None);
        await fixture.Runtime.RecoverAsync(CancellationToken.None);

        Task<WorkerCycleResult> cycle = fixture.Runtime.TryRunOneAsync(
            ClaimCapacity(),
            CancellationToken.None);
        await fixture.Remote.PublicationMonitorRenewalStarted.Task.WaitAsync(
            TimeSpan.FromSeconds(2));
        await fixture.Remote.PublicationReadyResponseStarted.Task.WaitAsync(
            TimeSpan.FromSeconds(2));

        // The gateway has already committed READY, but an HTTP retry policy can
        // leave the older lease-renewal request in flight. Cleanup must not wait
        // indefinitely for a request whose server-side binding is now terminal.
        WorkerCycleResult result = await cycle.WaitAsync(
            TimeSpan.FromSeconds(3));

        Assert.Equal(WorkerCycleDisposition.COMPLETED, result.Disposition);
        Assert.Equal(1, fixture.Host.CleanupCalls);
        Assert.Equal(1, fixture.Remote.AcknowledgementCalls);
        Assert.Equal(0, fixture.Host.QuarantineCalls);
        Assert.Equal(
            AttemptState.COMPLETED,
            fixture.Snapshots.Load(fixture.Remote.AttemptHandle).Snapshot.State);
    }

    [Fact]
    public async Task PublicationReadyMayFinishJustAfterTerminalLeaseRejection()
    {
        RuntimeFixture fixture = CreateFixture();
        fixture.Remote.LeaseDuration = TimeSpan.FromMilliseconds(90);
        fixture.Remote.BlockPublicationMonitorRenewal = true;
        fixture.Remote.BlockPublicationReadyResponse = true;
        await fixture.Runtime.RegisterAsync(
            CapabilityReport(),
            CancellationToken.None);
        await fixture.Runtime.RecoverAsync(CancellationToken.None);

        Task<WorkerCycleResult> cycle = fixture.Runtime.TryRunOneAsync(
            ClaimCapacity(),
            CancellationToken.None);
        await fixture.Remote.PublicationMonitorRenewalStarted.Task.WaitAsync(
            TimeSpan.FromSeconds(2));
        await fixture.Remote.PublicationReadyResponseStarted.Task.WaitAsync(
            TimeSpan.FromSeconds(2));

        // The real gateway can commit READY, reject the already in-flight
        // renewal, and deliver the READY response a few milliseconds later.
        fixture.Remote.ReleasePublicationMonitorRenewalFailure();
        await Task.Delay(TimeSpan.FromMilliseconds(50));
        fixture.Remote.ReleasePublicationReadyResponse();

        WorkerCycleResult result = await cycle.WaitAsync(
            TimeSpan.FromSeconds(3));

        Assert.Equal(WorkerCycleDisposition.COMPLETED, result.Disposition);
        Assert.Equal(1, fixture.Host.CleanupCalls);
        Assert.Equal(1, fixture.Remote.AcknowledgementCalls);
        Assert.Equal(0, fixture.Host.QuarantineCalls);
        Assert.Equal(
            AttemptState.COMPLETED,
            fixture.Snapshots.Load(fixture.Remote.AttemptHandle).Snapshot.State);
    }

    [Fact]
    public async Task LongAttemptAllowsHeartbeatAndDrainButOnlyOneClaimFlight()
    {
        RuntimeFixture fixture = CreateFixture();
        fixture.Host.BlockExecutionUntilReleased = true;
        await fixture.Runtime.RegisterAsync(
            CapabilityReport(),
            CancellationToken.None);
        await fixture.Runtime.RecoverAsync(CancellationToken.None);

        Task<WorkerCycleResult> first = fixture.Runtime.TryRunOneAsync(
            ClaimCapacity(),
            CancellationToken.None);
        await fixture.Host.ExecutionStarted.Task.WaitAsync(
            TimeSpan.FromSeconds(2));
        Task<WorkerCycleResult> second = fixture.Runtime.TryRunOneAsync(
            ClaimCapacity(),
            CancellationToken.None);

        await fixture.Runtime.HeartbeatAsync(
            CapabilityReport().Resources,
            CancellationToken.None).WaitAsync(TimeSpan.FromSeconds(2));
        await fixture.Runtime.DrainAsync(
            WorkerDrainReason.OPERATOR_REQUEST,
            CancellationToken.None).WaitAsync(TimeSpan.FromSeconds(2));

        Assert.Equal(1, fixture.Remote.ClaimCalls);
        Assert.False(second.IsCompleted);
        fixture.Host.ReleaseExecution();
        Assert.Equal(
            WorkerCycleDisposition.COMPLETED,
            (await first).Disposition);
        await Assert.ThrowsAsync<InvalidOperationException>(() => second);
        Assert.Equal(1, fixture.Remote.ClaimCalls);
        Assert.Equal(1, fixture.Remote.HeartbeatCalls);
        Assert.Equal(1, fixture.Remote.DrainCalls);
    }

    [Fact]
    public async Task ClaimIsRejectedUntilStartupRecoveryCompletes()
    {
        RuntimeFixture fixture = CreateFixture();
        await fixture.Runtime.RegisterAsync(
            CapabilityReport(),
            CancellationToken.None);

        await Assert.ThrowsAsync<InvalidOperationException>(() =>
            fixture.Runtime.TryRunOneAsync(
                ClaimCapacity(),
                CancellationToken.None));

        Assert.Equal(0, fixture.Remote.ClaimCalls);
    }

    [Fact]
    public async Task RecoveryUnionsInventoryAndUsesServerAuthorizedTerminalCleanup()
    {
        RuntimeFixture fixture = CreateFixture();
        var binding = new AttemptBinding(
            fixture.Remote.NodeId,
            fixture.Remote.AttemptHandle,
            1,
            Digest('d'));
        AttemptSnapshot failed = AttemptStateMachine.Advance(
            AttemptStateMachine.Claim(AttemptSnapshot.Unclaimed, binding),
            AttemptState.FAILED,
            binding);
        fixture.Snapshots.Initialize(failed);
        string jobHandle = Handle("bimjob_", 'c');
        string orphan = Handle("bimattempt_", 'f');
        fixture.Host.Observations =
        [
            new WorkerWorkspaceObservation(
                fixture.Remote.AttemptHandle,
                jobHandle,
                WorkerWorkspaceLocation.QUARANTINED,
                Digest('1'),
                DateTimeOffset.Parse("2026-08-08T08:00:00Z")),
            new WorkerWorkspaceObservation(
                orphan,
                Handle("bimjob_", 'e'),
                WorkerWorkspaceLocation.ACTIVE,
                Digest('2'),
                DateTimeOffset.Parse("2026-08-08T08:00:00Z")),
        ];
        fixture.Remote.RecoveryFactory = request =>
        {
            Wire.RecoveryCandidate candidate = Assert.Single(request.Candidates);
            var authorization = new Wire.RecoveryCleanupAuthorization(
                candidate.Binding,
                Handle("bimattemptcleanupauth_", '3'),
                Handle("bimattemptcleanup_", '4'),
                Wire.ServerAttemptStatus.FINAL_FAILED,
                null,
                null,
                null,
                DateTimeOffset.Parse("2026-08-08T08:00:00Z"),
                DateTimeOffset.Parse("2026-08-08T08:10:00Z"));
            return new Wire.AttemptRecoveryResponse(
                request.Metadata,
                fixture.Remote.NodeId,
                [new Wire.RecoveryDecision(
                    candidate.Binding.AttemptHandle,
                    Wire.RecoveryAction.STOP_AND_QUARANTINE,
                    null,
                    null,
                    authorization)],
                DateTimeOffset.Parse("2026-08-08T08:00:00Z"));
        };
        await fixture.Runtime.RegisterAsync(
            CapabilityReport(),
            CancellationToken.None);

        IReadOnlyList<WorkerRecoveryResult> results =
            await fixture.Runtime.RecoverAsync(CancellationToken.None);

        Assert.Contains(results, result =>
            result.AttemptHandle == fixture.Remote.AttemptHandle
            && result.Action == WorkerRecoveryAction.CLEANED);
        Assert.Contains(results, result =>
            result.AttemptHandle == orphan
            && result.Action == WorkerRecoveryAction.QUARANTINED);
        Assert.Equal(1, fixture.Host.CleanupCalls);
        Assert.Equal(1, fixture.Remote.TerminalCleanupAcknowledgementCalls);
        Assert.Equal(1, fixture.Host.CleanupAcknowledgementCalls);
        Assert.Equal(1, fixture.Host.FinalizeCalls);
        Assert.Equal(
            AttemptState.COMPLETED,
            fixture.Snapshots.Load(fixture.Remote.AttemptHandle).Snapshot.State);
        Assert.Equal(jobHandle, fixture.Host.LastCleanup!.JobHandle);
        Assert.Equal(
            WorkerCleanupAuthorizationKind.TERMINAL_ATTEMPT,
            fixture.Host.LastCleanup.AuthorizationKind);
        Assert.Equal(1, fixture.Host.QuarantineCalls);
    }

    [Fact]
    public async Task RecoveryReconcilesAnActiveLocalSnapshotToTheExactServerTerminalState()
    {
        RuntimeFixture fixture = CreateFixture();
        var binding = new AttemptBinding(
            fixture.Remote.NodeId,
            fixture.Remote.AttemptHandle,
            1,
            Digest('d'));
        fixture.Snapshots.Initialize(
            AttemptStateMachine.Claim(AttemptSnapshot.Unclaimed, binding));
        string jobHandle = Handle("bimjob_", 'c');
        fixture.Host.Observations =
        [
            new WorkerWorkspaceObservation(
                fixture.Remote.AttemptHandle,
                jobHandle,
                WorkerWorkspaceLocation.QUARANTINED,
                Digest('1'),
                DateTimeOffset.Parse("2026-08-08T08:00:00Z")),
        ];
        fixture.Remote.RecoveryFactory = request =>
        {
            Wire.RecoveryCandidate candidate = Assert.Single(request.Candidates);
            return new Wire.AttemptRecoveryResponse(
                request.Metadata,
                fixture.Remote.NodeId,
                [new Wire.RecoveryDecision(
                    candidate.Binding.AttemptHandle,
                    Wire.RecoveryAction.STOP_AND_QUARANTINE,
                    null,
                    null,
                    new Wire.RecoveryCleanupAuthorization(
                        candidate.Binding,
                        Handle("bimattemptcleanupauth_", '3'),
                        Handle("bimattemptcleanup_", '4'),
                        Wire.ServerAttemptStatus.RETRYABLE_FAILED,
                        null,
                        null,
                        null,
                        DateTimeOffset.Parse("2026-08-08T07:50:00Z"),
                        DateTimeOffset.Parse("2026-08-08T08:10:00Z")))],
                DateTimeOffset.Parse("2026-08-08T08:00:00Z"));
        };
        await fixture.Runtime.RegisterAsync(
            CapabilityReport(),
            CancellationToken.None);

        IReadOnlyList<WorkerRecoveryResult> results =
            await fixture.Runtime.RecoverAsync(CancellationToken.None);

        Assert.Contains(results, result =>
            result.AttemptHandle == fixture.Remote.AttemptHandle
            && result.Action == WorkerRecoveryAction.CLEANED);
        Assert.Equal(
            AttemptState.COMPLETED,
            fixture.Snapshots.Load(fixture.Remote.AttemptHandle).Snapshot.State);
        Assert.Equal(1, fixture.Remote.TerminalCleanupAcknowledgementCalls);
        Assert.Equal(1, fixture.Host.FinalizeCalls);
    }

    [Fact]
    public async Task RecoveryQuarantineWithoutCleanupAuthorizationRetiresStaleHeartbeat()
    {
        RuntimeFixture fixture = CreateFixture();
        var binding = new AttemptBinding(
            fixture.Remote.NodeId,
            fixture.Remote.AttemptHandle,
            1,
            Digest('d'));
        fixture.Snapshots.Initialize(
            AttemptStateMachine.Claim(AttemptSnapshot.Unclaimed, binding));
        fixture.Host.Observations =
        [
            new WorkerWorkspaceObservation(
                fixture.Remote.AttemptHandle,
                Handle("bimjob_", 'c'),
                WorkerWorkspaceLocation.ACTIVE,
                Digest('1'),
                DateTimeOffset.Parse("2026-08-08T08:00:00Z")),
        ];
        fixture.Remote.RecoveryFactory = request =>
        {
            Wire.RecoveryCandidate candidate = Assert.Single(request.Candidates);
            return new Wire.AttemptRecoveryResponse(
                request.Metadata,
                fixture.Remote.NodeId,
                [new Wire.RecoveryDecision(
                    candidate.Binding.AttemptHandle,
                    Wire.RecoveryAction.STOP_AND_QUARANTINE,
                    null,
                    null,
                    null)],
                DateTimeOffset.Parse("2026-08-08T08:00:00Z"));
        };
        await fixture.Runtime.RegisterAsync(
            CapabilityReport(),
            CancellationToken.None);

        IReadOnlyList<WorkerRecoveryResult> results =
            await fixture.Runtime.RecoverAsync(CancellationToken.None);
        await fixture.Runtime.HeartbeatAsync(
            CapabilityReport().Resources,
            CancellationToken.None);

        Assert.Contains(results, result =>
            result.AttemptHandle == fixture.Remote.AttemptHandle
            && result.Action == WorkerRecoveryAction.QUARANTINED);
        Assert.Equal(
            AttemptState.FAILED,
            fixture.Snapshots.Load(fixture.Remote.AttemptHandle).Snapshot.State);
        Assert.Empty(fixture.Remote.LastHeartbeat!.Attempts);
        Assert.Equal(0, fixture.Remote.TerminalCleanupAcknowledgementCalls);
    }

    [Fact]
    public async Task RecoveryReconcilesAwaitingPublicationUploadBeforePollingReady()
    {
        RuntimeFixture fixture = CreateFixture();
        var binding = new AttemptBinding(
            fixture.Remote.NodeId,
            fixture.Remote.AttemptHandle,
            1,
            Digest('d'));
        AttemptSnapshot snapshot = AttemptStateMachine.Claim(
            AttemptSnapshot.Unclaimed,
            binding);
        foreach (AttemptState state in new[]
                 {
                     AttemptState.DOWNLOADING,
                     AttemptState.CONVERTING,
                     AttemptState.UPLOADING,
                     AttemptState.AWAITING_PUBLICATION,
                 })
        {
            snapshot = AttemptStateMachine.Advance(snapshot, state, binding);
        }
        fixture.Snapshots.Initialize(snapshot);
        fixture.Host.Observations =
        [
            new WorkerWorkspaceObservation(
                fixture.Remote.AttemptHandle,
                Handle("bimjob_", 'c'),
                WorkerWorkspaceLocation.ACTIVE,
                Digest('1'),
                DateTimeOffset.Parse("2026-08-08T08:00:00Z")),
        ];
        fixture.Remote.RecoveryFactory = request =>
        {
            Wire.RecoveryCandidate candidate = Assert.Single(request.Candidates);
            return new Wire.AttemptRecoveryResponse(
                request.Metadata,
                fixture.Remote.NodeId,
                [new Wire.RecoveryDecision(
                    candidate.Binding.AttemptHandle,
                    Wire.RecoveryAction.RESUME,
                    fixture.Remote.CreateClaimedAttempt(),
                    fixture.Remote.CreateExecution(),
                    null)],
                DateTimeOffset.Parse("2026-08-08T08:00:00Z"));
        };
        await fixture.Runtime.RegisterAsync(
            CapabilityReport(),
            CancellationToken.None);

        IReadOnlyList<WorkerRecoveryResult> recovered =
            await fixture.Runtime.RecoverAsync(CancellationToken.None);

        Assert.Contains(recovered, result =>
            result.AttemptHandle == fixture.Remote.AttemptHandle
            && result.Action == WorkerRecoveryAction.RESUMED);
        Assert.Equal(1, fixture.Host.PrepareCalls);
        Assert.Equal(1, fixture.Host.ExecuteCalls);
        Assert.Equal(1, fixture.Remote.UploadCalls);
        Assert.Equal(
            AttemptState.COMPLETED,
            fixture.Snapshots.Load(fixture.Remote.AttemptHandle).Snapshot.State);
    }

    [Fact]
    public async Task HostReceiptAcknowledgementFailureRemainsRecoverableAfterRestart()
    {
        RuntimeFixture fixture = CreateFixture();
        fixture.Host.FailCleanupAcknowledgementOnce = true;
        await fixture.Runtime.RegisterAsync(
            CapabilityReport(),
            CancellationToken.None);
        await fixture.Runtime.RecoverAsync(CancellationToken.None);

        InvalidOperationException failure =
            await Assert.ThrowsAsync<InvalidOperationException>(() =>
            fixture.Runtime.TryRunOneAsync(
                ClaimCapacity(),
                CancellationToken.None));
        Assert.Equal(
            "PUBLICATION_HOST_ACK_CONFIRM_FAILED",
            failure.Data["BimWorkerSafeFailureCode"]);
        Assert.Equal(
            AttemptState.AWAITING_CLEANUP_ACK,
            fixture.Snapshots.Load(fixture.Remote.AttemptHandle).Snapshot.State);
        string firstRequestId = Assert.Single(fixture.Remote.CleanupRequestIds);
        string firstAcknowledgementDigest = fixture.Host
            .LastCleanupAcknowledgement!.DataHubAcknowledgementDigest;
        await fixture.Runtime.DisposeAsync();

        string jobHandle = Handle("bimjob_", 'c');
        fixture.Host.Observations =
        [
            new WorkerWorkspaceObservation(
                fixture.Remote.AttemptHandle,
                jobHandle,
                WorkerWorkspaceLocation.QUARANTINED,
                Digest('7'),
                DateTimeOffset.Parse("2026-08-08T08:00:03Z")),
        ];
        fixture.Remote.RecoveryFactory = request =>
        {
            Wire.RecoveryCandidate candidate = Assert.Single(request.Candidates);
            var authorization = new Wire.RecoveryCleanupAuthorization(
                candidate.Binding,
                Handle("bimcleanupauth_", '4'),
                fixture.Remote.CleanupCredential,
                Wire.ServerAttemptStatus.SUCCEEDED,
                Handle("bimpublication_", '2'),
                Handle("bimbatch_", '1'),
                Digest('3'),
                DateTimeOffset.Parse("2026-08-08T08:00:00Z"),
                DateTimeOffset.Parse("2026-08-08T08:10:00Z"));
            return new Wire.AttemptRecoveryResponse(
                request.Metadata,
                fixture.Remote.NodeId,
                [new Wire.RecoveryDecision(
                    candidate.Binding.AttemptHandle,
                    Wire.RecoveryAction.REQUEST_CLEANUP_AUTHORIZATION,
                    null,
                    null,
                    authorization)],
                DateTimeOffset.Parse("2026-08-08T08:00:03Z"));
        };
        var durable = new DurableWorkerState(
            new MemoryClaimJournal(),
            fixture.Snapshots,
            fixture.Remote,
            new FixedClock(fixture.Time.GetUtcNow()));
        await using BimWorkerNodeRuntime restarted =
            BimWorkerNodeRuntime.CreateForTesting(
                fixture.Options,
                fixture.Host,
                fixture.Remote,
                fixture.Snapshots,
                durable,
                fixture.Time);
        await restarted.RegisterAsync(
            CapabilityReport(),
            CancellationToken.None);

        IReadOnlyList<WorkerRecoveryResult> recovered =
            await restarted.RecoverAsync(CancellationToken.None);

        Assert.Contains(recovered, result =>
            result.AttemptHandle == fixture.Remote.AttemptHandle
            && result.Action == WorkerRecoveryAction.CLEANED);
        Assert.Equal(
            AttemptState.COMPLETED,
            fixture.Snapshots.Load(fixture.Remote.AttemptHandle).Snapshot.State);
        Assert.Equal(1, fixture.Host.CleanupCalls);
        Assert.Equal(2, fixture.Remote.AcknowledgementCalls);
        Assert.Equal(2, fixture.Host.CleanupAcknowledgementCalls);
        Assert.Equal(1, fixture.Host.FinalizeCalls);
        Assert.Equal(
            [firstRequestId, firstRequestId],
            fixture.Remote.CleanupRequestIds);
        Assert.Equal(
            firstAcknowledgementDigest,
            fixture.Host.LastCleanupAcknowledgement!
                .DataHubAcknowledgementDigest);
    }

    [Fact]
    public async Task RecoveryRenewsAuthorizationAfterLocalCleanupBeforeAcknowledgement()
    {
        RuntimeFixture fixture = CreateFixture();
        fixture.Host.FailCleanupAcknowledgementOnce = true;
        await fixture.Runtime.RegisterAsync(
            CapabilityReport(),
            CancellationToken.None);
        await fixture.Runtime.RecoverAsync(CancellationToken.None);

        await Assert.ThrowsAsync<InvalidOperationException>(() =>
            fixture.Runtime.TryRunOneAsync(
                ClaimCapacity(),
                CancellationToken.None));
        VersionedAttemptSnapshot awaiting = fixture.Snapshots.Load(
            fixture.Remote.AttemptHandle);
        Assert.Equal(AttemptState.AWAITING_CLEANUP_ACK, awaiting.Snapshot.State);
        string firstRequestId = Assert.Single(fixture.Remote.CleanupRequestIds);
        await fixture.Runtime.DisposeAsync();

        fixture.Host.Observations =
        [
            new WorkerWorkspaceObservation(
                fixture.Remote.AttemptHandle,
                Handle("bimjob_", 'c'),
                WorkerWorkspaceLocation.QUARANTINED,
                Digest('7'),
                DateTimeOffset.Parse("2026-08-08T08:00:03Z")),
        ];
        fixture.Remote.RecoveryFactory = request =>
        {
            Wire.RecoveryCandidate candidate = Assert.Single(request.Candidates);
            return new Wire.AttemptRecoveryResponse(
                request.Metadata,
                fixture.Remote.NodeId,
                [new Wire.RecoveryDecision(
                    candidate.Binding.AttemptHandle,
                    Wire.RecoveryAction.REQUEST_CLEANUP_AUTHORIZATION,
                    null,
                    null,
                    new Wire.RecoveryCleanupAuthorization(
                        candidate.Binding,
                        Handle("bimcleanupauth_", '5'),
                        Handle("bimcleanup_", '5'),
                        Wire.ServerAttemptStatus.SUCCEEDED,
                        Handle("bimpublication_", '2'),
                        Handle("bimbatch_", '1'),
                        Digest('3'),
                        DateTimeOffset.Parse("2026-08-08T08:00:00Z"),
                        DateTimeOffset.Parse("2026-08-08T08:20:00Z")))],
                DateTimeOffset.Parse("2026-08-08T08:00:03Z"));
        };
        fixture.Remote.FailAcknowledgementCodeOnce =
            "CLEANUP_AUTHORIZATION_EXPIRED";
        var durable = new DurableWorkerState(
            new MemoryClaimJournal(),
            fixture.Snapshots,
            fixture.Remote,
            new FixedClock(fixture.Time.GetUtcNow()));
        await using BimWorkerNodeRuntime restarted =
            BimWorkerNodeRuntime.CreateForTesting(
                fixture.Options,
                fixture.Host,
                fixture.Remote,
                fixture.Snapshots,
                durable,
                fixture.Time);
        await restarted.RegisterAsync(
            CapabilityReport(),
            CancellationToken.None);

        IReadOnlyList<WorkerRecoveryResult> recovered =
            await restarted.RecoverAsync(CancellationToken.None);

        Assert.Contains(recovered, result =>
            result.AttemptHandle == fixture.Remote.AttemptHandle
            && result.Action == WorkerRecoveryAction.CLEANED);
        VersionedAttemptSnapshot completed = fixture.Snapshots.Load(
            fixture.Remote.AttemptHandle);
        Assert.Equal(AttemptState.COMPLETED, completed.Snapshot.State);
        Assert.Equal(
            Handle("bimcleanupauth_", '5'),
            completed.Snapshot.CleanupAuthorization!.AuthorizationId);
        Assert.Equal(1, fixture.Host.CleanupCalls);
        Assert.Equal(3, fixture.Remote.AcknowledgementCalls);
        Assert.Equal(2, fixture.Host.CleanupAcknowledgementCalls);
        Assert.Equal(3, fixture.Remote.CleanupRequestIds.Count);
        Assert.Equal(firstRequestId, fixture.Remote.CleanupRequestIds[1]);
        Assert.NotEqual(firstRequestId, fixture.Remote.CleanupRequestIds[2]);
    }

    [Fact]
    public async Task RecoveryReplaysPersistedPlatformCleanupAcknowledgementBeforeServerRecovery()
    {
        RuntimeFixture fixture = CreateFixture();
        var binding = new AttemptBinding(
            fixture.Remote.NodeId,
            fixture.Remote.AttemptHandle,
            1,
            Digest('d'));
        AttemptSnapshot snapshot = AttemptStateMachine.Claim(
            AttemptSnapshot.Unclaimed,
            binding);
        foreach (AttemptState state in new[]
                 {
                     AttemptState.DOWNLOADING,
                     AttemptState.CONVERTING,
                     AttemptState.UPLOADING,
                     AttemptState.AWAITING_PUBLICATION,
                 })
        {
            snapshot = AttemptStateMachine.Advance(snapshot, state, binding);
        }
        DateTimeOffset issuedAt = DateTimeOffset.Parse("2026-08-08T08:00:00Z");
        var publication = new PublicationReceipt(
            binding,
            Handle("bimpublication_", '2'),
            Handle("bimbatch_", '1'),
            Digest('3'),
            issuedAt);
        snapshot = AttemptStateMachine.ConfirmServerPublicationReady(
            snapshot,
            binding,
            publication);
        var authorization = new CleanupAuthorization(
            Handle("bimcleanupauth_", '4'),
            fixture.Remote.CleanupCredential,
            binding,
            publication.PublicationId,
            publication.BatchHandle,
            publication.ArtifactSetDigest,
            issuedAt,
            issuedAt.AddMinutes(10));
        snapshot = AttemptStateMachine.ConfirmServerCleanupAuthorized(
            snapshot,
            binding,
            authorization,
            issuedAt.AddSeconds(1));
        snapshot = AttemptStateMachine.BeginLocalCleanup(
            snapshot,
            binding,
            issuedAt.AddSeconds(1));
        snapshot = AttemptStateMachine.RecordLocalCleanupResult(
            snapshot,
            binding,
            new LocalCleanupResult(
                authorization.AuthorizationId,
                binding,
                publication.PublicationId,
                publication.BatchHandle,
                publication.ArtifactSetDigest,
                LocalCleanupOutcome.DELETED,
                issuedAt.AddSeconds(2),
                Digest('7')));
        string requestId = Handle("bimrequest_", 'a');
        snapshot = AttemptStateMachine.RegisterCleanupAcknowledgementRequest(
            snapshot,
            binding,
            requestId);
        fixture.Snapshots.Initialize(snapshot);
        fixture.Host.Observations =
        [
            new WorkerWorkspaceObservation(
                fixture.Remote.AttemptHandle,
                Handle("bimjob_", 'c'),
                WorkerWorkspaceLocation.QUARANTINED,
                Digest('7'),
                issuedAt.AddSeconds(3)),
        ];
        await using BimWorkerNodeRuntime restarted =
            BimWorkerNodeRuntime.CreateForTesting(
                fixture.Options,
                fixture.Host,
                fixture.Remote,
                fixture.Snapshots,
                new DurableWorkerState(
                    new MemoryClaimJournal(),
                    fixture.Snapshots,
                    fixture.Remote,
                    new FixedClock(fixture.Time.GetUtcNow())),
                fixture.Time);
        await restarted.RegisterAsync(CapabilityReport(), CancellationToken.None);

        IReadOnlyList<WorkerRecoveryResult> recovered =
            await restarted.RecoverAsync(CancellationToken.None);

        Assert.Contains(recovered, result =>
            result.AttemptHandle == fixture.Remote.AttemptHandle
            && result.Action == WorkerRecoveryAction.CLEANED);
        Assert.Equal(
            AttemptState.COMPLETED,
            fixture.Snapshots.Load(fixture.Remote.AttemptHandle).Snapshot.State);
        Assert.Equal(1, fixture.Remote.AcknowledgementCalls);
        Assert.Equal([requestId], fixture.Remote.CleanupRequestIds);
        Assert.Equal(1, fixture.Host.CleanupAcknowledgementCalls);
        Assert.Equal(1, fixture.Host.FinalizeCalls);
    }

    [Fact]
    public async Task RecoveryReconcilesChangedReadyIdentityForTheSameArtifactSet()
    {
        RuntimeFixture fixture = CreateFixture();
        var binding = new AttemptBinding(
            fixture.Remote.NodeId,
            fixture.Remote.AttemptHandle,
            1,
            Digest('d'));
        AttemptSnapshot snapshot = AttemptStateMachine.Claim(
            AttemptSnapshot.Unclaimed,
            binding);
        foreach (AttemptState state in new[]
                 {
                     AttemptState.DOWNLOADING,
                     AttemptState.CONVERTING,
                     AttemptState.UPLOADING,
                     AttemptState.AWAITING_PUBLICATION,
                 })
        {
            snapshot = AttemptStateMachine.Advance(snapshot, state, binding);
        }
        snapshot = AttemptStateMachine.ConfirmServerPublicationReady(
            snapshot,
            binding,
            new PublicationReceipt(
                binding,
                Handle("bimpublication_", '2'),
                Handle("bimbatch_", '1'),
                Digest('3'),
                DateTimeOffset.Parse("2026-08-08T08:00:00Z")));
        fixture.Snapshots.Initialize(snapshot);

        string jobHandle = Handle("bimjob_", 'c');
        fixture.Host.Observations =
        [
            new WorkerWorkspaceObservation(
                fixture.Remote.AttemptHandle,
                jobHandle,
                WorkerWorkspaceLocation.QUARANTINED,
                Digest('7'),
                DateTimeOffset.Parse("2026-08-08T08:00:03Z")),
        ];
        fixture.Remote.RecoveryFactory = request =>
        {
            Wire.RecoveryCandidate candidate = Assert.Single(request.Candidates);
            return new Wire.AttemptRecoveryResponse(
                request.Metadata,
                fixture.Remote.NodeId,
                [new Wire.RecoveryDecision(
                    candidate.Binding.AttemptHandle,
                    Wire.RecoveryAction.REQUEST_CLEANUP_AUTHORIZATION,
                    null,
                    null,
                    new Wire.RecoveryCleanupAuthorization(
                        candidate.Binding,
                        Handle("bimcleanupauth_", '4'),
                        fixture.Remote.CleanupCredential,
                        Wire.ServerAttemptStatus.SUCCEEDED,
                        Handle("bimpublication_", '9'),
                        Handle("bimbatch_", '9'),
                        Digest('3'),
                        DateTimeOffset.Parse("2026-08-08T08:00:00Z"),
                        DateTimeOffset.Parse("2026-08-08T08:10:00Z")))],
                DateTimeOffset.Parse("2026-08-08T08:00:03Z"));
        };
        var durable = new DurableWorkerState(
            new MemoryClaimJournal(),
            fixture.Snapshots,
            fixture.Remote,
            new FixedClock(fixture.Time.GetUtcNow()));
        await using BimWorkerNodeRuntime restarted =
            BimWorkerNodeRuntime.CreateForTesting(
                fixture.Options,
                fixture.Host,
                fixture.Remote,
                fixture.Snapshots,
                durable,
                fixture.Time);
        await restarted.RegisterAsync(
            CapabilityReport(),
            CancellationToken.None);

        IReadOnlyList<WorkerRecoveryResult> recovered =
            await restarted.RecoverAsync(CancellationToken.None);

        Assert.Contains(recovered, result =>
            result.AttemptHandle == fixture.Remote.AttemptHandle
            && result.Action == WorkerRecoveryAction.CLEANED);
        VersionedAttemptSnapshot completed = fixture.Snapshots.Load(
            fixture.Remote.AttemptHandle);
        Assert.Equal(AttemptState.COMPLETED, completed.Snapshot.State);
        Assert.Equal(
            Handle("bimpublication_", '9'),
            completed.Snapshot.Publication!.PublicationId);
        Assert.Equal(
            Handle("bimbatch_", '9'),
            completed.Snapshot.Publication.BatchHandle);
    }

    [Fact]
    public async Task RecoveryRotatesExpiredCleanupAuthorizationBeforeLocalDeletion()
    {
        RuntimeFixture fixture = CreateFixture();
        var binding = new AttemptBinding(
            fixture.Remote.NodeId,
            fixture.Remote.AttemptHandle,
            1,
            Digest('d'));
        AttemptSnapshot snapshot = AttemptStateMachine.Claim(
            AttemptSnapshot.Unclaimed,
            binding);
        foreach (AttemptState state in new[]
                 {
                     AttemptState.DOWNLOADING,
                     AttemptState.CONVERTING,
                     AttemptState.UPLOADING,
                     AttemptState.AWAITING_PUBLICATION,
                 })
        {
            snapshot = AttemptStateMachine.Advance(snapshot, state, binding);
        }
        snapshot = AttemptStateMachine.ConfirmServerPublicationReady(
            snapshot,
            binding,
            new PublicationReceipt(
                binding,
                Handle("bimpublication_", '2'),
                Handle("bimbatch_", '1'),
                Digest('3'),
                DateTimeOffset.Parse("2026-08-08T07:45:00Z")));
        snapshot = AttemptStateMachine.ConfirmServerCleanupAuthorized(
            snapshot,
            binding,
            new CleanupAuthorization(
                Handle("bimcleanupauth_", '1'),
                Handle("bimcleanup_", '1'),
                binding,
                Handle("bimpublication_", '2'),
                Handle("bimbatch_", '1'),
                Digest('3'),
                DateTimeOffset.Parse("2026-08-08T07:50:00Z"),
                DateTimeOffset.Parse("2026-08-08T07:59:59Z")),
            DateTimeOffset.Parse("2026-08-08T07:55:00Z"));
        snapshot = AttemptStateMachine.BeginLocalCleanup(
            snapshot,
            binding,
            DateTimeOffset.Parse("2026-08-08T07:55:00Z"));
        fixture.Snapshots.Initialize(snapshot);

        string jobHandle = Handle("bimjob_", 'c');
        fixture.Host.Observations =
        [
            new WorkerWorkspaceObservation(
                fixture.Remote.AttemptHandle,
                jobHandle,
                WorkerWorkspaceLocation.QUARANTINED,
                Digest('7'),
                DateTimeOffset.Parse("2026-08-08T08:00:00Z")),
        ];
        fixture.Remote.RecoveryFactory = request =>
        {
            Wire.RecoveryCandidate candidate = Assert.Single(request.Candidates);
            return new Wire.AttemptRecoveryResponse(
                request.Metadata,
                fixture.Remote.NodeId,
                [new Wire.RecoveryDecision(
                    candidate.Binding.AttemptHandle,
                    Wire.RecoveryAction.REQUEST_CLEANUP_AUTHORIZATION,
                    null,
                    null,
                    new Wire.RecoveryCleanupAuthorization(
                        candidate.Binding,
                        Handle("bimcleanupauth_", '4'),
                        fixture.Remote.CleanupCredential,
                        Wire.ServerAttemptStatus.SUCCEEDED,
                        Handle("bimpublication_", '2'),
                        Handle("bimbatch_", '1'),
                        Digest('3'),
                        DateTimeOffset.Parse("2026-08-08T07:50:00Z"),
                        DateTimeOffset.Parse("2026-08-08T08:10:00Z")))],
                DateTimeOffset.Parse("2026-08-08T08:00:00Z"));
        };
        var durable = new DurableWorkerState(
            new MemoryClaimJournal(),
            fixture.Snapshots,
            fixture.Remote,
            new FixedClock(fixture.Time.GetUtcNow()));
        await using BimWorkerNodeRuntime restarted =
            BimWorkerNodeRuntime.CreateForTesting(
                fixture.Options,
                fixture.Host,
                fixture.Remote,
                fixture.Snapshots,
                durable,
                fixture.Time);
        await restarted.RegisterAsync(
            CapabilityReport(),
            CancellationToken.None);

        IReadOnlyList<WorkerRecoveryResult> recovered =
            await restarted.RecoverAsync(CancellationToken.None);

        Assert.Contains(recovered, result =>
            result.AttemptHandle == fixture.Remote.AttemptHandle
            && result.Action == WorkerRecoveryAction.CLEANED);
        VersionedAttemptSnapshot completed = fixture.Snapshots.Load(
            fixture.Remote.AttemptHandle);
        Assert.Equal(AttemptState.COMPLETED, completed.Snapshot.State);
        Assert.Equal(
            Handle("bimcleanupauth_", '4'),
            completed.Snapshot.CleanupAuthorization!.AuthorizationId);
        Assert.Equal(1, fixture.Host.CleanupCalls);
        Assert.Equal(1, fixture.Remote.AcknowledgementCalls);
    }

    [Fact]
    public async Task RecoveryRestoresPlatformReadyAttemptAfterLocalCredentialRetirement()
    {
        RuntimeFixture fixture = CreateFixture();
        var binding = new AttemptBinding(
            fixture.Remote.NodeId,
            fixture.Remote.AttemptHandle,
            1,
            Digest('d'));
        fixture.Snapshots.Initialize(AttemptStateMachine.Advance(
            AttemptStateMachine.Claim(AttemptSnapshot.Unclaimed, binding),
            AttemptState.FAILED,
            binding));
        fixture.Host.Observations =
        [
            new WorkerWorkspaceObservation(
                fixture.Remote.AttemptHandle,
                Handle("bimjob_", 'c'),
                WorkerWorkspaceLocation.QUARANTINED,
                Digest('7'),
                DateTimeOffset.Parse("2026-08-08T08:00:03Z")),
        ];
        fixture.Remote.RecoveryFactory = request =>
        {
            Wire.RecoveryCandidate candidate = Assert.Single(request.Candidates);
            return new Wire.AttemptRecoveryResponse(
                request.Metadata,
                fixture.Remote.NodeId,
                [new Wire.RecoveryDecision(
                    candidate.Binding.AttemptHandle,
                    Wire.RecoveryAction.REQUEST_CLEANUP_AUTHORIZATION,
                    null,
                    null,
                    new Wire.RecoveryCleanupAuthorization(
                        candidate.Binding,
                        Handle("bimcleanupauth_", '5'),
                        Handle("bimcleanup_", '5'),
                        Wire.ServerAttemptStatus.SUCCEEDED,
                        Handle("bimpublication_", '2'),
                        Handle("bimbatch_", '1'),
                        Digest('3'),
                        DateTimeOffset.Parse("2026-08-08T08:00:00Z"),
                        DateTimeOffset.Parse("2026-08-08T08:20:00Z")))],
                DateTimeOffset.Parse("2026-08-08T08:00:03Z"));
        };
        var durable = new DurableWorkerState(
            new MemoryClaimJournal(),
            fixture.Snapshots,
            fixture.Remote,
            new FixedClock(fixture.Time.GetUtcNow()));
        await using BimWorkerNodeRuntime restarted =
            BimWorkerNodeRuntime.CreateForTesting(
                fixture.Options,
                fixture.Host,
                fixture.Remote,
                fixture.Snapshots,
                durable,
                fixture.Time);
        await restarted.RegisterAsync(
            CapabilityReport(),
            CancellationToken.None);

        IReadOnlyList<WorkerRecoveryResult> recovered =
            await restarted.RecoverAsync(CancellationToken.None);

        Assert.Contains(recovered, result =>
            result.AttemptHandle == fixture.Remote.AttemptHandle
            && result.Action == WorkerRecoveryAction.CLEANED);
        VersionedAttemptSnapshot completed = fixture.Snapshots.Load(
            fixture.Remote.AttemptHandle);
        Assert.Equal(AttemptState.COMPLETED, completed.Snapshot.State);
        Assert.Equal(
            Handle("bimpublication_", '2'),
            completed.Snapshot.Publication!.PublicationId);
        Assert.Equal(
            Handle("bimcleanupauth_", '5'),
            completed.Snapshot.CleanupAuthorization!.AuthorizationId);
        Assert.Equal(1, fixture.Host.CleanupCalls);
        Assert.Equal(1, fixture.Remote.AcknowledgementCalls);
    }

    [Fact]
    public async Task RecoveryRestoresReadyWhenTerminalResponseWasNotPersisted()
    {
        RuntimeFixture fixture = CreateFixture();
        var binding = new AttemptBinding(
            fixture.Remote.NodeId,
            fixture.Remote.AttemptHandle,
            1,
            Digest('d'));
        AttemptSnapshot snapshot = AttemptStateMachine.Claim(
            AttemptSnapshot.Unclaimed,
            binding);
        foreach (AttemptState state in new[]
                 {
                     AttemptState.DOWNLOADING,
                     AttemptState.CONVERTING,
                     AttemptState.UPLOADING,
                     AttemptState.AWAITING_PUBLICATION,
                 })
        {
            snapshot = AttemptStateMachine.Advance(snapshot, state, binding);
        }
        fixture.Snapshots.Initialize(snapshot);
        fixture.Host.Observations =
        [
            new WorkerWorkspaceObservation(
                fixture.Remote.AttemptHandle,
                Handle("bimjob_", 'c'),
                WorkerWorkspaceLocation.QUARANTINED,
                Digest('7'),
                DateTimeOffset.Parse("2026-08-08T08:00:03Z")),
        ];
        fixture.Remote.RecoveryFactory = request =>
        {
            Wire.RecoveryCandidate candidate = Assert.Single(request.Candidates);
            return new Wire.AttemptRecoveryResponse(
                request.Metadata,
                fixture.Remote.NodeId,
                [new Wire.RecoveryDecision(
                    candidate.Binding.AttemptHandle,
                    Wire.RecoveryAction.REQUEST_CLEANUP_AUTHORIZATION,
                    null,
                    null,
                    new Wire.RecoveryCleanupAuthorization(
                        candidate.Binding,
                        Handle("bimcleanupauth_", '5'),
                        Handle("bimcleanup_", '5'),
                        Wire.ServerAttemptStatus.SUCCEEDED,
                        Handle("bimpublication_", '2'),
                        Handle("bimbatch_", '1'),
                        Digest('3'),
                        DateTimeOffset.Parse("2026-08-08T08:00:00Z"),
                        DateTimeOffset.Parse("2026-08-08T08:20:00Z")))],
                DateTimeOffset.Parse("2026-08-08T08:00:03Z"));
        };
        var durable = new DurableWorkerState(
            new MemoryClaimJournal(),
            fixture.Snapshots,
            fixture.Remote,
            new FixedClock(fixture.Time.GetUtcNow()));
        await using BimWorkerNodeRuntime restarted =
            BimWorkerNodeRuntime.CreateForTesting(
                fixture.Options,
                fixture.Host,
                fixture.Remote,
                fixture.Snapshots,
                durable,
                fixture.Time);
        await restarted.RegisterAsync(
            CapabilityReport(),
            CancellationToken.None);

        IReadOnlyList<WorkerRecoveryResult> recovered =
            await restarted.RecoverAsync(CancellationToken.None);

        Assert.Contains(recovered, result =>
            result.AttemptHandle == fixture.Remote.AttemptHandle
            && result.Action == WorkerRecoveryAction.CLEANED);
        VersionedAttemptSnapshot completed = fixture.Snapshots.Load(
            fixture.Remote.AttemptHandle);
        Assert.Equal(AttemptState.COMPLETED, completed.Snapshot.State);
        Assert.Equal(
            Handle("bimpublication_", '2'),
            completed.Snapshot.Publication!.PublicationId);
        Assert.Equal(1, fixture.Host.CleanupCalls);
        Assert.Equal(1, fixture.Remote.AcknowledgementCalls);
    }

    [Fact]
    public async Task RecoveryMarksAChangedReadyIdentityWithASafeStageCode()
    {
        RuntimeFixture fixture = CreateFixture();
        var binding = new AttemptBinding(
            fixture.Remote.NodeId,
            fixture.Remote.AttemptHandle,
            1,
            Digest('d'));
        AttemptSnapshot snapshot = AttemptStateMachine.Claim(
            AttemptSnapshot.Unclaimed,
            binding);
        foreach (AttemptState state in new[]
                 {
                     AttemptState.DOWNLOADING,
                     AttemptState.CONVERTING,
                     AttemptState.UPLOADING,
                     AttemptState.AWAITING_PUBLICATION,
                 })
        {
            snapshot = AttemptStateMachine.Advance(snapshot, state, binding);
        }
        snapshot = AttemptStateMachine.ConfirmServerPublicationReady(
            snapshot,
            binding,
            new PublicationReceipt(
                binding,
                Handle("bimpublication_", '2'),
                Handle("bimbatch_", '1'),
                Digest('3'),
                DateTimeOffset.Parse("2026-08-08T08:00:00Z")));
        fixture.Snapshots.Initialize(snapshot);

        string jobHandle = Handle("bimjob_", 'c');
        fixture.Host.Observations =
        [
            new WorkerWorkspaceObservation(
                fixture.Remote.AttemptHandle,
                jobHandle,
                WorkerWorkspaceLocation.QUARANTINED,
                Digest('7'),
                DateTimeOffset.Parse("2026-08-08T08:00:03Z")),
        ];
        fixture.Remote.RecoveryFactory = request =>
        {
            Wire.RecoveryCandidate candidate = Assert.Single(request.Candidates);
            return new Wire.AttemptRecoveryResponse(
                request.Metadata,
                fixture.Remote.NodeId,
                [new Wire.RecoveryDecision(
                    candidate.Binding.AttemptHandle,
                    Wire.RecoveryAction.REQUEST_CLEANUP_AUTHORIZATION,
                    null,
                    null,
                    new Wire.RecoveryCleanupAuthorization(
                        candidate.Binding,
                        Handle("bimcleanupauth_", '4'),
                        fixture.Remote.CleanupCredential,
                        Wire.ServerAttemptStatus.SUCCEEDED,
                        Handle("bimpublication_", '9'),
                        Handle("bimbatch_", '9'),
                        Digest('9'),
                        DateTimeOffset.Parse("2026-08-08T08:00:00Z"),
                        DateTimeOffset.Parse("2026-08-08T08:10:00Z")))],
                DateTimeOffset.Parse("2026-08-08T08:00:03Z"));
        };
        var durable = new DurableWorkerState(
            new MemoryClaimJournal(),
            fixture.Snapshots,
            fixture.Remote,
            new FixedClock(fixture.Time.GetUtcNow()));
        await using BimWorkerNodeRuntime restarted =
            BimWorkerNodeRuntime.CreateForTesting(
                fixture.Options,
                fixture.Host,
                fixture.Remote,
                fixture.Snapshots,
                durable,
                fixture.Time);
        await restarted.RegisterAsync(CapabilityReport(), CancellationToken.None);

        Exception failure = await Assert.ThrowsAnyAsync<Exception>(() =>
            restarted.RecoverAsync(CancellationToken.None));

        Assert.Equal(
            "RECOVERY_PUBLICATION_IDENTITY_MISMATCH",
            failure.Data["BimWorkerSafeFailureCode"]);
    }

    [Fact]
    public async Task CoreCompletionSurvivesAHostFinalizeCrashAndRecoveryFinishesIt()
    {
        RuntimeFixture fixture = CreateFixture();
        fixture.Host.FailFinalizeOnce = true;
        await fixture.Runtime.RegisterAsync(
            CapabilityReport(),
            CancellationToken.None);
        await fixture.Runtime.RecoverAsync(CancellationToken.None);

        await Assert.ThrowsAsync<InvalidOperationException>(() =>
            fixture.Runtime.TryRunOneAsync(
                ClaimCapacity(),
                CancellationToken.None));

        Assert.Equal(
            AttemptState.COMPLETED,
            fixture.Snapshots.Load(fixture.Remote.AttemptHandle).Snapshot.State);
        Assert.Equal(1, fixture.Host.FinalizeCalls);
        await fixture.Runtime.DisposeAsync();
        fixture.Host.Observations =
        [
            new WorkerWorkspaceObservation(
                fixture.Remote.AttemptHandle,
                Handle("bimjob_", 'c'),
                WorkerWorkspaceLocation.QUARANTINED,
                Digest('7'),
                DateTimeOffset.Parse("2026-08-08T08:00:03Z")),
        ];
        var durable = new DurableWorkerState(
            new MemoryClaimJournal(),
            fixture.Snapshots,
            fixture.Remote,
            new FixedClock(fixture.Time.GetUtcNow()));
        await using BimWorkerNodeRuntime restarted =
            BimWorkerNodeRuntime.CreateForTesting(
                fixture.Options,
                fixture.Host,
                fixture.Remote,
                fixture.Snapshots,
                durable,
                fixture.Time);
        await restarted.RegisterAsync(
            CapabilityReport(),
            CancellationToken.None);

        IReadOnlyList<WorkerRecoveryResult> recovered =
            await restarted.RecoverAsync(CancellationToken.None);

        Assert.Contains(recovered, result =>
            result.AttemptHandle == fixture.Remote.AttemptHandle
            && result.Action == WorkerRecoveryAction.COMPLETED);
        Assert.Equal(2, fixture.Host.FinalizeCalls);
    }

    [Fact]
    public async Task TerminalCleanupReplayKeepsRequestAndAcknowledgementStable()
    {
        RuntimeFixture fixture = CreateFixture();
        var binding = new AttemptBinding(
            fixture.Remote.NodeId,
            fixture.Remote.AttemptHandle,
            1,
            Digest('d'));
        fixture.Snapshots.Initialize(AttemptStateMachine.Advance(
            AttemptStateMachine.Claim(AttemptSnapshot.Unclaimed, binding),
            AttemptState.FAILED,
            binding));
        string jobHandle = Handle("bimjob_", 'c');
        fixture.Host.Observations =
        [
            new WorkerWorkspaceObservation(
                fixture.Remote.AttemptHandle,
                jobHandle,
                WorkerWorkspaceLocation.QUARANTINED,
                Digest('7'),
                DateTimeOffset.Parse("2026-08-08T08:00:03Z")),
        ];
        fixture.Remote.RecoveryFactory = request =>
        {
            Wire.RecoveryCandidate candidate = Assert.Single(request.Candidates);
            return new Wire.AttemptRecoveryResponse(
                request.Metadata,
                fixture.Remote.NodeId,
                [new Wire.RecoveryDecision(
                    candidate.Binding.AttemptHandle,
                    Wire.RecoveryAction.STOP_AND_QUARANTINE,
                    null,
                    null,
                    new Wire.RecoveryCleanupAuthorization(
                        candidate.Binding,
                        Handle("bimattemptcleanupauth_", '3'),
                        Handle("bimattemptcleanup_", '4'),
                        Wire.ServerAttemptStatus.FINAL_FAILED,
                        null,
                        null,
                        null,
                        DateTimeOffset.Parse("2026-08-08T08:00:00Z"),
                        DateTimeOffset.Parse("2026-08-08T08:10:00Z")))],
                DateTimeOffset.Parse("2026-08-08T08:00:03Z"));
        };
        fixture.Host.FailCleanupAcknowledgementOnce = true;
        await fixture.Runtime.RegisterAsync(
            CapabilityReport(),
            CancellationToken.None);

        await Assert.ThrowsAsync<InvalidOperationException>(() =>
            fixture.Runtime.RecoverAsync(CancellationToken.None));

        string firstRequestId = Assert.Single(
            fixture.Remote.TerminalCleanupRequestIds);
        string firstDigest = fixture.Host.LastCleanupAcknowledgement!
            .DataHubAcknowledgementDigest;
        Assert.Equal(
            DateTimeOffset.Parse("2026-08-08T08:00:00Z"),
            fixture.Host.LastCleanup!.AuthorizationIssuedAt);
        Assert.Equal(
            AttemptState.FAILED,
            fixture.Snapshots.Load(fixture.Remote.AttemptHandle).Snapshot.State);
        await fixture.Runtime.DisposeAsync();
        var durable = new DurableWorkerState(
            new MemoryClaimJournal(),
            fixture.Snapshots,
            fixture.Remote,
            new FixedClock(fixture.Time.GetUtcNow()));
        await using BimWorkerNodeRuntime restarted =
            BimWorkerNodeRuntime.CreateForTesting(
                fixture.Options,
                fixture.Host,
                fixture.Remote,
                fixture.Snapshots,
                durable,
                fixture.Time);
        await restarted.RegisterAsync(
            CapabilityReport(),
            CancellationToken.None);

        IReadOnlyList<WorkerRecoveryResult> results =
            await restarted.RecoverAsync(CancellationToken.None);

        Assert.Contains(results, result =>
            result.AttemptHandle == fixture.Remote.AttemptHandle
            && result.Action == WorkerRecoveryAction.CLEANED);
        Assert.Equal(
            [firstRequestId, firstRequestId],
            fixture.Remote.TerminalCleanupRequestIds);
        Assert.Equal(
            firstDigest,
            fixture.Host.LastCleanupAcknowledgement!
                .DataHubAcknowledgementDigest);
        Assert.Equal(
            AttemptState.COMPLETED,
            fixture.Snapshots.Load(fixture.Remote.AttemptHandle).Snapshot.State);
        Assert.Equal(1, fixture.Host.FinalizeCalls);
    }

    private RuntimeFixture CreateFixture()
    {
        Directory.CreateDirectory(root);
        string stateRoot = Path.Combine(root, "state");
        string workspaceRoot = Path.Combine(root, "workspace");
        Directory.CreateDirectory(workspaceRoot);
        Directory.CreateDirectory(Path.Combine(stateRoot, "attempts"));
        var time = new FixedTimeProvider(
            DateTimeOffset.Parse("2026-08-08T08:00:00Z"));
        var snapshots = FileAttemptSnapshotRepository.CreateForTesting(
            Path.Combine(stateRoot, "attempts"),
            new DeterministicProtector(),
            new ZeroRevisionAnchor());
        var remote = new SuccessfulRemote(workspaceRoot, time.GetUtcNow());
        var journal = new MemoryClaimJournal();
        var durable = new DurableWorkerState(
            journal,
            snapshots,
            remote,
            new FixedClock(time.GetUtcNow()));
        var host = new SuccessfulHost();
        var options = new BimWorkerNodeRuntimeOptions(
            stateRoot,
            workspaceRoot,
            "S-1-5-80-123456789",
            remote.NodeId,
            Digest('a'),
            TimeSpan.FromMilliseconds(10));
        BimWorkerNodeRuntime runtime = BimWorkerNodeRuntime.CreateForTesting(
            options,
            host,
            remote,
            snapshots,
            durable,
            time);
        return new RuntimeFixture(
            runtime,
            remote,
            host,
            snapshots,
            options,
            time);
    }

    private static WorkerNodeCapabilityReport CapabilityReport() => new(
        "1.0.0",
        "Windows",
        "Server 2025",
        [WorkerNodeCapability.IFC_OPEN_SOURCE],
        [new WorkerToolDescription(
            WorkerToolKind.WORKER_AGENT,
            "1.0.0",
            Digest('b'))],
        new WorkerResourceCapacity(
            8,
            16,
            32L * 1024 * 1024 * 1024,
            16L * 1024 * 1024 * 1024,
            1024L * 1024 * 1024 * 1024,
            512L * 1024 * 1024 * 1024,
            0,
            1,
            2,
            2),
        DateTimeOffset.Parse("2026-08-08T08:00:00Z"));

    private static WorkerClaimCapacity ClaimCapacity() => new(
        [WorkerNodeCapability.IFC_OPEN_SOURCE],
        AvailableRvtSlots: 0,
        AvailableIfcSlots: 1);

    public void Dispose()
    {
        if (Directory.Exists(root)) Directory.Delete(root, recursive: true);
    }

    private sealed record RuntimeFixture(
        BimWorkerNodeRuntime Runtime,
        SuccessfulRemote Remote,
        SuccessfulHost Host,
        FileAttemptSnapshotRepository Snapshots,
        BimWorkerNodeRuntimeOptions Options,
        FixedTimeProvider Time);

    private sealed class SuccessfulRemote(
        string workspaceRoot,
        DateTimeOffset now) : IWorkerRuntimeRemote
    {
        internal string NodeId { get; } = Handle("bimnode_", '1');

        internal string AttemptHandle { get; } = Handle("bimattempt_", '2');

        internal string CleanupCredential { get; } =
            Handle("bimcleanup_", '3');

        internal int RenewCalls { get; private set; }

        internal int UploadCalls { get; private set; }

        internal int AcknowledgementCalls { get; private set; }

        internal string? FailAcknowledgementCodeOnce { get; set; }

        internal List<string> CleanupRequestIds { get; } = [];

        internal int CancelAcknowledgementCalls { get; private set; }

        internal int ClaimCalls { get; private set; }

        internal int HeartbeatCalls { get; private set; }

        internal Wire.NodeHeartbeatRequest? LastHeartbeat { get; private set; }

        internal int DrainCalls { get; private set; }

        internal ArtifactUploadCommand? LastUpload { get; private set; }

        internal Wire.FinalizeState UploadState { get; set; } =
            Wire.FinalizeState.UPLOAD_COMPLETE;

        internal Wire.LocalAttemptPhase? CancelOnPhase { get; set; }

        internal Wire.LocalAttemptPhase? FailRenewOnPhase { get; set; }

        internal TimeSpan LeaseDuration { get; set; } = TimeSpan.FromMinutes(5);

        internal bool BlockPublicationMonitorRenewal { get; set; }

        internal bool BlockPublicationReadyResponse { get; set; }

        internal TaskCompletionSource PublicationMonitorRenewalStarted
        {
            get;
        } = new(TaskCreationOptions.RunContinuationsAsynchronously);

        internal TaskCompletionSource PublicationReadyResponseStarted
        {
            get;
        } = new(TaskCreationOptions.RunContinuationsAsynchronously);

        private TaskCompletionSource PublicationReadyResponseRelease
        {
            get;
        } = new(TaskCreationOptions.RunContinuationsAsynchronously);

        private TaskCompletionSource PublicationMonitorRenewalRelease
        {
            get;
        } = new(TaskCreationOptions.RunContinuationsAsynchronously);

        private int publicationRenewCalls;

        internal Func<
            Wire.AttemptRecoveryRequest,
            Wire.AttemptRecoveryResponse>? RecoveryFactory
        {
            get;
            set;
        }

        internal int TerminalCleanupAcknowledgementCalls { get; private set; }

        internal int FinalReportCalls { get; private set; }

        internal Wire.AttemptFinalReport? LastFinalReport { get; private set; }

        internal int TerminalCleanupAuthorizationCalls { get; private set; }

        internal List<string> TerminalCleanupRequestIds { get; } = [];

        public Task<Wire.NodeRegistrationResponse> RegisterAsync(
            Wire.NodeRegistrationRequest request,
            CancellationToken cancellationToken) => Task.FromResult(new
                Wire.NodeRegistrationResponse(
                    request.Metadata,
                    request.Report.NodeId,
                    Wire.RegistrationDecision.ACCEPTED,
                    now.AddSeconds(30),
                    now));

        public Task<Wire.NodeHeartbeatResponse> HeartbeatAsync(
            Wire.NodeHeartbeatRequest request,
            CancellationToken cancellationToken)
        {
            HeartbeatCalls++;
            LastHeartbeat = request;
            return Task.FromResult(new Wire.NodeHeartbeatResponse(
                request.Metadata,
                NodeId,
                Wire.HeartbeatDirective.CONTINUE,
                now.AddSeconds(30),
                now));
        }

        public Task<Wire.NodeDrainResponse> DrainAsync(
            Wire.NodeDrainRequest request,
            CancellationToken cancellationToken)
        {
            DrainCalls++;
            return Task.FromResult(new Wire.NodeDrainResponse(
                request.Metadata,
                NodeId,
                true,
                now));
        }

        public Task<Wire.AttemptClaimResponse> ClaimAsync(
            Wire.AttemptClaimRequest request,
            CancellationToken cancellationToken)
        {
            ClaimCalls++;
            Wire.ClaimedAttempt claimed = CreateClaimedAttempt();
            Wire.AttemptExecutionDescriptor execution = CreateExecution();
            return Task.FromResult(new Wire.AttemptClaimResponse(
                request.Metadata,
                Wire.ClaimDisposition.CLAIMED,
                claimed,
                execution,
                null));
        }

        internal Wire.ClaimedAttempt CreateClaimedAttempt()
        {
            var source = new Wire.SourceDescriptor(
                Handle("bimsource_", '4'),
                Handle("bimproject_", '5'),
                Handle("bimmodel_", '6'),
                Handle("bimfile_", '7'),
                Handle("bimrevision_", '8'),
                Digest('9'),
                Wire.SourceFormat.IFC,
                64,
                Digest('a'),
                "application/ifc");
            return new Wire.ClaimedAttempt(
                Handle("bimcred_", 'b'),
                NodeId,
                Handle("bimjob_", 'c'),
                AttemptHandle,
                Wire.NodeCapability.IFC_OPEN_SOURCE,
                1,
                Digest('d'),
                now,
                now.AddMinutes(5),
                source);
        }

        internal Wire.AttemptExecutionDescriptor CreateExecution()
        {
            var plan = new Wire.ArtifactPackagePlan(
                Wire.BimWorkerProtocolV1.ExactSourcePackageSchemaVersion,
                Enum.GetValues<Wire.BimArtifactPayloadSlot>(),
                Digest('e'));
            return new Wire.AttemptExecutionDescriptor(
                1,
                Wire.BimProfile.BIM_VIEW,
                "IFC_OPEN_SOURCE",
                Digest('f'),
                plan);
        }

        public async Task<Wire.AttemptLeaseRenewResponse> RenewAsync(
            Wire.AttemptLeaseRenewRequest request,
            CancellationToken cancellationToken)
        {
            RenewCalls++;
            if (request.Phase == Wire.LocalAttemptPhase.AWAITING_PUBLICATION)
            {
                publicationRenewCalls++;
                if (BlockPublicationMonitorRenewal && publicationRenewCalls > 1)
                {
                    PublicationMonitorRenewalStarted.TrySetResult();
                    // Deliberately model an HTTP request which reached the server
                    // before cancellation and returns its terminal rejection.
                    await PublicationMonitorRenewalRelease.Task.ConfigureAwait(false);
                    throw new InvalidOperationException(
                        "ATTEMPT_ALREADY_TERMINAL");
                }
            }
            if (request.Phase == FailRenewOnPhase)
            {
                throw new InvalidOperationException("LEASE_RENEW_FAILED");
            }
            if (request.Phase == CancelOnPhase)
            {
                return new Wire.AttemptLeaseRenewResponse(
                    request.Metadata,
                    Wire.LeaseDirective.CANCEL,
                    request.Binding,
                    now.Add(LeaseDuration),
                    Wire.CancellationReason.OPERATOR_CANCELED);
            }
            return new Wire.AttemptLeaseRenewResponse(
                request.Metadata,
                Wire.LeaseDirective.CONTINUE,
                request.Binding,
                now.Add(LeaseDuration),
                null);
        }

        internal void ReleasePublicationMonitorRenewalFailure() =>
            PublicationMonitorRenewalRelease.TrySetResult();

        internal void ReleasePublicationReadyResponse() =>
            PublicationReadyResponseRelease.TrySetResult();

        public Task<Wire.AttemptCancelAcknowledgementResponse>
            AcknowledgeCancelAsync(
                Wire.AttemptCancelAcknowledgement request,
                CancellationToken cancellationToken)
        {
            CancelAcknowledgementCalls++;
            return Task.FromResult(
                new Wire.AttemptCancelAcknowledgementResponse(
                    request.Metadata,
                    request.Binding,
                    Handle("bimcancelack_", '0'),
                    Wire.ServerAttemptStatus.CANCELED,
                    true,
                    now));
        }

        public Task<Wire.AttemptFinalResponse> ReportFinalAsync(
            Wire.AttemptFinalReport request,
            CancellationToken cancellationToken)
        {
            FinalReportCalls++;
            LastFinalReport = request;
            return Task.FromResult(new Wire.AttemptFinalResponse(
                request.Metadata,
                request.Binding.AttemptHandle,
                request.Status,
                true,
                now));
        }

        public Task<Wire.AttemptTerminalCleanupAuthorizationResponse>
            AuthorizeTerminalCleanupAsync(
                Wire.AttemptTerminalCleanupAuthorizationRequest request,
                CancellationToken cancellationToken)
        {
            TerminalCleanupAuthorizationCalls++;
            return Task.FromResult(
                new Wire.AttemptTerminalCleanupAuthorizationResponse(
                    request.Metadata,
                    request.Binding,
                    Handle("bimattemptcleanupauth_", '6'),
                    Handle("bimattemptcleanup_", '7'),
                    Wire.ServerAttemptStatus.RETRYABLE_FAILED,
                    now,
                    now.AddMinutes(10)));
        }

        public Task<Wire.AttemptTerminalCleanupAcknowledgementResponse>
            AcknowledgeTerminalCleanupAsync(
                Wire.AttemptTerminalCleanupAcknowledgement request,
                CancellationToken cancellationToken)
        {
            TerminalCleanupAcknowledgementCalls++;
            TerminalCleanupRequestIds.Add(request.Metadata.RequestId);
            return Task.FromResult(
                new Wire.AttemptTerminalCleanupAcknowledgementResponse(
                        request.Metadata,
                        request.Binding,
                        request.AuthorizationHandle,
                        Handle("bimattemptcleanupack_", '8'),
                        request.Result,
                        true,
                        now.AddSeconds(
                            10 + TerminalCleanupAcknowledgementCalls)));
        }

        public Task<Wire.AttemptRecoveryResponse> RecoverAsync(
            Wire.AttemptRecoveryRequest request,
            CancellationToken cancellationToken) => Task.FromResult(
                RecoveryFactory?.Invoke(request)
                ?? throw new NotSupportedException());

        public Task<ExactSourceDownloadResult> DownloadExactSourceAsync(
            ExactSourceDownloadCommand command,
            CancellationToken cancellationToken)
        {
            string path = Path.Combine(
                workspaceRoot,
                command.RelativeDestination.Replace('/', Path.DirectorySeparatorChar));
            Directory.CreateDirectory(Path.GetDirectoryName(path)!);
            File.WriteAllText(path, "ISO-10303-21; END-ISO-10303-21;");
            return Task.FromResult(new ExactSourceDownloadResult(
                path,
                command.Source.SizeBytes,
                command.Source.ContentSha256,
                command.Source.Format));
        }

        public Task<ArtifactUploadResult> UploadArtifactPackageAsync(
            ArtifactUploadCommand command,
            CancellationToken cancellationToken)
        {
            UploadCalls++;
            LastUpload = command;
            return Task.FromResult(new ArtifactUploadResult(
                Handle("bimbatch_", '1'),
                command.CommandHandle,
                UploadState,
                command.InventoryDigest,
                false));
        }

        public async Task<Wire.PublicationStatusResponse> GetPublicationStatusAsync(
            WorkerAttemptContext attempt,
            string commandHandle,
            CancellationToken cancellationToken)
        {
            if (BlockPublicationMonitorRenewal)
            {
                await PublicationMonitorRenewalStarted.Task.WaitAsync(
                    cancellationToken).ConfigureAwait(false);
                PublicationReadyResponseStarted.TrySetResult();
            }
            if (BlockPublicationReadyResponse)
            {
                await PublicationReadyResponseRelease.Task.WaitAsync(
                    cancellationToken).ConfigureAwait(false);
            }
            string publication = Handle("bimpublication_", '2');
            string batch = Handle("bimbatch_", '1');
            string digest = Digest('3');
            var authorization = new Wire.CleanupAuthorization(
                Handle("bimcleanupauth_", '4'),
                CleanupCredential,
                attempt.Binding,
                publication,
                batch,
                digest,
                now,
                now.AddMinutes(10));
            return new Wire.PublicationStatusResponse(
                Metadata('5'),
                attempt.Binding,
                Wire.PublicationState.READY_PUBLISHED,
                publication,
                batch,
                digest,
                null,
                authorization,
                now);
        }

        public Task<Wire.CleanupAuthorization> GetCleanupAuthorizationAsync(
            WorkerAttemptContext attempt,
            CancellationToken cancellationToken) => throw new NotSupportedException();

        public Task<Wire.CleanupAcknowledgementResponse>
            AcknowledgeCleanupAsync(
                Wire.CleanupAcknowledgementRequest request,
                CancellationToken cancellationToken)
        {
            AcknowledgementCalls++;
            CleanupRequestIds.Add(request.Metadata.RequestId);
            if (FailAcknowledgementCodeOnce is string failureCode)
            {
                FailAcknowledgementCodeOnce = null;
                throw new BimWorkerTrustedClientException(failureCode);
            }
            return Task.FromResult(new Wire.CleanupAcknowledgementResponse(
                request.Metadata,
                request.AuthorizationHandle,
                Handle("bimcleanupack_", '6'),
                request.Result,
                now.AddSeconds(AcknowledgementCalls)));
        }

        public void Dispose()
        {
        }
    }

    private sealed class SuccessfulHost : IWorkerAttemptHost
    {
        internal int PrepareCalls { get; private set; }

        internal int ExecuteCalls { get; private set; }

        internal int CleanupCalls { get; private set; }

        internal WorkerCleanupRequest? LastCleanup { get; private set; }

        internal WorkerCleanupAcknowledgement? LastCleanupAcknowledgement
        {
            get;
            private set;
        }

        internal int CleanupAcknowledgementCalls { get; private set; }

        internal bool FailCleanupAcknowledgementOnce { get; set; }

        internal int FinalizeCalls { get; private set; }

        internal bool FailFinalizeOnce { get; set; }

        internal WorkerAttemptDescription? LastAttempt { get; private set; }

        internal bool BlockExecutionUntilCanceled { get; set; }

        internal bool BlockExecutionUntilReleased { get; set; }

        internal bool FailExecution { get; set; }

        internal bool RetryableExecutionFailure { get; set; }

        internal TaskCompletionSource ExecutionStarted { get; } = new(
            TaskCreationOptions.RunContinuationsAsynchronously);

        private TaskCompletionSource ExecutionRelease { get; } = new(
            TaskCreationOptions.RunContinuationsAsynchronously);

        internal int QuarantineCalls { get; private set; }

        internal IReadOnlyList<WorkerWorkspaceObservation> Observations
        {
            get;
            set;
        } = [];

        public Task<IReadOnlyList<WorkerWorkspaceObservation>>
            DiscoverWorkspacesAsync(CancellationToken cancellationToken) =>
            Task.FromResult(Observations);

        public Task<WorkerPreparedWorkspace> PrepareWorkspaceAsync(
            WorkerAttemptDescription attempt,
            CancellationToken cancellationToken)
        {
            PrepareCalls++;
            LastAttempt = attempt;
            return Task.FromResult(new WorkerPreparedWorkspace(
                "attempt/source/model.ifc",
                "attempt/artifacts"));
        }

        public async Task<WorkerArtifactPackage> ExecuteAsync(
            WorkerAttemptDescription attempt,
            string exactSourcePath,
            string artifactOutputPath,
            IProgress<WorkerAttemptProgress> progress,
            CancellationToken cancellationToken)
        {
            ExecuteCalls++;
            ExecutionStarted.TrySetResult();
            if (FailExecution)
            {
                throw new InvalidOperationException("HOST_EXECUTION_FAILED");
            }
            if (RetryableExecutionFailure)
            {
                throw new WorkerAttemptExecutionException(
                    WorkerAttemptFailureDisposition.RETRYABLE,
                    "CONVERSION_FAILED",
                    "The IFC converter exited without a reusable artifact package.");
            }
            if (BlockExecutionUntilCanceled)
            {
                await Task.Delay(Timeout.InfiniteTimeSpan, cancellationToken);
            }
            if (BlockExecutionUntilReleased)
            {
                await ExecutionRelease.Task.WaitAsync(cancellationToken);
            }
            progress.Report(new WorkerAttemptProgress(10_000, "complete"));
            Directory.CreateDirectory(artifactOutputPath);
            var members = new List<WorkerArtifactMember>();
            int index = 0;
            foreach (WorkerArtifactSlot slot in Enum.GetValues<WorkerArtifactSlot>())
            {
                byte[] bytes = Encoding.UTF8.GetBytes("artifact-" + slot);
                string relative = index.ToString("00") + ".bin";
                File.WriteAllBytes(
                    Path.Combine(artifactOutputPath, relative),
                    bytes);
                members.Add(new WorkerArtifactMember(
                    slot,
                    relative,
                    bytes.Length,
                    Sha256(bytes),
                    Mime(slot)));
                index++;
            }
            return new WorkerArtifactPackage(
                Digest('3'),
                members);
        }

        internal void ReleaseExecution() => ExecutionRelease.TrySetResult();

        public Task<WorkerCleanupResult> CleanupAsync(
            WorkerCleanupRequest request,
            CancellationToken cancellationToken)
        {
            CleanupCalls++;
            LastCleanup = request;
            return Task.FromResult(new WorkerCleanupResult(
                WorkerCleanupOutcome.DELETED,
                Digest('7'),
                DateTimeOffset.Parse("2026-08-08T08:00:02Z")));
        }

        public Task ConfirmCleanupAcknowledgedAsync(
            WorkerCleanupAcknowledgement acknowledgement,
            CancellationToken cancellationToken)
        {
            CleanupAcknowledgementCalls++;
            LastCleanupAcknowledgement = acknowledgement;
            if (FailCleanupAcknowledgementOnce)
            {
                FailCleanupAcknowledgementOnce = false;
                throw new InvalidOperationException("HOST_ACK_FAILED");
            }
            return Task.CompletedTask;
        }

        public Task FinalizeCompletedAsync(
            string attemptHandle,
            CancellationToken cancellationToken)
        {
            FinalizeCalls++;
            if (FailFinalizeOnce)
            {
                FailFinalizeOnce = false;
                throw new InvalidOperationException("HOST_FINALIZE_FAILED");
            }
            return Task.CompletedTask;
        }

        public Task StopAndQuarantineAsync(
            WorkerQuarantineRequest request,
            CancellationToken cancellationToken)
        {
            QuarantineCalls++;
            return Task.CompletedTask;
        }

        private static string Mime(WorkerArtifactSlot slot) => slot switch
        {
            WorkerArtifactSlot.FRAGMENTS_MODEL => "application/octet-stream",
            WorkerArtifactSlot.THUMBNAIL_IMAGE
                or WorkerArtifactSlot.PREVIEW_IMAGE => "image/png",
            _ => "application/json",
        };
    }

    private sealed class MemoryClaimJournal : IClaimExchangeJournal
    {
        private ClaimExchange? exchange;

        public ClaimExchange Begin(Wire.AttemptClaimRequest request) =>
            exchange ??= new ClaimExchange(request, null);

        public ClaimExchange? Load(string nodeId) => exchange;

        public ClaimExchange RecordResponse(
            string nodeId,
            string requestId,
            Wire.AttemptClaimResponse response) =>
            exchange = new ClaimExchange(exchange!.Request, response);

        public void Complete(
            string nodeId,
            string requestId,
            ClaimAdoptionProof proof) => exchange = null;
    }

    private sealed class DeterministicProtector : ISensitiveValueProtector
    {
        public string Protect(string plaintext, string purpose) =>
            "protected:" + Convert.ToBase64String(
                Encoding.UTF8.GetBytes(purpose + "\n" + plaintext));

        public string Unprotect(string protectedValue, string purpose)
        {
            string decoded = Encoding.UTF8.GetString(
                Convert.FromBase64String(protectedValue["protected:".Length..]));
            return decoded[(purpose.Length + 1)..];
        }
    }

    private sealed class ZeroRevisionAnchor : ITrustedAttemptRevisionAnchor
    {
        public long ReadMinimumAcceptedRevision(string attemptHandle) => 0;
    }

    private sealed class FixedClock(DateTimeOffset value) : ITrustedClock
    {
        public DateTimeOffset UtcNow => value;
    }

    private sealed class FixedTimeProvider(DateTimeOffset value) : TimeProvider
    {
        public override DateTimeOffset GetUtcNow() => value;
    }

    private static Wire.Metadata Metadata(char value) => new(
        Wire.BimWorkerProtocolV1.Version,
        Handle("bimrequest_", value),
        DateTimeOffset.Parse("2026-08-08T08:00:00Z"));

    private static string Handle(string prefix, char value) =>
        prefix + new string(value, 64);

    private static string Digest(char value) => new(value, 64);

    private static string Sha256(byte[] bytes) => Convert.ToHexString(
        SHA256.HashData(bytes)).ToLowerInvariant();
}
