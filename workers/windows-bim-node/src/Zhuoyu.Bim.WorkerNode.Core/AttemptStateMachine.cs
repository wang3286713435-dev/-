namespace Zhuoyu.Bim.WorkerNode.Core;

public static class AttemptStateMachine
{
    public static AttemptSnapshot Claim(
        AttemptSnapshot current,
        AttemptBinding binding)
    {
        ArgumentNullException.ThrowIfNull(binding);

        if (current.State != AttemptState.UNCLAIMED || current.Binding is not null)
        {
            throw new InvalidOperationException(
                "Only an UNCLAIMED attempt can receive a binding.");
        }

        return new AttemptSnapshot(
            AttemptState.CLAIMED,
            binding);
    }

    public static AttemptSnapshot Advance(
        AttemptSnapshot current,
        AttemptState next,
        AttemptBinding binding)
    {
        EnsureBindingMatches(current, binding);

        if (!IsAllowedTransition(current.State, next))
        {
            throw new InvalidOperationException(
                $"Attempt cannot advance from {current.State} to {next}.");
        }

        return new AttemptSnapshot(
            next,
            current.Binding,
            current.Publication,
            current.CleanupAuthorization,
            current.CleanupResult,
            current.CleanupAcknowledgement,
            current.CleanupAcknowledgementRequestId);
    }

    internal static AttemptSnapshot ConfirmServerPublicationReady(
        AttemptSnapshot current,
        AttemptBinding binding,
        PublicationReceipt publication)
    {
        ArgumentNullException.ThrowIfNull(publication);
        EnsureBindingMatches(current, binding);

        if (current.State != AttemptState.AWAITING_PUBLICATION)
        {
            throw new InvalidOperationException(
                "Server READY can only be confirmed while AWAITING_PUBLICATION.");
        }

        if (publication.Binding != binding)
        {
            throw new InvalidOperationException(
                "Publication binding does not match the active attempt binding.");
        }

        if (current.Publication is not null)
        {
            if (current.Publication == publication)
            {
                return current;
            }

            throw new InvalidOperationException(
                "A different READY publication cannot replace the recorded publication.");
        }

        return new AttemptSnapshot(
            current.State,
            current.Binding,
            publication);
    }

    internal static AttemptSnapshot ConfirmServerCleanupAuthorized(
        AttemptSnapshot current,
        AttemptBinding binding,
        CleanupAuthorization authorization,
        DateTimeOffset observedAt)
    {
        ArgumentNullException.ThrowIfNull(authorization);
        EnsureBindingMatches(current, binding);

        if (current.State == AttemptState.CLEANUP_ALLOWED)
        {
            if (current.CleanupAuthorization == authorization
                && authorization.IsValidAt(observedAt))
            {
                return current;
            }

            throw new InvalidOperationException(
                "Repeated cleanup authorization does not match or has expired.");
        }

        if (current.State != AttemptState.AWAITING_PUBLICATION)
        {
            throw new InvalidOperationException(
                "Server cleanup authorization is only accepted while "
                + "AWAITING_PUBLICATION.");
        }

        PublicationReceipt publication = current.Publication
            ?? throw new InvalidOperationException(
                "Server cleanup authorization requires publication READY.");

        if (authorization.Binding != binding)
        {
            throw new InvalidOperationException(
                "Cleanup authorization binding does not match the active attempt.");
        }

        if (!string.Equals(
                authorization.PublicationId,
                publication.PublicationId,
                StringComparison.Ordinal)
            || !string.Equals(
                authorization.BatchHandle,
                publication.BatchHandle,
                StringComparison.Ordinal)
            || !string.Equals(
                authorization.ArtifactSetDigest,
                publication.ArtifactSetDigest,
                StringComparison.Ordinal))
        {
            throw new InvalidOperationException(
                "Cleanup authorization does not match the READY publication.");
        }

        if (authorization.IssuedAt < publication.PublishedAt
            || !authorization.IsValidAt(observedAt))
        {
            throw new InvalidOperationException(
                "Cleanup authorization is not valid at the observed time.");
        }

        return new AttemptSnapshot(
            AttemptState.CLEANUP_ALLOWED,
            current.Binding,
            publication,
            authorization);
    }

