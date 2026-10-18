using System.Text;
using Xunit;
using Zhuoyu.Bim.WorkerNode.Protocol.V1;

namespace Zhuoyu.Bim.WorkerNode.Core.Tests;

public sealed class DurableWorkerStateTests : IDisposable
{
    private readonly string root = Path.Combine(
        Path.GetTempPath(),
        "zhuoyu-durable-worker-state-" + Guid.NewGuid().ToString("N"));

    [Fact]
    public async Task PersistsClaimedBindingBeforeRetiringClaimExchange()
    {
        AttemptClaimRequest request = Request('1');
        AttemptClaimResponse response = ClaimedResponse(request, '2');
        var journal = new MemoryJournal();
        DurableWorkerState state = Create(journal, response);

        DurableClaimAdoption adopted = await state.ClaimAndAdoptAsync(
            request.NodeId,
            () => request,
            CancellationToken.None);

        Assert.Equal(ClaimDisposition.CLAIMED, adopted.Response.Disposition);
        Assert.Equal(AttemptState.CLAIMED, adopted.PersistedAttempt!.Snapshot.State);
        Assert.Equal(
            response.ClaimedAttempt!.AttemptHandle,
            adopted.PersistedAttempt.Snapshot.Binding!.AttemptHandle);
        Assert.Null(journal.Exchange);
    }

    [Fact]
    public async Task ReplaysClaimAdoptionAfterCrashBetweenSnapshotAndJournalRetirement()
    {
        AttemptClaimRequest request = Request('3');
        AttemptClaimResponse response = ClaimedResponse(request, '4');
        var journal = new MemoryJournal { FailNextComplete = true };
        DurableWorkerState state = Create(journal, response);

        await Assert.ThrowsAsync<IOException>(() => state.ClaimAndAdoptAsync(
            request.NodeId,
            () => request,
            CancellationToken.None));
        Assert.NotNull(journal.Exchange?.Response);

        DurableClaimAdoption recovered = await state.ClaimAndAdoptAsync(
            request.NodeId,
            () => Request('5'),
            CancellationToken.None);

        Assert.Equal(0, recovered.PersistedAttempt!.Revision);
        Assert.Equal(1, journal.RemoteCalls);
        Assert.Null(journal.Exchange);
    }

    [Fact]
    public async Task RetiresNoWorkWithoutCreatingAttemptState()
    {
        AttemptClaimRequest request = Request('6');
        AttemptClaimResponse response = new(
            request.Metadata,
            ClaimDisposition.NO_WORK,
            null,
            null,
            request.Metadata.SentAt.AddSeconds(30));
        var journal = new MemoryJournal();
        DurableWorkerState state = Create(journal, response);

        DurableClaimAdoption adopted = await state.ClaimAndAdoptAsync(
            request.NodeId,
            () => request,
            CancellationToken.None);

        Assert.Null(adopted.PersistedAttempt);
        Assert.Null(journal.Exchange);
        Assert.Empty(Directory.Exists(Path.Combine(root, "attempts"))
            ? Directory.EnumerateFiles(Path.Combine(root, "attempts"), "*.snapshot")
            : []);
    }

    [Fact]
    public async Task AdvancesOnlyThePersistedExactBinding()
    {
        AttemptClaimRequest request = Request('7');
        AttemptClaimResponse response = ClaimedResponse(request, '8');
        DurableWorkerState state = Create(new MemoryJournal(), response);
        await state.ClaimAndAdoptAsync(
            request.NodeId,
            () => request,
            CancellationToken.None);
        WorkerBinding binding = Binding(response.ClaimedAttempt!);

        VersionedAttemptSnapshot advanced = state.Advance(
            binding,
            AttemptState.DOWNLOADING);

        Assert.Equal(1, advanced.Revision);
        Assert.Equal(AttemptState.DOWNLOADING, state.Load(
            binding.AttemptHandle).Snapshot.State);
    }

    private DurableWorkerState Create(
        MemoryJournal journal,
        AttemptClaimResponse response)
    {
        string attemptsRoot = Path.Combine(root, "attempts");
        Directory.CreateDirectory(attemptsRoot);
        FileAttemptSnapshotRepository attempts =
            FileAttemptSnapshotRepository.CreateForTesting(
                attemptsRoot,
                new DeterministicProtector(),
                new ZeroRevisionAnchor());
        journal.RemoteResponse = response;
        return new DurableWorkerState(
            journal,
            attempts,
            journal,
            new FixedClock(DateTimeOffset.Parse("2026-08-08T06:00:00Z")));
    }

