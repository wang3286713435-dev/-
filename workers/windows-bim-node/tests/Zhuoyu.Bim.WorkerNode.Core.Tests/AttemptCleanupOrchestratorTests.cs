using Zhuoyu.Bim.WorkerNode.Core;
using Xunit;

namespace Zhuoyu.Bim.WorkerNode.Core.Tests;

public sealed class AttemptCleanupOrchestratorTests
{
    [Fact]
    public void CleanupOrchestratorAndTrustedClockAreNotPublicHostExtensionPoints()
    {
        Assert.False(typeof(AttemptCleanupOrchestrator).IsPublic);
        Assert.False(typeof(ITrustedClock).IsPublic);
    }

    [Fact]
    public void TestBuildFriendsAreNarrowAndUnsigned()
    {
        byte[]? token = typeof(AttemptStateMachine).Assembly
            .GetName()
            .GetPublicKeyToken();
        Assert.True(token is null || token.Length == 0);

        System.Runtime.CompilerServices.InternalsVisibleToAttribute[] friends =
            typeof(AttemptStateMachine).Assembly
                .GetCustomAttributes(
                    typeof(System.Runtime.CompilerServices.InternalsVisibleToAttribute),
                    inherit: false)
                .Cast<System.Runtime.CompilerServices.InternalsVisibleToAttribute>()
                .ToArray();
        Assert.Equal(
            new[]
            {
                "Zhuoyu.Bim.WorkerNode.Core.Tests",
                "Zhuoyu.Bim.WorkerNode.TrustedClient.Tests",
            },
            friends.Select(friend => friend.AssemblyName)
                .OrderBy(value => value, StringComparer.Ordinal));
        Assert.All(friends, friend => Assert.DoesNotContain(
            "PublicKey=",
            friend.AssemblyName,
            StringComparison.Ordinal));
    }

    [Fact]
    public void CallerControlledCleanupTimeApisAreNotPublic()
    {
        string[] unsafeMethods =
        {
            "ConfirmServerCleanupAuthorized",
            "ConfirmServerPublicationReady",
            "BeginLocalCleanup",
            "RecordLocalCleanupResult",
        };

        foreach (string methodName in unsafeMethods)
        {
            Assert.Null(
                typeof(AttemptStateMachine).GetMethod(
                    methodName,
                    System.Reflection.BindingFlags.Public
                        | System.Reflection.BindingFlags.Static));
        }
    }

    [Fact]
    public void CleanupAcknowledgementEntryPointIsReservedForTrustedClient()
    {
        Assert.Null(
            typeof(AttemptCleanupOrchestrator).GetMethod(
                "ConfirmServerCleanupAcknowledged",
                System.Reflection.BindingFlags.Public
                    | System.Reflection.BindingFlags.Instance));
    }

    [Fact]
    public void ServerPublicationAndCleanupAuthorizationCannotBeForgedByAnOrdinaryHost()
    {
        foreach (string methodName in new[]
                 {
                     "ConfirmServerPublicationReady",
                     "ConfirmServerCleanupAuthorized",
                 })
        {
            Assert.Null(
                typeof(AttemptCleanupOrchestrator).GetMethod(
                    methodName,
                    System.Reflection.BindingFlags.Public
                        | System.Reflection.BindingFlags.Instance));
        }

        Assert.Empty(
            typeof(PublicationReceipt).GetConstructors(
                System.Reflection.BindingFlags.Public
                    | System.Reflection.BindingFlags.Instance));
        Assert.Empty(
            typeof(CleanupAuthorization).GetConstructors(
                System.Reflection.BindingFlags.Public
                    | System.Reflection.BindingFlags.Instance));
    }

    [Fact]
    public void BeginCleanupUsesTheInjectedTrustedClock()
    {
        CleanupFixture fixture = CreateCleanupAllowedFixture();
        var repository = new SingleAttemptRepository(fixture.Snapshot);
        var clock = new FakeTrustedClock(fixture.Authorization.ExpiresAt);
        var orchestrator = new AttemptCleanupOrchestrator(repository, clock);

        InvalidOperationException error = Assert.Throws<InvalidOperationException>(
            () => orchestrator.BeginLocalCleanup(fixture.Binding));

        Assert.Contains("expired", error.Message, StringComparison.OrdinalIgnoreCase);
        Assert.Equal(0, repository.Revision);
        Assert.Equal(AttemptState.CLEANUP_ALLOWED, repository.Snapshot.State);
    }