    internal static AttemptSnapshot ReconcileServerCleanupAuthorized(
        AttemptSnapshot current,
        AttemptBinding binding,
        CleanupAuthorization authorization,
        DateTimeOffset observedAt)
    {
        ArgumentNullException.ThrowIfNull(authorization);
        EnsureBindingMatches(current, binding);

        if (current.State is AttemptState.CLEANUP_ALLOWED
            or AttemptState.CLEANING
            or AttemptState.AWAITING_CLEANUP_ACK)
        {
            CleanupAuthorization recorded = current.CleanupAuthorization
                ?? throw new InvalidOperationException(
                    "Recovery cleanup rotation requires the recorded authorization.");
            PublicationReceipt recordedPublication = current.Publication
                ?? throw new InvalidOperationException(
                    "Recovery cleanup rotation requires the READY publication.");
            if (recorded == authorization && authorization.IsValidAt(observedAt))
            {
                return current;
            }
            if (authorization.Binding != binding
                || !string.Equals(
                    authorization.PublicationId,
                    recordedPublication.PublicationId,
                    StringComparison.Ordinal)
                || !string.Equals(
                    authorization.BatchHandle,
                    recordedPublication.BatchHandle,
                    StringComparison.Ordinal)
                || !string.Equals(
                    authorization.ArtifactSetDigest,
                    recordedPublication.ArtifactSetDigest,
                    StringComparison.Ordinal))
            {
                throw new InvalidOperationException(
                    "Rotated cleanup authorization does not match the READY publication.");
            }
            if (authorization.IssuedAt < recorded.IssuedAt
                || authorization.ExpiresAt <= recorded.ExpiresAt
                || authorization.IssuedAt < recordedPublication.PublishedAt
                || !authorization.IsValidAt(observedAt))
            {
                throw new InvalidOperationException(
                    "Rotated cleanup authorization is not a valid extension.");
            }
            LocalCleanupResult? recordedResult = current.CleanupResult;
            if (current.State == AttemptState.AWAITING_CLEANUP_ACK
                && (recordedResult is null
                    || !authorization.IsValidAt(recordedResult.CompletedAt)))
            {
                throw new InvalidOperationException(
                    "Rotated cleanup authorization does not cover the durable local result.");
            }
            LocalCleanupResult? reconciledResult =
                current.State == AttemptState.AWAITING_CLEANUP_ACK
                    ? new LocalCleanupResult(
                        authorization.AuthorizationId,
                        binding,
                        recordedPublication.PublicationId,
                        recordedPublication.BatchHandle,
                        recordedPublication.ArtifactSetDigest,
                        recordedResult!.Outcome,
                        recordedResult.CompletedAt,
                        recordedResult.EvidenceDigest)
                    : recordedResult;

            return new AttemptSnapshot(
                current.State,
                current.Binding,
                recordedPublication,
                authorization,
                reconciledResult,
                current.CleanupAcknowledgement,
                current.State == AttemptState.AWAITING_CLEANUP_ACK
                    ? null
                    : current.CleanupAcknowledgementRequestId,
                current.TerminalCleanupCompletion);
        }

        if (current.State == AttemptState.FAILED
            || (current.State == AttemptState.AWAITING_PUBLICATION
                && current.Publication is null))
        {
            if (current.Publication is not null
                || current.CleanupAuthorization is not null
                || current.CleanupResult is not null
                || current.CleanupAcknowledgement is not null
                || current.CleanupAcknowledgementRequestId is not null
                || authorization.Binding != binding
                || !authorization.IsValidAt(observedAt))
            {
                throw new InvalidOperationException(
                    "Platform READY recovery cannot replace non-empty local terminal evidence.");
            }
            var recoveredPublication = new PublicationReceipt(
                binding,
                authorization.PublicationId,
                authorization.BatchHandle,
                authorization.ArtifactSetDigest,
                authorization.IssuedAt);
            return new AttemptSnapshot(
                AttemptState.CLEANUP_ALLOWED,
                binding,
                recoveredPublication,
                authorization);
        }

        if (current.State != AttemptState.AWAITING_PUBLICATION)
        {
            return ConfirmServerCleanupAuthorized(
                current,
                binding,
                authorization,
                observedAt);
        }

        PublicationReceipt publication = current.Publication
            ?? throw new InvalidOperationException(
                "Server cleanup authorization requires publication READY.");
        if (authorization.Binding != binding)
        {
            throw new InvalidOperationException(
                "Cleanup authorization binding does not match the active attempt.");
        }
        if (!string.Equals(
                authorization.ArtifactSetDigest,
                publication.ArtifactSetDigest,
                StringComparison.Ordinal))
        {
            throw new InvalidOperationException(
                "Recovery cleanup authorization does not match the READY artifact set.");
        }
        if (authorization.IssuedAt < publication.PublishedAt
            || !authorization.IsValidAt(observedAt))
        {
            throw new InvalidOperationException(
                "Cleanup authorization is not valid at the observed time.");
        }

        var reconciledPublication = new PublicationReceipt(
            binding,
            authorization.PublicationId,
            authorization.BatchHandle,
            authorization.ArtifactSetDigest,
            publication.PublishedAt);
        return new AttemptSnapshot(
            AttemptState.CLEANUP_ALLOWED,
            binding,
            reconciledPublication,
            authorization);
    }

