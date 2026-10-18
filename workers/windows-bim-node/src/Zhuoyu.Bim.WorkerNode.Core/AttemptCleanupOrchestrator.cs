namespace Zhuoyu.Bim.WorkerNode.Core;

internal interface ITrustedClock
{
    DateTimeOffset UtcNow { get; }
}

public sealed record VersionedAttemptSnapshot
{
    public VersionedAttemptSnapshot(long revision, AttemptSnapshot snapshot)
    {
        Revision = revision >= 0
            ? revision
            : throw new ArgumentOutOfRangeException(nameof(revision));
        Snapshot = snapshot ?? throw new ArgumentNullException(nameof(snapshot));
    }

    public long Revision { get; }

    public AttemptSnapshot Snapshot { get; }
}

public interface IAttemptSnapshotRepository
{
    VersionedAttemptSnapshot Load(string attemptHandle);

    bool TryCompareAndSwap(
        string attemptHandle,
        long expectedRevision,
        AttemptSnapshot next,
        out VersionedAttemptSnapshot stored);
}

public sealed class AttemptSnapshotConflictException : InvalidOperationException
{
    public AttemptSnapshotConflictException(string message)
        : base(message)
    {
    }
}

internal sealed class AttemptCleanupOrchestrator
{
    private readonly IAttemptSnapshotRepository repository;
    private readonly ITrustedClock clock;

    public AttemptCleanupOrchestrator(
        IAttemptSnapshotRepository repository,
        ITrustedClock clock)
    {
        this.repository = repository
            ?? throw new ArgumentNullException(nameof(repository));
        this.clock = clock ?? throw new ArgumentNullException(nameof(clock));
    }

    public VersionedAttemptSnapshot BeginLocalCleanup(AttemptBinding binding)
    {
        ArgumentNullException.ThrowIfNull(binding);
        VersionedAttemptSnapshot current = repository.Load(
            binding.AttemptHandle);
        AttemptSnapshot next = AttemptStateMachine.BeginLocalCleanup(
            current.Snapshot,
            binding,
            clock.UtcNow);
        return Store(binding, current, next);
    }

    internal VersionedAttemptSnapshot ConfirmServerPublicationReady(
        AttemptBinding binding,
        PublicationReceipt publication)
    {
        ArgumentNullException.ThrowIfNull(binding);
        ArgumentNullException.ThrowIfNull(publication);
        VersionedAttemptSnapshot current = repository.Load(
            binding.AttemptHandle);
        AttemptSnapshot next = AttemptStateMachine.ConfirmServerPublicationReady(
            current.Snapshot,
            binding,
            publication);
        return Store(binding, current, next);
    }

    internal VersionedAttemptSnapshot ConfirmServerCleanupAuthorized(
        AttemptBinding binding,
        CleanupAuthorization authorization)
    {
        ArgumentNullException.ThrowIfNull(binding);
        ArgumentNullException.ThrowIfNull(authorization);
        VersionedAttemptSnapshot current = repository.Load(
            binding.AttemptHandle);
        AttemptSnapshot next =
            AttemptStateMachine.ConfirmServerCleanupAuthorized(
                current.Snapshot,
                binding,
                authorization,
                clock.UtcNow);
        return Store(binding, current, next);
    }

    internal VersionedAttemptSnapshot ReconcileServerCleanupAuthorized(
        AttemptBinding binding,
        CleanupAuthorization authorization)
    {
        ArgumentNullException.ThrowIfNull(binding);
        ArgumentNullException.ThrowIfNull(authorization);
        VersionedAttemptSnapshot current = repository.Load(
            binding.AttemptHandle);
        AttemptSnapshot next =
            AttemptStateMachine.ReconcileServerCleanupAuthorized(
                current.Snapshot,
                binding,
                authorization,
                clock.UtcNow);
        return Store(binding, current, next);
    }

    public VersionedAttemptSnapshot RecordLocalCleanupResult(
        AttemptBinding binding,
        LocalCleanupOutcome outcome,
        string evidenceDigest)
    {
        ArgumentNullException.ThrowIfNull(binding);
        VersionedAttemptSnapshot current = repository.Load(
            binding.AttemptHandle);
        if (current.Snapshot.CleanupResult is LocalCleanupResult recorded)
        {
            if (recorded.Outcome != outcome
                || !string.Equals(
                    recorded.EvidenceDigest,
                    evidenceDigest,
                    StringComparison.Ordinal))
            {
                throw new InvalidOperationException(
                    "Repeated local cleanup result does not match the recorded result.");
            }

            AttemptSnapshot unchanged = AttemptStateMachine.RecordLocalCleanupResult(
                current.Snapshot,
                binding,
                recorded);
            return Store(binding, current, unchanged);
        }

        CleanupAuthorization authorization =
            current.Snapshot.CleanupAuthorization
            ?? throw new InvalidOperationException(
                "Local cleanup result requires cleanup authorization.");
        PublicationReceipt publication = current.Snapshot.Publication
            ?? throw new InvalidOperationException(
                "Local cleanup result requires a READY publication.");
        var result = new LocalCleanupResult(
            authorization.AuthorizationId,
            binding,
            publication.PublicationId,
            publication.BatchHandle,
            publication.ArtifactSetDigest,
            outcome,
            clock.UtcNow,
            evidenceDigest);
        AttemptSnapshot next = AttemptStateMachine.RecordLocalCleanupResult(
            current.Snapshot,
            binding,
            result);
        return Store(binding, current, next);
    }

    public VersionedAttemptSnapshot RegisterCleanupAcknowledgementRequest(
        AttemptBinding binding,
        string requestId)
    {
        ArgumentNullException.ThrowIfNull(binding);
        VersionedAttemptSnapshot current = repository.Load(
            binding.AttemptHandle);
        AttemptSnapshot next =
            AttemptStateMachine.RegisterCleanupAcknowledgementRequest(
                current.Snapshot,
                binding,
                requestId);
        return Store(binding, current, next);
    }

    internal VersionedAttemptSnapshot ConfirmServerCleanupAcknowledged(
        AttemptBinding binding,
        CleanupAcknowledgementRequestEvidence request,
        CleanupAcknowledgementResponseEvidence response)
    {
        ArgumentNullException.ThrowIfNull(binding);
        ArgumentNullException.ThrowIfNull(request);
        ArgumentNullException.ThrowIfNull(response);
        VersionedAttemptSnapshot current = repository.Load(
            binding.AttemptHandle);
        CleanupAcknowledgement acknowledgement =
            CleanupAcknowledgementVerifier.Verify(
                current.Snapshot,
                binding,
                request,
                response);
        AttemptSnapshot next =
            AttemptStateMachine.ConfirmServerCleanupAcknowledged(
                current.Snapshot,
                binding,
                acknowledgement);
        return Store(binding, current, next);
    }

    private VersionedAttemptSnapshot Store(
        AttemptBinding binding,
        VersionedAttemptSnapshot current,
        AttemptSnapshot next)
    {
        if (ReferenceEquals(current.Snapshot, next))
        {
            return current;
        }

        if (!repository.TryCompareAndSwap(
                binding.AttemptHandle,
                current.Revision,
                next,
                out VersionedAttemptSnapshot stored))
        {
            throw new AttemptSnapshotConflictException(
                "Attempt state changed before the cleanup transition was saved.");
        }

        if (stored.Revision != current.Revision + 1
            || stored.Snapshot != next)
        {
            throw new InvalidOperationException(
                "Attempt repository returned an invalid CAS result.");
        }

        return stored;
    }
}
