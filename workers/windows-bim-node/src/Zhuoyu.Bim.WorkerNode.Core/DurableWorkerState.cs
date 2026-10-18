using Wire = Zhuoyu.Bim.WorkerNode.Protocol.V1;

namespace Zhuoyu.Bim.WorkerNode.Core;

/// <summary>
/// The only production-facing entry point for durable claim adoption and
/// success-publication cleanup state. It keeps the DPAPI/NTFS persistence
/// factories and trusted wire-to-core mappings inside the Core assembly.
/// </summary>
internal sealed class DurableWorkerState
{
    private readonly DurableClaimCoordinator claims;
    private readonly FileAttemptSnapshotRepository attempts;
    private readonly AttemptCleanupOrchestrator cleanup;

    internal DurableWorkerState(
        IClaimExchangeJournal claimJournal,
        FileAttemptSnapshotRepository attemptRepository,
        IAttemptClaimClient claimClient,
        ITrustedClock clock)
    {
        ArgumentNullException.ThrowIfNull(claimJournal);
        attempts = attemptRepository
            ?? throw new ArgumentNullException(nameof(attemptRepository));
        ArgumentNullException.ThrowIfNull(claimClient);
        ArgumentNullException.ThrowIfNull(clock);
        claims = new DurableClaimCoordinator(claimJournal, claimClient);
        cleanup = new AttemptCleanupOrchestrator(attempts, clock);
    }

    /// <summary>
    /// Creates Windows production persistence beneath one installer-owned,
    /// ACL-protected local root. The dedicated service account is additionally
    /// protected by CurrentUser DPAPI.
    /// </summary>
    internal static DurableWorkerState CreateProduction(
        string stateRoot,
        string serviceSid,
        IAttemptClaimClient claimClient,
        TimeProvider? timeProvider = null)
    {
        if (!OperatingSystem.IsWindows())
        {
            throw new PlatformNotSupportedException(
                "Production durable worker state requires Windows DPAPI and NTFS ACLs.");
        }

        string root = RequireLocalRoot(stateRoot);
        string claimsRoot = Path.Combine(root, "claims");
        string attemptsRoot = Path.Combine(root, "attempts");
        var revisionAnchor = new RecoveryFirstRevisionAnchor();
        WindowsDpapiScope dpapiScope = DpapiScopeForWorkerIdentity(serviceSid);
        return new DurableWorkerState(
            FileClaimExchangeJournal.CreateProduction(
                claimsRoot,
                dpapiScope,
                serviceSid),
            FileAttemptSnapshotRepository.CreateProduction(
                attemptsRoot,
                dpapiScope,
                serviceSid,
                revisionAnchor),
            claimClient,
            new TimeProviderTrustedClock(timeProvider ?? TimeProvider.System));
    }

    internal static WindowsDpapiScope DpapiScopeForWorkerIdentity(
        string workerIdentitySid) =>
        workerIdentitySid.StartsWith("S-1-5-21-", StringComparison.Ordinal)
            ? WindowsDpapiScope.LocalMachine
            : WindowsDpapiScope.CurrentUser;

    /// <summary>
    /// Persists the request before sending it and, for CLAIMED responses,
    /// persists the immutable attempt binding before retiring the exchange.
    /// </summary>
    internal async Task<DurableClaimAdoption> ClaimAndAdoptAsync(
        string nodeId,
        Func<Wire.AttemptClaimRequest> requestFactory,
        CancellationToken cancellationToken)
    {
        Wire.AttemptClaimResponse response = await claims.ClaimAsync(
            nodeId,
            requestFactory,
            cancellationToken).ConfigureAwait(false);
        if (response.Disposition != Wire.ClaimDisposition.CLAIMED)
        {
            claims.CompleteNonClaim(nodeId, response.Metadata.RequestId);
            return new DurableClaimAdoption(response, null);
        }

        Wire.ClaimedAttempt claimed = response.ClaimedAttempt!;
        var binding = new AttemptBinding(
            claimed.NodeId,
            claimed.AttemptHandle,
            claimed.LeaseEpoch,
            claimed.FencingTokenDigest);
        AttemptSnapshot claimedSnapshot = AttemptStateMachine.Claim(
            AttemptSnapshot.Unclaimed,
            binding);
        VersionedAttemptSnapshot persisted = InitializeOrRequireSame(
            claimedSnapshot);
        claims.CompleteClaimed(
            nodeId,
            response.Metadata.RequestId,
            persisted);
        return new DurableClaimAdoption(response, persisted);
    }