    internal static AttemptSnapshot BeginLocalCleanup(
        AttemptSnapshot current,
        AttemptBinding binding,
        DateTimeOffset observedAt)
    {
        EnsureBindingMatches(current, binding);

        if (current.State != AttemptState.CLEANUP_ALLOWED)
        {
            throw new InvalidOperationException(
                "Local cleanup can only begin from CLEANUP_ALLOWED.");
        }

        CleanupAuthorization authorization = current.CleanupAuthorization
            ?? throw new InvalidOperationException(
                "Local cleanup requires a structured cleanup authorization.");
        if (!authorization.IsValidAt(observedAt))
        {
            throw new InvalidOperationException(
                "Cleanup authorization has expired or is not yet valid.");
        }

        return new AttemptSnapshot(
            AttemptState.CLEANING,
            current.Binding,
            current.Publication,
            authorization);
    }

    internal static AttemptSnapshot RecordLocalCleanupResult(
        AttemptSnapshot current,
        AttemptBinding binding,
        LocalCleanupResult result)
    {
        ArgumentNullException.ThrowIfNull(result);
        EnsureBindingMatches(current, binding);

        if (current.State == AttemptState.AWAITING_CLEANUP_ACK)
        {
            if (current.CleanupResult == result)
            {
                return current;
            }

            throw new InvalidOperationException(
                "Repeated local cleanup result does not match the recorded result.");
        }

        if (current.State != AttemptState.CLEANING)
        {
            throw new InvalidOperationException(
                "A local cleanup result can only be recorded while CLEANING.");
        }

        CleanupAuthorization authorization = current.CleanupAuthorization
            ?? throw new InvalidOperationException(
                "A local cleanup result requires cleanup authorization.");
        PublicationReceipt publication = current.Publication
            ?? throw new InvalidOperationException(
                "A local cleanup result requires the READY publication.");

        if (result.Binding != binding
            || !string.Equals(
                result.AuthorizationId,
                authorization.AuthorizationId,
                StringComparison.Ordinal)
            || !string.Equals(
                result.PublicationId,
                publication.PublicationId,
                StringComparison.Ordinal)
            || !string.Equals(
                result.BatchHandle,
                publication.BatchHandle,
                StringComparison.Ordinal)
            || !string.Equals(
                result.ArtifactSetDigest,
                publication.ArtifactSetDigest,
                StringComparison.Ordinal))
        {
            throw new InvalidOperationException(
                "Local cleanup result does not match the authorized publication.");
        }

        if (!authorization.IsValidAt(result.CompletedAt))
        {
            throw new InvalidOperationException(
                "Local cleanup result was completed outside the authorization window.");
        }

        return new AttemptSnapshot(
            AttemptState.AWAITING_CLEANUP_ACK,
            current.Binding,
            publication,
            authorization,
            result);
    }