    [Fact]
    public void CleanupAuthorizationUsesTheInjectedTrustedClock()
    {
        PublicationFixture fixture = CreatePublicationReadyFixture();
        var repository = new SingleAttemptRepository(fixture.Snapshot);
        var clock = new FakeTrustedClock(
            fixture.Authorization.IssuedAt.AddTicks(-1));
        var orchestrator = new AttemptCleanupOrchestrator(repository, clock);

        InvalidOperationException error = Assert.Throws<InvalidOperationException>(
            () => orchestrator.ConfirmServerCleanupAuthorized(
                fixture.Binding,
                fixture.Authorization));

        Assert.Contains("valid", error.Message, StringComparison.OrdinalIgnoreCase);
        Assert.Equal(0, repository.Revision);
        Assert.Equal(AttemptState.AWAITING_PUBLICATION, repository.Snapshot.State);
    }

    [Fact]
    public void PublicationReadyIsPersistedWithCas()
    {
        PublicationFixture fixture = CreateAwaitingPublicationFixture();
        var repository = new SingleAttemptRepository(fixture.Snapshot);
        var orchestrator = new AttemptCleanupOrchestrator(
            repository,
            new FakeTrustedClock(fixture.Publication.PublishedAt));

        VersionedAttemptSnapshot stored =
            orchestrator.ConfirmServerPublicationReady(
                fixture.Binding,
                fixture.Publication);

        Assert.Equal(1, stored.Revision);
        Assert.Equal(fixture.Publication, stored.Snapshot.Publication);
        Assert.Equal(AttemptState.AWAITING_PUBLICATION, stored.Snapshot.State);
    }

    [Fact]
    public void CleanupResultUsesTheInjectedTrustedClock()
    {
        CleanupFixture fixture = CreateCleanupAllowedFixture();
        var repository = new SingleAttemptRepository(fixture.Snapshot);
        var clock = new FakeTrustedClock(
            fixture.Authorization.IssuedAt.AddMinutes(2));
        var orchestrator = new AttemptCleanupOrchestrator(repository, clock);
        orchestrator.BeginLocalCleanup(fixture.Binding);
        DateTimeOffset completedAt = fixture.Authorization.IssuedAt.AddMinutes(3);
        clock.UtcNow = completedAt;

        VersionedAttemptSnapshot stored = orchestrator.RecordLocalCleanupResult(
            fixture.Binding,
            LocalCleanupOutcome.DELETED,
            new string('8', 64));

        Assert.Equal(completedAt, stored.Snapshot.CleanupResult!.CompletedAt);
        Assert.Equal(AttemptState.AWAITING_CLEANUP_ACK, stored.Snapshot.State);
    }

    [Fact]
    public void CleanupResultRetryReusesPersistedResultWithoutReadingClock()
    {
        CleanupFixture fixture = CreateCleanupAllowedFixture();
        var repository = new SingleAttemptRepository(fixture.Snapshot);
        var clock = new FakeTrustedClock(
            fixture.Authorization.IssuedAt.AddMinutes(2));
        var orchestrator = new AttemptCleanupOrchestrator(repository, clock);
        orchestrator.BeginLocalCleanup(fixture.Binding);
        clock.UtcNow = fixture.Authorization.IssuedAt.AddMinutes(3);
        VersionedAttemptSnapshot first = orchestrator.RecordLocalCleanupResult(
            fixture.Binding,
            LocalCleanupOutcome.DELETED,
            new string('8', 64));
        var retryingOrchestrator = new AttemptCleanupOrchestrator(
            repository,
            new ThrowingTrustedClock());

        VersionedAttemptSnapshot retry =
            retryingOrchestrator.RecordLocalCleanupResult(
                fixture.Binding,
                LocalCleanupOutcome.DELETED,
                new string('8', 64));

        Assert.Same(first.Snapshot, retry.Snapshot);
        Assert.Equal(first.Revision, retry.Revision);
    }

    [Fact]
    public async Task BranchedStaleSnapshotsCannotBothAdvance()
    {
        CleanupFixture fixture = CreateCleanupAllowedFixture();
        using var repository = new BarrierAttemptRepository(fixture.Snapshot);
        var clock = new FakeTrustedClock(
            fixture.Authorization.IssuedAt.AddMinutes(2));
        var orchestrator = new AttemptCleanupOrchestrator(repository, clock);

        Task<Exception?> first = Task.Run(
            () => Capture(() => orchestrator.BeginLocalCleanup(fixture.Binding)));
        Task<Exception?> second = Task.Run(
            () => Capture(() => orchestrator.BeginLocalCleanup(fixture.Binding)));
        Exception?[] outcomes = await Task.WhenAll(first, second);

        Assert.Single(outcomes, outcome => outcome is null);
        Assert.Single(
            outcomes,
            outcome => outcome is AttemptSnapshotConflictException);
        Assert.Equal(1, repository.Revision);
        Assert.Equal(AttemptState.CLEANING, repository.Snapshot.State);
    }