    internal VersionedAttemptSnapshot Load(string attemptHandle) =>
        attempts.Load(attemptHandle);

    internal VersionedAttemptSnapshot Advance(
        Wire.WorkerBinding binding,
        AttemptState next)
    {
        ArgumentNullException.ThrowIfNull(binding);
        AttemptBinding coreBinding = binding.ToCoreBinding();
        VersionedAttemptSnapshot current = attempts.Load(
            coreBinding.AttemptHandle);
        AttemptSnapshot updated = AttemptStateMachine.Advance(
            current.Snapshot,
            next,
            coreBinding);
        return Store(coreBinding, current, updated);
    }

    internal VersionedAttemptSnapshot ConfirmPublicationReady(
        Wire.PublicationStatusResponse response)
    {
        ArgumentNullException.ThrowIfNull(response);
        AttemptBinding binding = response.Binding.ToCoreBinding();
        return cleanup.ConfirmServerPublicationReady(
            binding,
            response.ToCorePublicationReceipt());
    }

    internal VersionedAttemptSnapshot ConfirmCleanupAuthorized(
        Wire.CleanupAuthorization authorization)
    {
        ArgumentNullException.ThrowIfNull(authorization);
        return cleanup.ConfirmServerCleanupAuthorized(
            authorization.Binding.ToCoreBinding(),
            authorization.ToCoreAuthorization());
    }

    internal VersionedAttemptSnapshot ReconcileCleanupAuthorized(
        Wire.CleanupAuthorization authorization)
    {
        ArgumentNullException.ThrowIfNull(authorization);
        return cleanup.ReconcileServerCleanupAuthorized(
            authorization.Binding.ToCoreBinding(),
            authorization.ToCoreAuthorization());
    }

    internal VersionedAttemptSnapshot BeginLocalCleanup(
        Wire.WorkerBinding binding)
    {
        ArgumentNullException.ThrowIfNull(binding);
        return cleanup.BeginLocalCleanup(binding.ToCoreBinding());
    }

    internal VersionedAttemptSnapshot RecordLocalCleanupResult(
        Wire.WorkerBinding binding,
        LocalCleanupOutcome outcome,
        string evidenceDigest)
    {
        ArgumentNullException.ThrowIfNull(binding);
        return cleanup.RecordLocalCleanupResult(
            binding.ToCoreBinding(),
            outcome,
            evidenceDigest);
    }

    internal VersionedAttemptSnapshot RegisterCleanupAcknowledgementRequest(
        Wire.WorkerBinding binding,
        string requestId)
    {
        ArgumentNullException.ThrowIfNull(binding);
        return cleanup.RegisterCleanupAcknowledgementRequest(
            binding.ToCoreBinding(),
            requestId);
    }

    internal VersionedAttemptSnapshot ConfirmCleanupAcknowledged(
        Wire.CleanupAcknowledgementRequest request,
        Wire.CleanupAcknowledgementResponse response)
    {
        ArgumentNullException.ThrowIfNull(request);
        ArgumentNullException.ThrowIfNull(response);
        AttemptBinding binding = request.Binding.ToCoreBinding();
        return cleanup.ConfirmServerCleanupAcknowledged(
            binding,
            request.ToCoreEvidence(),
            response.ToCoreEvidence());
    }