    internal static AttemptSnapshot ConfirmServerCleanupAcknowledged(
        AttemptSnapshot current,
        AttemptBinding binding,
        CleanupAcknowledgement acknowledgement)
    {
        ArgumentNullException.ThrowIfNull(acknowledgement);
        EnsureBindingMatches(current, binding);

        if (current.State == AttemptState.COMPLETED)
        {
            if (current.CleanupAcknowledgement == acknowledgement)
            {
                return current;
            }

            throw new InvalidOperationException(
                "Repeated cleanup acknowledgement does not match completion.");
        }

        if (current.State != AttemptState.AWAITING_CLEANUP_ACK)
        {
            throw new InvalidOperationException(
                "Server cleanup acknowledgement is only accepted while "
                + "AWAITING_CLEANUP_ACK.");
        }

        CleanupAuthorization authorization = current.CleanupAuthorization
            ?? throw new InvalidOperationException(
                "Server cleanup acknowledgement requires cleanup authorization.");
        PublicationReceipt publication = current.Publication
            ?? throw new InvalidOperationException(
                "Server cleanup acknowledgement requires the READY publication.");
        LocalCleanupResult result = current.CleanupResult
            ?? throw new InvalidOperationException(
                "Server cleanup acknowledgement requires a local cleanup result.");
        string registeredRequestId = current.CleanupAcknowledgementRequestId
            ?? throw new InvalidOperationException(
                "A cleanup acknowledgement request must be registered first.");

        if (!string.Equals(
                acknowledgement.RequestId,
                registeredRequestId,
                StringComparison.Ordinal)
            || acknowledgement.Binding != binding
            || !string.Equals(
                acknowledgement.AuthorizationId,
                authorization.AuthorizationId,
                StringComparison.Ordinal)
            || !string.Equals(
                acknowledgement.PublicationId,
                publication.PublicationId,
                StringComparison.Ordinal)
            || !string.Equals(
                acknowledgement.BatchHandle,
                publication.BatchHandle,
                StringComparison.Ordinal)
            || !string.Equals(
                acknowledgement.ArtifactSetDigest,
                publication.ArtifactSetDigest,
                StringComparison.Ordinal)
            || !string.Equals(
                acknowledgement.CleanupEvidenceDigest,
                result.EvidenceDigest,
                StringComparison.Ordinal)
            || !CleanupAcknowledgementTiming.IsAcceptedAfterCompletion(
                acknowledgement.AcceptedAt,
                result.CompletedAt))
        {
            throw new InvalidOperationException(
                "Server cleanup acknowledgement does not match the local result.");
        }

        return new AttemptSnapshot(
            AttemptState.COMPLETED,
            current.Binding,
            publication,
            authorization,
            result,
            acknowledgement,
            current.CleanupAcknowledgementRequestId);
    }