    [Fact]
    public void CleanupRequestRegistrationIsPersistedWithCas()
    {
        CleanupFixture fixture = CreateCleanupAllowedFixture();
        var repository = new SingleAttemptRepository(fixture.Snapshot);
        var clock = new FakeTrustedClock(
            fixture.Authorization.IssuedAt.AddMinutes(2));
        var orchestrator = new AttemptCleanupOrchestrator(repository, clock);
        orchestrator.BeginLocalCleanup(fixture.Binding);
        clock.UtcNow = fixture.Authorization.IssuedAt.AddMinutes(3);
        orchestrator.RecordLocalCleanupResult(
            fixture.Binding,
            LocalCleanupOutcome.DELETED,
            new string('8', 64));
        string requestId = Opaque("bimrequest_", 'a');

        VersionedAttemptSnapshot stored =
            orchestrator.RegisterCleanupAcknowledgementRequest(
                fixture.Binding,
                requestId);

        Assert.Equal(requestId, stored.Snapshot.CleanupAcknowledgementRequestId);
        Assert.Equal(3, stored.Revision);
    }

    [Fact]
    public void VerifiedCleanupResponseIsPersistedBeforeCompletion()
    {
        CleanupFixture fixture = CreateCleanupAllowedFixture();
        var repository = new SingleAttemptRepository(fixture.Snapshot);
        var clock = new FakeTrustedClock(
            fixture.Authorization.IssuedAt.AddMinutes(2));
        var orchestrator = new AttemptCleanupOrchestrator(repository, clock);
        orchestrator.BeginLocalCleanup(fixture.Binding);
        clock.UtcNow = fixture.Authorization.IssuedAt.AddMinutes(3);
        orchestrator.RecordLocalCleanupResult(
            fixture.Binding,
            LocalCleanupOutcome.DELETED,
            new string('8', 64));
        string requestId = Opaque("bimrequest_", 'a');
        orchestrator.RegisterCleanupAcknowledgementRequest(
            fixture.Binding,
            requestId);
        LocalCleanupResult result = repository.Snapshot.CleanupResult!;
        PublicationReceipt publication = repository.Snapshot.Publication!;
        var request = new CleanupAcknowledgementRequestEvidence(
            requestId,
            fixture.Binding,
            fixture.Authorization.AuthorizationId,
            publication.PublicationId,
            publication.BatchHandle,
            publication.ArtifactSetDigest,
            result.Outcome,
            result.EvidenceDigest,
            result.CompletedAt);
        var response = new CleanupAcknowledgementResponseEvidence(
            requestId,
            fixture.Authorization.AuthorizationId,
            Opaque("bimcleanupack_", '9'),
            ServerCleanupOutcome.DELETED,
            result.CompletedAt.AddSeconds(1));

        VersionedAttemptSnapshot completed =
            orchestrator.ConfirmServerCleanupAcknowledged(
                fixture.Binding,
                request,
                response);

        Assert.Equal(AttemptState.COMPLETED, completed.Snapshot.State);
        Assert.Equal(4, completed.Revision);
    }

    [Fact]
    public void IdenticalCleanupResponseReplayAfterCompletionIsIdempotent()
    {
        CleanupFixture fixture = CreateCleanupAllowedFixture();
        var repository = new SingleAttemptRepository(fixture.Snapshot);
        var clock = new FakeTrustedClock(
            fixture.Authorization.IssuedAt.AddMinutes(2));
        var orchestrator = new AttemptCleanupOrchestrator(repository, clock);
        orchestrator.BeginLocalCleanup(fixture.Binding);
        clock.UtcNow = fixture.Authorization.IssuedAt.AddMinutes(3);
        orchestrator.RecordLocalCleanupResult(
            fixture.Binding,
            LocalCleanupOutcome.DELETED,
            new string('8', 64));
        string requestId = Opaque("bimrequest_", 'a');
        orchestrator.RegisterCleanupAcknowledgementRequest(
            fixture.Binding,
            requestId);
        LocalCleanupResult result = repository.Snapshot.CleanupResult!;
        PublicationReceipt publication = repository.Snapshot.Publication!;
        var request = new CleanupAcknowledgementRequestEvidence(
            requestId,
            fixture.Binding,
            fixture.Authorization.AuthorizationId,
            publication.PublicationId,
            publication.BatchHandle,
            publication.ArtifactSetDigest,
            result.Outcome,
            result.EvidenceDigest,
            result.CompletedAt);
        var response = new CleanupAcknowledgementResponseEvidence(
            requestId,
            fixture.Authorization.AuthorizationId,
            Opaque("bimcleanupack_", '9'),
            ServerCleanupOutcome.DELETED,
            result.CompletedAt.AddSeconds(1));
        VersionedAttemptSnapshot first =
            orchestrator.ConfirmServerCleanupAcknowledged(
                fixture.Binding,
                request,
                response);

        VersionedAttemptSnapshot replay =
            orchestrator.ConfirmServerCleanupAcknowledged(
                fixture.Binding,
                request,
                response);

        Assert.Same(first.Snapshot, replay.Snapshot);
        Assert.Equal(4, repository.Revision);
        Assert.Equal(AttemptState.COMPLETED, replay.Snapshot.State);
    }