    private static AttemptClaimRequest Request(char value) => new(
        new Metadata(
            BimWorkerProtocolV1.Version,
            Handle("bimrequest_", value),
            DateTimeOffset.Parse("2026-08-08T06:00:00Z")),
        Handle("bimnode_", 'a'),
        Digest('b'),
        [NodeCapability.IFC_OPEN_SOURCE],
        availableRvtSlots: 0,
        availableIfcSlots: 1);

    private static AttemptClaimResponse ClaimedResponse(
        AttemptClaimRequest request,
        char value)
    {
        DateTimeOffset issued = request.Metadata.SentAt;
        var source = new SourceDescriptor(
            Handle("bimsource_", value),
            Handle("bimproject_", 'c'),
            Handle("bimmodel_", 'd'),
            Handle("bimfile_", 'e'),
            Handle("bimrevision_", 'f'),
            Digest('1'),
            SourceFormat.IFC,
            128,
            Digest('2'),
            "application/ifc");
        var claimed = new ClaimedAttempt(
            Handle("bimcred_", '3'),
            request.NodeId,
            Handle("bimjob_", '4'),
            Handle("bimattempt_", value),
            NodeCapability.IFC_OPEN_SOURCE,
            1,
            Digest('5'),
            issued,
            issued.AddMinutes(5),
            source);
        var plan = new ArtifactPackagePlan(
            BimWorkerProtocolV1.ExactSourcePackageSchemaVersion,
            Enum.GetValues<BimArtifactPayloadSlot>(),
            Digest('6'));
        var execution = new AttemptExecutionDescriptor(
            1,
            BimProfile.BIM_VIEW,
            "IFC_OPEN_SOURCE",
            Digest('7'),
            plan);
        return new AttemptClaimResponse(
            request.Metadata,
            ClaimDisposition.CLAIMED,
            claimed,
            execution,
            null);
    }

    private static WorkerBinding Binding(ClaimedAttempt attempt) => new(
        attempt.NodeId,
        attempt.AttemptHandle,
        attempt.LeaseEpoch,
        attempt.FencingTokenDigest);

    private static string Handle(string prefix, char value) =>
        prefix + new string(value, 64);

    private static string Digest(char value) => new(value, 64);

    public void Dispose()
    {
        if (Directory.Exists(root)) Directory.Delete(root, recursive: true);
    }

    private sealed class MemoryJournal : IClaimExchangeJournal, IAttemptClaimClient
    {
        internal ClaimExchange? Exchange { get; private set; }

        internal AttemptClaimResponse RemoteResponse { get; set; } = null!;

        internal int RemoteCalls { get; private set; }

        internal bool FailNextComplete { get; set; }

        public ClaimExchange Begin(AttemptClaimRequest request) =>
            Exchange ??= new ClaimExchange(request, null);

        public ClaimExchange? Load(string nodeId) => Exchange;

        public ClaimExchange RecordResponse(
            string nodeId,
            string requestId,
            AttemptClaimResponse response) =>
            Exchange = new ClaimExchange(Exchange!.Request, response);

        public void Complete(
            string nodeId,
            string requestId,
            ClaimAdoptionProof proof)
        {
            if (FailNextComplete)
            {
                FailNextComplete = false;
                throw new IOException("simulated crash");
            }

            Exchange = null;
        }

        public Task<AttemptClaimResponse> ClaimAsync(
            AttemptClaimRequest request,
            CancellationToken cancellationToken)
        {
            RemoteCalls++;
            return Task.FromResult(RemoteResponse);
        }
    }

    private sealed class DeterministicProtector : ISensitiveValueProtector
    {
        public string Protect(string plaintext, string purpose) =>
            "protected:" + Convert.ToBase64String(
                Encoding.UTF8.GetBytes(purpose + "\n" + plaintext));

        public string Unprotect(string protectedValue, string purpose)
        {
            const string Prefix = "protected:";
            string decoded = Encoding.UTF8.GetString(
                Convert.FromBase64String(protectedValue[Prefix.Length..]));
            return decoded[(purpose.Length + 1)..];
        }
    }

    private sealed class ZeroRevisionAnchor : ITrustedAttemptRevisionAnchor
    {
        public long ReadMinimumAcceptedRevision(string attemptHandle) => 0;
    }

    private sealed class FixedClock(DateTimeOffset utcNow) : ITrustedClock
    {
        public DateTimeOffset UtcNow => utcNow;
    }
}