    internal static AttemptSnapshot ConfirmTerminalCleanupAcknowledged(
        AttemptSnapshot current,
        AttemptBinding binding,
        TerminalCleanupCompletion completion)
    {
        ArgumentNullException.ThrowIfNull(completion);
        EnsureBindingMatches(current, binding);

        if (current.State == AttemptState.COMPLETED)
        {
            if (current.TerminalCleanupCompletion == completion)
            {
                return current;
            }
            throw new InvalidOperationException(
                "Repeated terminal cleanup completion does not match durable evidence.");
        }

        if (current.State is not (AttemptState.FAILED or AttemptState.CANCELLED))
        {
            throw new InvalidOperationException(
                "Terminal cleanup acknowledgement requires a failed or canceled attempt.");
        }
        if (completion.TerminalState != current.State
            || completion.Binding != binding)
        {
            throw new InvalidOperationException(
                "Terminal cleanup evidence does not match the durable terminal attempt.");
        }

        return new AttemptSnapshot(
            AttemptState.COMPLETED,
            current.Binding,
            current.Publication,
            current.CleanupAuthorization,
            current.CleanupResult,
            current.CleanupAcknowledgement,
            current.CleanupAcknowledgementRequestId,
            completion);
    }

    internal static AttemptSnapshot RegisterCleanupAcknowledgementRequest(
        AttemptSnapshot current,
        AttemptBinding binding,
        string requestId)
    {
        EnsureBindingMatches(current, binding);

        if (current.State != AttemptState.AWAITING_CLEANUP_ACK)
        {
            throw new InvalidOperationException(
                "Cleanup acknowledgement requests can only be registered while "
                + "AWAITING_CLEANUP_ACK.");
        }

        string normalized = ContractValueValidation.RequireOpaqueHandle(
            requestId,
            "bimrequest_",
            nameof(requestId));
        if (current.CleanupAcknowledgementRequestId is not null)
        {
            if (string.Equals(
                    current.CleanupAcknowledgementRequestId,
                    normalized,
                    StringComparison.Ordinal))
            {
                return current;
            }

            throw new InvalidOperationException(
                "A different cleanup acknowledgement request is already registered.");
        }

        return new AttemptSnapshot(
            current.State,
            current.Binding,
            current.Publication,
            current.CleanupAuthorization,
            current.CleanupResult,
            current.CleanupAcknowledgement,
            normalized);
    }

    private static void EnsureBindingMatches(
        AttemptSnapshot current,
        AttemptBinding actual)
    {
        ArgumentNullException.ThrowIfNull(actual, "binding");

        AttemptBinding expected = current.Binding
            ?? throw new InvalidOperationException(
                "An unclaimed attempt has no active binding.");

        if (!string.Equals(expected.NodeId, actual.NodeId, StringComparison.Ordinal))
        {
            throw new InvalidOperationException(
                "nodeId does not match the active attempt binding.");
        }

        if (!string.Equals(
                expected.AttemptHandle,
                actual.AttemptHandle,
                StringComparison.Ordinal))
        {
            throw new InvalidOperationException(
                "attemptHandle does not match the active attempt binding.");
        }

        if (expected.LeaseEpoch != actual.LeaseEpoch)
        {
            throw new InvalidOperationException(
                "leaseEpoch does not match the active attempt binding.");
        }

        if (!string.Equals(
                expected.FencingTokenDigest,
                actual.FencingTokenDigest,
                StringComparison.Ordinal))
        {
            throw new InvalidOperationException(
                "fencingTokenDigest does not match the active attempt binding.");
        }
    }

    private static bool IsAllowedTransition(
        AttemptState current,
        AttemptState next)
    {
        if ((next is AttemptState.FAILED or AttemptState.CANCELLED)
            && IsActive(current))
        {
            return true;
        }

        return (current, next) switch
        {
            (AttemptState.CLAIMED, AttemptState.DOWNLOADING) => true,
            (AttemptState.DOWNLOADING, AttemptState.CONVERTING) => true,
            (AttemptState.CONVERTING, AttemptState.UPLOADING) => true,
            (AttemptState.UPLOADING, AttemptState.AWAITING_PUBLICATION) => true,
            _ => false,
        };
    }

    private static bool IsActive(AttemptState state)
    {
        return state is AttemptState.CLAIMED
            or AttemptState.DOWNLOADING
            or AttemptState.CONVERTING
            or AttemptState.UPLOADING
            or AttemptState.AWAITING_PUBLICATION
            or AttemptState.CLEANUP_ALLOWED;
    }
}