    private static Exception? Capture(Action action)
    {
        try
        {
            action();
            return null;
        }
        catch (Exception error)
        {
            return error;
        }
    }

    private static CleanupFixture CreateCleanupAllowedFixture()
    {
        PublicationFixture fixture = CreatePublicationReadyFixture();
        AttemptSnapshot snapshot = AttemptStateMachine.ConfirmServerCleanupAuthorized(
            fixture.Snapshot,
            fixture.Binding,
            fixture.Authorization,
            fixture.Authorization.IssuedAt.AddMinutes(1));
        return new CleanupFixture(
            snapshot,
            fixture.Binding,
            fixture.Authorization);
    }

    private static PublicationFixture CreatePublicationReadyFixture()
    {
        PublicationFixture fixture = CreateAwaitingPublicationFixture();
        AttemptSnapshot snapshot = AttemptStateMachine.ConfirmServerPublicationReady(
            fixture.Snapshot,
            fixture.Binding,
            fixture.Publication);
        return fixture with { Snapshot = snapshot };
    }

    private static PublicationFixture CreateAwaitingPublicationFixture()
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

        return new PublicationFixture(
            snapshot,
            binding,
            publication,
            authorization);
    }

    private static string Opaque(string prefix, char value)
    {
        return prefix + new string(value, 64);
    }

    private sealed record CleanupFixture(
        AttemptSnapshot Snapshot,
        AttemptBinding Binding,
        CleanupAuthorization Authorization);

    private sealed record PublicationFixture(
        AttemptSnapshot Snapshot,
        AttemptBinding Binding,
        PublicationReceipt Publication,
        CleanupAuthorization Authorization);

    private sealed class FakeTrustedClock(DateTimeOffset utcNow) : ITrustedClock
    {
        public DateTimeOffset UtcNow { get; set; } = utcNow;
    }

    private sealed class ThrowingTrustedClock : ITrustedClock
    {
        public DateTimeOffset UtcNow => throw new InvalidOperationException(
            "The trusted clock must not be read for an idempotent retry.");
    }

    private sealed class SingleAttemptRepository(AttemptSnapshot initial)
        : IAttemptSnapshotRepository
    {
        public AttemptSnapshot Snapshot { get; private set; } = initial;

        public long Revision { get; private set; }

        public VersionedAttemptSnapshot Load(string attemptHandle)
        {
            return new VersionedAttemptSnapshot(Revision, Snapshot);
        }

        public bool TryCompareAndSwap(
            string attemptHandle,
            long expectedRevision,
            AttemptSnapshot next,
            out VersionedAttemptSnapshot stored)
        {
            if (expectedRevision != Revision)
            {
                stored = new VersionedAttemptSnapshot(Revision, Snapshot);
                return false;
            }

            Snapshot = next;
            Revision++;
            stored = new VersionedAttemptSnapshot(Revision, Snapshot);
            return true;
        }
    }

    private sealed class BarrierAttemptRepository : IAttemptSnapshotRepository,
        IDisposable
    {
        private readonly object gate = new();
        private readonly Barrier loadBarrier = new(2);
        private AttemptSnapshot snapshot;
        private long revision;

        public BarrierAttemptRepository(AttemptSnapshot initial)
        {
            snapshot = initial;
        }

        public AttemptSnapshot Snapshot
        {
            get
            {
                lock (gate)
                {
                    return snapshot;
                }
            }
        }

        public long Revision
        {
            get
            {
                lock (gate)
                {
                    return revision;
                }
            }
        }

        public VersionedAttemptSnapshot Load(string attemptHandle)
        {
            VersionedAttemptSnapshot loaded;
            lock (gate)
            {
                loaded = new VersionedAttemptSnapshot(revision, snapshot);
            }

            loadBarrier.SignalAndWait(TimeSpan.FromSeconds(5));
            return loaded;
        }

        public bool TryCompareAndSwap(
            string attemptHandle,
            long expectedRevision,
            AttemptSnapshot next,
            out VersionedAttemptSnapshot stored)
        {
            lock (gate)
            {
                if (expectedRevision != revision)
                {
                    stored = new VersionedAttemptSnapshot(revision, snapshot);
                    return false;
                }

                snapshot = next;
                revision++;
                stored = new VersionedAttemptSnapshot(revision, snapshot);
                return true;
            }
        }

        public void Dispose()
        {
            loadBarrier.Dispose();
        }
    }
}