    internal VersionedAttemptSnapshot ConfirmTerminalCleanupAcknowledged(
        Wire.WorkerBinding binding,
        TerminalCleanupCompletion completion)
    {
        ArgumentNullException.ThrowIfNull(binding);
        AttemptBinding coreBinding = binding.ToCoreBinding();
        VersionedAttemptSnapshot current = attempts.Load(
            coreBinding.AttemptHandle);
        AttemptSnapshot updated =
            AttemptStateMachine.ConfirmTerminalCleanupAcknowledged(
                current.Snapshot,
                coreBinding,
                completion);
        return Store(coreBinding, current, updated);
    }

    private VersionedAttemptSnapshot InitializeOrRequireSame(
        AttemptSnapshot claimedSnapshot)
    {
        if (claimedSnapshot.Binding is not AttemptBinding binding)
        {
            throw new InvalidOperationException(
                "Claim adoption requires an immutable binding.");
        }

        try
        {
            return attempts.Initialize(claimedSnapshot);
        }
        catch (InvalidOperationException)
        {
            VersionedAttemptSnapshot existing = attempts.Load(
                binding.AttemptHandle);
            if (existing.Revision == 0
                && existing.Snapshot == claimedSnapshot)
            {
                return existing;
            }

            throw;
        }
    }

    private VersionedAttemptSnapshot Store(
        AttemptBinding binding,
        VersionedAttemptSnapshot current,
        AttemptSnapshot updated)
    {
        if (ReferenceEquals(current.Snapshot, updated))
        {
            return current;
        }

        if (!attempts.TryCompareAndSwap(
                binding.AttemptHandle,
                current.Revision,
                updated,
                out VersionedAttemptSnapshot stored))
        {
            throw new AttemptSnapshotConflictException(
                "Attempt state changed before the transition was saved.");
        }

        if (stored.Revision != current.Revision + 1
            || stored.Snapshot != updated)
        {
            throw new InvalidOperationException(
                "Attempt repository returned an invalid CAS result.");
        }

        return stored;
    }

    private static string RequireLocalRoot(string value)
    {
        if (string.IsNullOrWhiteSpace(value)
            || !Path.IsPathFullyQualified(value)
            || value.StartsWith(@"\\", StringComparison.Ordinal)
            || value.StartsWith("//", StringComparison.Ordinal))
        {
            throw new ArgumentException(
                "State root must be an absolute path on a local volume.",
                nameof(value));
        }

        return Path.TrimEndingDirectorySeparator(Path.GetFullPath(value));
    }

    private sealed class TimeProviderTrustedClock(TimeProvider timeProvider)
        : ITrustedClock
    {
        public DateTimeOffset UtcNow => timeProvider.GetUtcNow();
    }

    /// <summary>
    /// Local rollback cannot authorize source reads, upload, publication or
    /// deletion. Every such action is re-authorized by the platform against
    /// the exact binding during startup recovery. The protected local revision
    /// head still detects torn/reordered writes; this anchor intentionally does
    /// not pretend to be a server-side monotonic counter.
    /// </summary>
    private sealed class RecoveryFirstRevisionAnchor
        : ITrustedAttemptRevisionAnchor
    {
        public long ReadMinimumAcceptedRevision(string attemptHandle) => 0;
    }
}

internal sealed record DurableClaimAdoption
{
    public DurableClaimAdoption(
        Wire.AttemptClaimResponse response,
        VersionedAttemptSnapshot? persistedAttempt)
    {
        Response = response ?? throw new ArgumentNullException(nameof(response));
        bool claimed = response.Disposition == Wire.ClaimDisposition.CLAIMED;
        if (claimed != (persistedAttempt is not null))
        {
            throw new ArgumentException(
                "Only a claimed response has a persisted attempt.",
                nameof(persistedAttempt));
        }

        PersistedAttempt = persistedAttempt;
    }

    public Wire.AttemptClaimResponse Response { get; }

    public VersionedAttemptSnapshot? PersistedAttempt { get; }
}
