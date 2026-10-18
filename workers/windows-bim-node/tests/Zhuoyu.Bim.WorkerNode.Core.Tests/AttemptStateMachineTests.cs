using Zhuoyu.Bim.WorkerNode.Core;
using Xunit;

namespace Zhuoyu.Bim.WorkerNode.Core.Tests;

public sealed class AttemptStateMachineTests
{
    [Fact]
    public void AttemptStateContainsTheRequiredLifecyclePhases()
    {
        Assert.Equal(
            new[]
            {
                nameof(AttemptState.UNCLAIMED),
                nameof(AttemptState.CLAIMED),
                nameof(AttemptState.DOWNLOADING),
                nameof(AttemptState.CONVERTING),
                nameof(AttemptState.UPLOADING),
                nameof(AttemptState.AWAITING_PUBLICATION),
                nameof(AttemptState.CLEANUP_ALLOWED),
                nameof(AttemptState.CLEANING),
                nameof(AttemptState.AWAITING_CLEANUP_ACK),
                nameof(AttemptState.COMPLETED),
                nameof(AttemptState.FAILED),
                nameof(AttemptState.CANCELLED),
            },
            Enum.GetNames<AttemptState>());
    }

    [Fact]
    public void CleanupAuthorizationCarriesTheExactPublicationAndArtifactSet()
    {
        DateTimeOffset issuedAt = DateTimeOffset.Parse(
            "2026-08-08T08:00:00Z");
        var authorization = new CleanupAuthorization(
            OpaqueCleanupAuthorizationId('3'),
            OpaqueCleanupCredential('4'),
            ValidBinding(),
            OpaquePublicationId('5'),
            OpaqueBatchHandle('6'),
            new string('7', 64),
            issuedAt,
            issuedAt.AddMinutes(5));

        Assert.Equal(
            OpaqueCleanupAuthorizationId('3'),
            authorization.AuthorizationId);
        Assert.Equal(OpaquePublicationId('5'), authorization.PublicationId);
        Assert.Equal(OpaqueBatchHandle('6'), authorization.BatchHandle);
        Assert.Equal(new string('7', 64), authorization.ArtifactSetDigest);
        Assert.True(authorization.IsValidAt(issuedAt.AddMinutes(1)));
    }

    [Fact]
    public void CleanupAuthorizationDoesNotPrintItsCredential()
    {
        PublicationReceipt publication = ValidPublicationReceipt(ValidBinding());
        CleanupAuthorization authorization = ValidCleanupAuthorization(
            publication.Binding,
            publication);

        string rendered = authorization.ToString();

        Assert.DoesNotContain(
            authorization.Credential,
            rendered,
            StringComparison.Ordinal);
        Assert.Contains("[REDACTED]", rendered, StringComparison.Ordinal);
    }

    [Fact]
    public void CleanupAuthorizationRejectsANonOpaqueAuthorizationId()
    {
        DateTimeOffset issuedAt = DateTimeOffset.Parse(
            "2026-08-08T08:00:00Z");

        ArgumentException error = Assert.Throws<ArgumentException>(
            () => new CleanupAuthorization(
                "cleanup-17",
                OpaqueCleanupCredential('4'),
                ValidBinding(),
                OpaquePublicationId('5'),
                OpaqueBatchHandle('6'),
                new string('7', 64),
                issuedAt,
                issuedAt.AddMinutes(5)));

        Assert.Equal("authorizationId", error.ParamName);
    }

    [Fact]
    public void PublicationReceiptCarriesTheExactReadyIdentity()
    {
        var receipt = new PublicationReceipt(
            ValidBinding(),
            OpaquePublicationId('5'),
            OpaqueBatchHandle('6'),
            new string('7', 64),
            DateTimeOffset.Parse("2026-08-08T08:00:00Z"));

        Assert.Equal(OpaquePublicationId('5'), receipt.PublicationId);
        Assert.Equal(OpaqueBatchHandle('6'), receipt.BatchHandle);
        Assert.Equal(new string('7', 64), receipt.ArtifactSetDigest);
    }

    [Fact]
    public void ServerReadyStoresTheExactPublicationReceipt()
    {
        AttemptBinding binding = ValidBinding();
        AttemptSnapshot snapshot = AwaitingPublication(binding);
        PublicationReceipt receipt = ValidPublicationReceipt(binding);

        snapshot = AttemptStateMachine.ConfirmServerPublicationReady(
            snapshot,
            binding,
            receipt);

        Assert.Same(receipt, snapshot.Publication);
        Assert.True(snapshot.PublicationReady);
    }

    [Fact]
    public void ASecondDifferentReadyReceiptCannotReplaceTheFirstReceipt()
    {
        AttemptBinding binding = ValidBinding();
        PublicationReceipt first = ValidPublicationReceipt(binding);
        AttemptSnapshot snapshot = AttemptStateMachine.ConfirmServerPublicationReady(
            AwaitingPublication(binding),
            binding,
            first);
        var different = new PublicationReceipt(
            binding,
            OpaquePublicationId('a'),
            first.BatchHandle,
            first.ArtifactSetDigest,
            first.PublishedAt);

        InvalidOperationException error = Assert.Throws<InvalidOperationException>(
            () => AttemptStateMachine.ConfirmServerPublicationReady(
                snapshot,
                binding,
                different));

        Assert.Contains("publication", error.Message, StringComparison.OrdinalIgnoreCase);
        Assert.Same(first, snapshot.Publication);
    }

    [Fact]
    public void MatchingCleanupAuthorizationMovesToCleanupAllowed()
    {
        AttemptBinding binding = ValidBinding();
        PublicationReceipt publication = ValidPublicationReceipt(binding);
        AttemptSnapshot snapshot = AttemptStateMachine.ConfirmServerPublicationReady(
            AwaitingPublication(binding),
            binding,
            publication);
        CleanupAuthorization authorization = ValidCleanupAuthorization(
            binding,
            publication);

        snapshot = AttemptStateMachine.ConfirmServerCleanupAuthorized(
            snapshot,
            binding,
            authorization,
            authorization.IssuedAt.AddMinutes(1));

        Assert.Equal(AttemptState.CLEANUP_ALLOWED, snapshot.State);
        Assert.Same(authorization, snapshot.CleanupAuthorization);
    }

    [Fact]
    public void CleanupAuthorizationForAnotherPublicationFailsClosed()
    {
        AttemptBinding binding = ValidBinding();
        PublicationReceipt publication = ValidPublicationReceipt(binding);
        AttemptSnapshot snapshot = AttemptStateMachine.ConfirmServerPublicationReady(
            AwaitingPublication(binding),
            binding,
            publication);
        CleanupAuthorization authorization = ValidCleanupAuthorization(
            binding,
            publication) with
        {
            PublicationId = OpaquePublicationId('a'),
        };

        InvalidOperationException error = Assert.Throws<InvalidOperationException>(
            () => AttemptStateMachine.ConfirmServerCleanupAuthorized(
                snapshot,
                binding,
                authorization,
                authorization.IssuedAt.AddMinutes(1)));

        Assert.Contains("publication", error.Message, StringComparison.OrdinalIgnoreCase);
        Assert.Equal(AttemptState.AWAITING_PUBLICATION, snapshot.State);
    }

    [Fact]
    public void CleanupAllowedCannotAdvanceDirectlyToCompleted()
    {
        AttemptBinding binding = ValidBinding();
        PublicationReceipt publication = ValidPublicationReceipt(binding);
        AttemptSnapshot snapshot = AttemptStateMachine.ConfirmServerPublicationReady(
            AwaitingPublication(binding),
            binding,
            publication);
        CleanupAuthorization authorization = ValidCleanupAuthorization(
            binding,
            publication);
        snapshot = AttemptStateMachine.ConfirmServerCleanupAuthorized(
            snapshot,
            binding,
            authorization,
            authorization.IssuedAt.AddMinutes(1));

        InvalidOperationException error = Assert.Throws<InvalidOperationException>(
            () => AttemptStateMachine.Advance(
                snapshot,
                AttemptState.COMPLETED,
                binding));

        Assert.Contains(
            "COMPLETED",
            error.Message,
            StringComparison.Ordinal);
    }

    [Fact]
    public void BeginLocalCleanupRequiresTheAuthorizationToStillBeValid()
    {
        AttemptBinding binding = ValidBinding();
        PublicationReceipt publication = ValidPublicationReceipt(binding);
        CleanupAuthorization authorization = ValidCleanupAuthorization(
            binding,
            publication);
        AttemptSnapshot snapshot = AuthorizedForCleanup(
            binding,
            publication,
            authorization);

        snapshot = AttemptStateMachine.BeginLocalCleanup(
            snapshot,
            binding,
            authorization.IssuedAt.AddMinutes(2));

        Assert.Equal(AttemptState.CLEANING, snapshot.State);
        Assert.Same(authorization, snapshot.CleanupAuthorization);
    }

    [Fact]
    public void ExpiredCleanupAuthorizationFailsClosedBeforeDelete()
    {
        AttemptBinding binding = ValidBinding();
        PublicationReceipt publication = ValidPublicationReceipt(binding);
        CleanupAuthorization authorization = ValidCleanupAuthorization(
            binding,
            publication);
        AttemptSnapshot snapshot = AuthorizedForCleanup(
            binding,
            publication,
            authorization);

        InvalidOperationException error = Assert.Throws<InvalidOperationException>(
            () => AttemptStateMachine.BeginLocalCleanup(
                snapshot,
                binding,
                authorization.ExpiresAt));

        Assert.Contains("expired", error.Message, StringComparison.OrdinalIgnoreCase);
        Assert.Equal(AttemptState.CLEANUP_ALLOWED, snapshot.State);
    }

    [Fact]
    public void LocalCleanupResultMustBeRecordedBeforeAcknowledgement()
    {
        AttemptBinding binding = ValidBinding();
        PublicationReceipt publication = ValidPublicationReceipt(binding);
        CleanupAuthorization authorization = ValidCleanupAuthorization(
            binding,
            publication);
        AttemptSnapshot snapshot = AttemptStateMachine.BeginLocalCleanup(
            AuthorizedForCleanup(binding, publication, authorization),
            binding,
            authorization.IssuedAt.AddMinutes(2));
        LocalCleanupResult result = ValidLocalCleanupResult(
            binding,
            publication,
            authorization);

        snapshot = AttemptStateMachine.RecordLocalCleanupResult(
            snapshot,
            binding,
            result);

        Assert.Equal(AttemptState.AWAITING_CLEANUP_ACK, snapshot.State);
        Assert.Same(result, snapshot.CleanupResult);
    }

    [Fact]
    public void CleanupAcknowledgementRequestIsRegisteredBeforeItIsSent()
    {
        AttemptBinding binding = ValidBinding();
        PublicationReceipt publication = ValidPublicationReceipt(binding);
        CleanupAuthorization authorization = ValidCleanupAuthorization(
            binding,
            publication);
        LocalCleanupResult result = ValidLocalCleanupResult(
            binding,
            publication,
            authorization);
        AttemptSnapshot awaiting = AttemptStateMachine.RecordLocalCleanupResult(
            AttemptStateMachine.BeginLocalCleanup(
                AuthorizedForCleanup(binding, publication, authorization),
                binding,
                authorization.IssuedAt.AddMinutes(2)),
            binding,
            result);
        string requestId = OpaqueRequestId('a');

        AttemptSnapshot registered =
            AttemptStateMachine.RegisterCleanupAcknowledgementRequest(
                awaiting,
                binding,
                requestId);

        Assert.Equal(requestId, registered.CleanupAcknowledgementRequestId);
        Assert.Equal(AttemptState.AWAITING_CLEANUP_ACK, registered.State);
    }

    [Fact]
    public void RepeatedMatchingLocalCleanupResultIsIdempotent()
    {
        AttemptBinding binding = ValidBinding();
        PublicationReceipt publication = ValidPublicationReceipt(binding);
        CleanupAuthorization authorization = ValidCleanupAuthorization(
            binding,
            publication);
        LocalCleanupResult result = ValidLocalCleanupResult(
            binding,
            publication,
            authorization);
        AttemptSnapshot cleaning = AttemptStateMachine.BeginLocalCleanup(
            AuthorizedForCleanup(binding, publication, authorization),
            binding,
            authorization.IssuedAt.AddMinutes(2));
        AttemptSnapshot recorded = AttemptStateMachine.RecordLocalCleanupResult(
            cleaning,
            binding,
            result);

        AttemptSnapshot repeated = AttemptStateMachine.RecordLocalCleanupResult(
            recorded,
            binding,
            result);

        Assert.Same(recorded, repeated);
    }

    [Fact]
    public void LocalCleanupResultRejectsAnUnknownOutcome()
    {
        AttemptBinding binding = ValidBinding();
        PublicationReceipt publication = ValidPublicationReceipt(binding);
        CleanupAuthorization authorization = ValidCleanupAuthorization(
            binding,
            publication);

        ArgumentOutOfRangeException error = Assert.Throws<ArgumentOutOfRangeException>(
            () => new LocalCleanupResult(
                authorization.AuthorizationId,
                binding,
                publication.PublicationId,
                publication.BatchHandle,
                publication.ArtifactSetDigest,
                (LocalCleanupOutcome)999,
                authorization.IssuedAt.AddMinutes(3),
                new string('8', 64)));

        Assert.Equal("outcome", error.ParamName);
    }

    [Fact]
    public void MatchingServerCleanupAcknowledgementCompletesTheAttempt()
    {
        AttemptBinding binding = ValidBinding();
        PublicationReceipt publication = ValidPublicationReceipt(binding);
        CleanupAuthorization authorization = ValidCleanupAuthorization(
            binding,
            publication);
        LocalCleanupResult result = ValidLocalCleanupResult(
            binding,
            publication,
            authorization);
        AttemptSnapshot snapshot = RegisterCleanupAcknowledgementRequest(
            AttemptStateMachine.RecordLocalCleanupResult(
                AttemptStateMachine.BeginLocalCleanup(
                    AuthorizedForCleanup(binding, publication, authorization),
                    binding,
                    authorization.IssuedAt.AddMinutes(2)),
                binding,
                result),
            binding);
        CleanupAcknowledgement acknowledgement = ValidCleanupAcknowledgement(
            binding,
            publication,
            authorization,
            result);

        snapshot = AttemptStateMachine.ConfirmServerCleanupAcknowledged(
            snapshot,
            binding,
            acknowledgement);

        Assert.Equal(AttemptState.COMPLETED, snapshot.State);
        Assert.Same(acknowledgement, snapshot.CleanupAcknowledgement);
    }

    [Fact]
    public void StructurallyVerifiedServerResponseCompletesTheAttempt()
    {
        AttemptBinding binding = ValidBinding();
        PublicationReceipt publication = ValidPublicationReceipt(binding);
        CleanupAuthorization authorization = ValidCleanupAuthorization(
            binding,
            publication);
        LocalCleanupResult result = ValidLocalCleanupResult(
            binding,
            publication,
            authorization);
        string requestId = OpaqueRequestId('a');
        AttemptSnapshot awaiting = AttemptStateMachine.RegisterCleanupAcknowledgementRequest(
            AttemptStateMachine.RecordLocalCleanupResult(
                AttemptStateMachine.BeginLocalCleanup(
                    AuthorizedForCleanup(binding, publication, authorization),
                    binding,
                    authorization.IssuedAt.AddMinutes(2)),
                binding,
                result),
            binding,
            requestId);
        var request = new CleanupAcknowledgementRequestEvidence(
            requestId,
            binding,
            authorization.AuthorizationId,
            publication.PublicationId,
            publication.BatchHandle,
            publication.ArtifactSetDigest,
            result.Outcome,
            result.EvidenceDigest,
            result.CompletedAt);
        var response = new CleanupAcknowledgementResponseEvidence(
            requestId,
            authorization.AuthorizationId,
            OpaqueCleanupAcknowledgementId('9'),
            ServerCleanupOutcome.DELETED,
            result.CompletedAt.AddSeconds(1));

        CleanupAcknowledgement acknowledgement =
            CleanupAcknowledgementVerifier.Verify(
                awaiting,
                binding,
                request,
                response);
        AttemptSnapshot completed =
            AttemptStateMachine.ConfirmServerCleanupAcknowledged(
                awaiting,
                binding,
                acknowledgement);

        Assert.Equal(AttemptState.COMPLETED, completed.State);
        Assert.Same(acknowledgement, completed.CleanupAcknowledgement);
    }

    [Fact]
    public void CleanupAcknowledgementCannotCompleteWithoutARegisteredRequest()
    {
        AttemptBinding binding = ValidBinding();
        PublicationReceipt publication = ValidPublicationReceipt(binding);
        CleanupAuthorization authorization = ValidCleanupAuthorization(
            binding,
            publication);
        LocalCleanupResult result = ValidLocalCleanupResult(
            binding,
            publication,
            authorization);
        AttemptSnapshot awaiting = AttemptStateMachine.RecordLocalCleanupResult(
            AttemptStateMachine.BeginLocalCleanup(
                AuthorizedForCleanup(binding, publication, authorization),
                binding,
                authorization.IssuedAt.AddMinutes(2)),
            binding,
            result);
        CleanupAcknowledgement acknowledgement = ValidCleanupAcknowledgement(
            binding,
            publication,
            authorization,
            result);

        InvalidOperationException error = Assert.Throws<InvalidOperationException>(
            () => AttemptStateMachine.ConfirmServerCleanupAcknowledged(
                awaiting,
                binding,
                acknowledgement));

        Assert.Contains("request", error.Message, StringComparison.OrdinalIgnoreCase);
        Assert.Equal(AttemptState.AWAITING_CLEANUP_ACK, awaiting.State);
    }

    [Fact]
    public void RepeatedMatchingCleanupAcknowledgementIsIdempotent()
    {
        AttemptBinding binding = ValidBinding();
        PublicationReceipt publication = ValidPublicationReceipt(binding);
        CleanupAuthorization authorization = ValidCleanupAuthorization(
            binding,
            publication);
        LocalCleanupResult result = ValidLocalCleanupResult(
            binding,
            publication,
            authorization);
        CleanupAcknowledgement acknowledgement = ValidCleanupAcknowledgement(
            binding,
            publication,
            authorization,
            result);
        AttemptSnapshot awaiting = RegisterCleanupAcknowledgementRequest(
            AttemptStateMachine.RecordLocalCleanupResult(
                AttemptStateMachine.BeginLocalCleanup(
                    AuthorizedForCleanup(binding, publication, authorization),
                    binding,
                    authorization.IssuedAt.AddMinutes(2)),
                binding,
                result),
            binding);
        AttemptSnapshot completed =
            AttemptStateMachine.ConfirmServerCleanupAcknowledged(
                awaiting,
                binding,
                acknowledgement);

        AttemptSnapshot repeated =
            AttemptStateMachine.ConfirmServerCleanupAcknowledged(
                completed,
                binding,
                acknowledgement);

        Assert.Same(completed, repeated);
    }

    [Fact]
    public void CleanupAcknowledgementAcceptsBoundedCrossMachineClockSkew()
    {
        AttemptBinding binding = ValidBinding();
        PublicationReceipt publication = ValidPublicationReceipt(binding);
        CleanupAuthorization authorization = ValidCleanupAuthorization(
            binding,
            publication);
        LocalCleanupResult result = ValidLocalCleanupResult(
            binding,
            publication,
            authorization);
        AttemptSnapshot awaiting = RegisterCleanupAcknowledgementRequest(
            AttemptStateMachine.RecordLocalCleanupResult(
                AttemptStateMachine.BeginLocalCleanup(
                    AuthorizedForCleanup(binding, publication, authorization),
                    binding,
                    authorization.IssuedAt.AddMinutes(2)),
                binding,
                result),
            binding);
        var acknowledgement = new CleanupAcknowledgement(
            OpaqueCleanupAcknowledgementId('9'),
            OpaqueRequestId('a'),
            authorization.AuthorizationId,
            binding,
            publication.PublicationId,
            publication.BatchHandle,
            publication.ArtifactSetDigest,
            result.EvidenceDigest,
            result.CompletedAt.AddMilliseconds(-250));

        AttemptSnapshot completed =
            AttemptStateMachine.ConfirmServerCleanupAcknowledged(
                awaiting,
                binding,
                acknowledgement);

        Assert.Equal(AttemptState.COMPLETED, completed.State);
        Assert.Equal(acknowledgement, completed.CleanupAcknowledgement);
    }

    [Fact]
    public void AcknowledgementForAnotherCleanupResultFailsClosed()
    {
        AttemptBinding binding = ValidBinding();
        PublicationReceipt publication = ValidPublicationReceipt(binding);
        CleanupAuthorization authorization = ValidCleanupAuthorization(
            binding,
            publication);
        LocalCleanupResult result = ValidLocalCleanupResult(
            binding,
            publication,
            authorization);
        AttemptSnapshot snapshot = RegisterCleanupAcknowledgementRequest(
            AttemptStateMachine.RecordLocalCleanupResult(
                AttemptStateMachine.BeginLocalCleanup(
                    AuthorizedForCleanup(binding, publication, authorization),
                    binding,
                    authorization.IssuedAt.AddMinutes(2)),
                binding,
                result),
            binding);
        var acknowledgement = new CleanupAcknowledgement(
            OpaqueCleanupAcknowledgementId('9'),
            OpaqueRequestId('a'),
            authorization.AuthorizationId,
            binding,
            publication.PublicationId,
            publication.BatchHandle,
            publication.ArtifactSetDigest,
            new string('a', 64),
            result.CompletedAt.AddSeconds(1));

        InvalidOperationException error = Assert.Throws<InvalidOperationException>(
            () => AttemptStateMachine.ConfirmServerCleanupAcknowledged(
                snapshot,
                binding,
                acknowledgement));

        Assert.Contains("local result", error.Message, StringComparison.OrdinalIgnoreCase);
        Assert.Equal(AttemptState.AWAITING_CLEANUP_ACK, snapshot.State);
    }

    [Fact]
    public void ClaimBindsTheAttemptToNodeLeaseAndFence()
    {
        AttemptBinding binding = ValidBinding();

        AttemptSnapshot claimed = AttemptStateMachine.Claim(
            AttemptSnapshot.Unclaimed,
            binding);

        Assert.Equal(AttemptState.CLAIMED, claimed.State);
        Assert.Equal(binding, claimed.Binding);
        Assert.False(claimed.PublicationReady);
    }

    [Fact]
    public void AdvanceFollowsTheWorkPipelineUntilPublicationWait()
    {
        AttemptBinding binding = ValidBinding();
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

        Assert.Equal(AttemptState.AWAITING_PUBLICATION, snapshot.State);
        Assert.Equal(binding, snapshot.Binding);
    }

    [Fact]
    public void AdvanceRejectsSkippingARequiredWorkPhase()
    {
        AttemptBinding binding = ValidBinding();
        AttemptSnapshot claimed = AttemptStateMachine.Claim(
            AttemptSnapshot.Unclaimed,
            binding);

        InvalidOperationException error = Assert.Throws<InvalidOperationException>(
            () => AttemptStateMachine.Advance(
                claimed,
                AttemptState.CONVERTING,
                binding));

        Assert.Contains("CLAIMED", error.Message, StringComparison.Ordinal);
        Assert.Contains("CONVERTING", error.Message, StringComparison.Ordinal);
    }

    [Fact]
    public void AdvanceRejectsACommandFromAnotherNode()
    {
        AttemptBinding binding = ValidBinding();
        AttemptSnapshot claimed = AttemptStateMachine.Claim(
            AttemptSnapshot.Unclaimed,
            binding);
        AttemptBinding otherNode = binding with
        {
            NodeId = OpaqueNodeId('f'),
        };

        InvalidOperationException error = Assert.Throws<InvalidOperationException>(
            () => AttemptStateMachine.Advance(
                claimed,
                AttemptState.DOWNLOADING,
                otherNode));

        Assert.Contains("nodeId", error.Message, StringComparison.Ordinal);
    }

    [Fact]
    public void AdvanceRejectsACommandForAnotherAttempt()
    {
        AttemptBinding binding = ValidBinding();
        AttemptSnapshot claimed = AttemptStateMachine.Claim(
            AttemptSnapshot.Unclaimed,
            binding);
        AttemptBinding otherAttempt = binding with
        {
            AttemptHandle = OpaqueAttemptHandle('f'),
        };

        InvalidOperationException error = Assert.Throws<InvalidOperationException>(
            () => AttemptStateMachine.Advance(
                claimed,
                AttemptState.DOWNLOADING,
                otherAttempt));

        Assert.Contains("attemptHandle", error.Message, StringComparison.Ordinal);
    }

    [Fact]
    public void AdvanceRejectsAnOlderLeaseEpoch()
    {
        AttemptBinding binding = ValidBinding();
        AttemptSnapshot claimed = AttemptStateMachine.Claim(
            AttemptSnapshot.Unclaimed,
            binding);
        AttemptBinding staleLease = binding with
        {
            LeaseEpoch = 6,
        };

        InvalidOperationException error = Assert.Throws<InvalidOperationException>(
            () => AttemptStateMachine.Advance(
                claimed,
                AttemptState.DOWNLOADING,
                staleLease));

        Assert.Contains("leaseEpoch", error.Message, StringComparison.Ordinal);
    }

    [Fact]
    public void AdvanceRejectsAStaleFencingTokenDigest()
    {
        AttemptBinding binding = ValidBinding();
        AttemptSnapshot claimed = AttemptStateMachine.Claim(
            AttemptSnapshot.Unclaimed,
            binding);
        AttemptBinding staleFence = binding with
        {
            FencingTokenDigest = new string('b', 64),
        };

        InvalidOperationException error = Assert.Throws<InvalidOperationException>(
            () => AttemptStateMachine.Advance(
                claimed,
                AttemptState.DOWNLOADING,
                staleFence));

        Assert.Contains(
            "fencingTokenDigest",
            error.Message,
            StringComparison.Ordinal);
    }

    [Fact]
    public void CompletionRequiresReadyAuthorizationCleanupAndAcknowledgement()
    {
        AttemptBinding binding = ValidBinding();
        PublicationReceipt publication = ValidPublicationReceipt(binding);
        CleanupAuthorization authorization = ValidCleanupAuthorization(
            binding,
            publication);
        LocalCleanupResult result = ValidLocalCleanupResult(
            binding,
            publication,
            authorization);
        CleanupAcknowledgement acknowledgement = ValidCleanupAcknowledgement(
            binding,
            publication,
            authorization,
            result);

        AttemptSnapshot snapshot = RegisterCleanupAcknowledgementRequest(
            AttemptStateMachine.RecordLocalCleanupResult(
                AttemptStateMachine.BeginLocalCleanup(
                    AuthorizedForCleanup(binding, publication, authorization),
                    binding,
                    authorization.IssuedAt.AddMinutes(2)),
                binding,
                result),
            binding);
        snapshot = AttemptStateMachine.ConfirmServerCleanupAcknowledged(
            snapshot,
            binding,
            acknowledgement);

        Assert.True(snapshot.PublicationReady);
        Assert.True(snapshot.CleanupAuthorized);
        Assert.Same(result, snapshot.CleanupResult);
        Assert.Same(acknowledgement, snapshot.CleanupAcknowledgement);
        Assert.Equal(AttemptState.COMPLETED, snapshot.State);
    }

    [Theory]
    [InlineData(AttemptState.FAILED)]
    [InlineData(AttemptState.CANCELLED)]
    public void TerminalCleanupAcknowledgementCompletesTheDurableAttempt(
        AttemptState terminalState)
    {
        AttemptBinding binding = ValidBinding();
        AttemptSnapshot terminal = AttemptStateMachine.Advance(
            AttemptStateMachine.Claim(AttemptSnapshot.Unclaimed, binding),
            terminalState,
            binding);
        TerminalCleanupCompletion completion = ValidTerminalCleanupCompletion(
            terminalState,
            binding);

        AttemptSnapshot completed =
            AttemptStateMachine.ConfirmTerminalCleanupAcknowledged(
                terminal,
                binding,
                completion);

        Assert.Equal(AttemptState.COMPLETED, completed.State);
        Assert.Equal(binding, completed.Binding);
        Assert.Same(
            completed,
            AttemptStateMachine.ConfirmTerminalCleanupAcknowledged(
                completed,
                binding,
                completion));
    }

    [Fact]
    public void TerminalCleanupAcknowledgementRejectsANonterminalAttempt()
    {
        AttemptBinding binding = ValidBinding();
        AttemptSnapshot claimed = AttemptStateMachine.Claim(
            AttemptSnapshot.Unclaimed,
            binding);

        Assert.Throws<InvalidOperationException>(() =>
            AttemptStateMachine.ConfirmTerminalCleanupAcknowledged(
                claimed,
                binding,
                ValidTerminalCleanupCompletion(
                    AttemptState.FAILED,
                    binding)));
    }

    [Fact]
    public void TerminalCleanupCompletionAllowsBoundedCrossMachineClockSkew()
    {
        AttemptBinding binding = ValidBinding();
        DateTimeOffset completedAt = DateTimeOffset.Parse(
            "2026-08-08T08:00:02Z");

        var completion = new TerminalCleanupCompletion(
            AttemptState.FAILED,
            binding,
            "bimjob_" + new string('b', 64),
            "bimattemptcleanupauth_" + new string('c', 64),
            new string('d', 64),
            OpaqueRequestId('e'),
            "bimattemptcleanupack_" + new string('f', 64),
            WorkerCleanupOutcome.DELETED,
            new string('1', 64),
            new string('2', 64),
            completedAt,
            completedAt.AddMilliseconds(-900));

        Assert.Equal(completedAt.AddMilliseconds(-900), completion.AcceptedAt);
    }

    [Fact]
    public void TerminalCleanupCompletionRejectsExcessiveClockSkew()
    {
        AttemptBinding binding = ValidBinding();
        DateTimeOffset completedAt = DateTimeOffset.Parse(
            "2026-08-08T08:00:02Z");

        Assert.Throws<ArgumentException>(() => new TerminalCleanupCompletion(
            AttemptState.FAILED,
            binding,
            "bimjob_" + new string('b', 64),
            "bimattemptcleanupauth_" + new string('c', 64),
            new string('d', 64),
            OpaqueRequestId('e'),
            "bimattemptcleanupack_" + new string('f', 64),
            WorkerCleanupOutcome.DELETED,
            new string('1', 64),
            new string('2', 64),
            completedAt,
            completedAt.AddSeconds(-6)));
    }

    [Fact]
    public void CleanupIsRejectedBeforeServerPublicationIsReady()
    {
        AttemptBinding binding = ValidBinding();
        AttemptSnapshot snapshot = AwaitingPublication(binding);
        PublicationReceipt publication = ValidPublicationReceipt(binding);
        CleanupAuthorization authorization = ValidCleanupAuthorization(
            binding,
            publication);

        InvalidOperationException error = Assert.Throws<InvalidOperationException>(
            () => AttemptStateMachine.ConfirmServerCleanupAuthorized(
                snapshot,
                binding,
                authorization,
                authorization.IssuedAt.AddMinutes(1)));

        Assert.Contains("READY", error.Message, StringComparison.Ordinal);
    }

    [Fact]
    public void PublicationReadyAloneDoesNotAuthorizeCleanup()
    {
        AttemptBinding binding = ValidBinding();
        AttemptSnapshot snapshot = AwaitingPublication(binding);
        PublicationReceipt publication = ValidPublicationReceipt(binding);
        snapshot = AttemptStateMachine.ConfirmServerPublicationReady(
            snapshot,
            binding,
            publication);

        InvalidOperationException error = Assert.Throws<InvalidOperationException>(
            () => AttemptStateMachine.BeginLocalCleanup(
                snapshot,
                binding,
                publication.PublishedAt.AddMinutes(1)));

        Assert.Contains("CLEANUP_ALLOWED", error.Message, StringComparison.Ordinal);
    }

    [Fact]
    public void CleanupAuthorizationIsRejectedBeforePublicationReady()
    {
        AttemptBinding binding = ValidBinding();
        AttemptSnapshot snapshot = AwaitingPublication(binding);
        PublicationReceipt publication = ValidPublicationReceipt(binding);
        CleanupAuthorization authorization = ValidCleanupAuthorization(
            binding,
            publication);

        InvalidOperationException error = Assert.Throws<InvalidOperationException>(
            () => AttemptStateMachine.ConfirmServerCleanupAuthorized(
                snapshot,
                binding,
                authorization,
                authorization.IssuedAt.AddMinutes(1)));

        Assert.Contains("READY", error.Message, StringComparison.Ordinal);
    }

    [Fact]
    public void CleanupAuthorizationRejectsAnotherAttemptBinding()
    {
        AttemptBinding binding = ValidBinding();
        AttemptSnapshot snapshot = AwaitingPublication(binding);
        PublicationReceipt publication = ValidPublicationReceipt(binding);
        snapshot = AttemptStateMachine.ConfirmServerPublicationReady(
            snapshot,
            binding,
            publication);
        AttemptBinding otherAttempt = binding with
        {
            AttemptHandle = OpaqueAttemptHandle('f'),
        };
        CleanupAuthorization authorization = ValidCleanupAuthorization(
            otherAttempt,
            new PublicationReceipt(
                otherAttempt,
                publication.PublicationId,
                publication.BatchHandle,
                publication.ArtifactSetDigest,
                publication.PublishedAt));

        InvalidOperationException error = Assert.Throws<InvalidOperationException>(
            () => AttemptStateMachine.ConfirmServerCleanupAuthorized(
                snapshot,
                otherAttempt,
                authorization,
                authorization.IssuedAt.AddMinutes(1)));

        Assert.Contains("attemptHandle", error.Message, StringComparison.Ordinal);
    }

    [Fact]
    public void RepeatedCleanupAuthorizationIsIdempotent()
    {
        AttemptBinding binding = ValidBinding();
        AttemptSnapshot snapshot = AwaitingPublication(binding);
        PublicationReceipt publication = ValidPublicationReceipt(binding);
        snapshot = AttemptStateMachine.ConfirmServerPublicationReady(
            snapshot,
            binding,
            publication);
        CleanupAuthorization authorization = ValidCleanupAuthorization(
            binding,
            publication);

        AttemptSnapshot first = AttemptStateMachine.ConfirmServerCleanupAuthorized(
            snapshot,
            binding,
            authorization,
            authorization.IssuedAt.AddMinutes(1));
        AttemptSnapshot repeated = AttemptStateMachine.ConfirmServerCleanupAuthorized(
            first,
            binding,
            authorization,
            authorization.IssuedAt.AddMinutes(2));

        Assert.Same(first, repeated);
        Assert.True(repeated.CleanupAuthorized);
    }

    [Fact]
    public void ServerReadyCannotBeConfirmedBeforePublicationWait()
    {
        AttemptBinding binding = ValidBinding();
        AttemptSnapshot claimed = AttemptStateMachine.Claim(
            AttemptSnapshot.Unclaimed,
            binding);

        InvalidOperationException error = Assert.Throws<InvalidOperationException>(
            () => AttemptStateMachine.ConfirmServerPublicationReady(
                claimed,
                binding,
                ValidPublicationReceipt(binding)));

        Assert.Contains(
            "AWAITING_PUBLICATION",
            error.Message,
            StringComparison.Ordinal);
    }

    [Fact]
    public void ClaimRejectsReplacingAnActiveAttemptBinding()
    {
        AttemptBinding binding = ValidBinding();
        AttemptSnapshot claimed = AttemptStateMachine.Claim(
            AttemptSnapshot.Unclaimed,
            binding);
        AttemptBinding replacement = binding with
        {
            LeaseEpoch = 8,
            FencingTokenDigest = new string('b', 64),
        };

        InvalidOperationException error = Assert.Throws<InvalidOperationException>(
            () => AttemptStateMachine.Claim(claimed, replacement));

        Assert.Contains("UNCLAIMED", error.Message, StringComparison.Ordinal);
    }

    [Fact]
    public void FailedIsATerminalState()
    {
        AttemptBinding binding = ValidBinding();
        AttemptSnapshot claimed = AttemptStateMachine.Claim(
            AttemptSnapshot.Unclaimed,
            binding);

        AttemptSnapshot failed = AttemptStateMachine.Advance(
            claimed,
            AttemptState.FAILED,
            binding);

        Assert.Equal(AttemptState.FAILED, failed.State);
        Assert.Throws<InvalidOperationException>(
            () => AttemptStateMachine.Advance(
                failed,
                AttemptState.DOWNLOADING,
                binding));
    }

    [Fact]
    public void CancelledIsATerminalState()
    {
        AttemptBinding binding = ValidBinding();
        AttemptSnapshot claimed = AttemptStateMachine.Claim(
            AttemptSnapshot.Unclaimed,
            binding);

        AttemptSnapshot cancelled = AttemptStateMachine.Advance(
            claimed,
            AttemptState.CANCELLED,
            binding);

        Assert.Equal(AttemptState.CANCELLED, cancelled.State);
        Assert.Throws<InvalidOperationException>(
            () => AttemptStateMachine.Advance(
                cancelled,
                AttemptState.DOWNLOADING,
                binding));
    }

    [Fact]
    public void AttemptBindingRejectsANonPositiveLeaseEpoch()
    {
        ArgumentOutOfRangeException error = Assert.Throws<ArgumentOutOfRangeException>(
            () => new AttemptBinding(
                OpaqueNodeId('1'),
                OpaqueAttemptHandle('2'),
                0,
                new string('a', 64)));

        Assert.Equal("leaseEpoch", error.ParamName);
    }

    [Fact]
    public void AttemptBindingRejectsAMalformedFencingTokenDigest()
    {
        ArgumentException error = Assert.Throws<ArgumentException>(
            () => new AttemptBinding(
                OpaqueNodeId('1'),
                OpaqueAttemptHandle('2'),
                7,
                new string('A', 64)));

        Assert.Equal("fencingTokenDigest", error.ParamName);
    }

    [Fact]
    public void AttemptBindingRejectsAStoragePathAsNodeIdentity()
    {
        ArgumentException error = Assert.Throws<ArgumentException>(
            () => new AttemptBinding(
                "C:\\bim-worker\\attempt-01",
                OpaqueAttemptHandle('2'),
                7,
                new string('a', 64)));

        Assert.Equal("nodeId", error.ParamName);
    }

    [Fact]
    public void AttemptBindingRejectsAnEmptyAttemptHandle()
    {
        ArgumentException error = Assert.Throws<ArgumentException>(
            () => new AttemptBinding(
                OpaqueNodeId('1'),
                " ",
                7,
                new string('a', 64)));

        Assert.Equal("attemptHandle", error.ParamName);
    }

    [Fact]
    public void WithExpressionCannotBypassBindingValidation()
    {
        var binding = new AttemptBinding(
            OpaqueNodeId('1'),
            OpaqueAttemptHandle('2'),
            7,
            new string('a', 64));

        Assert.Throws<ArgumentException>(
            () => _ = binding with
            {
                FencingTokenDigest = "not-a-sha256",
            });
    }

    [Fact]
    public void ClaimRejectsAMissingBinding()
    {
        ArgumentNullException error = Assert.Throws<ArgumentNullException>(
            () => AttemptStateMachine.Claim(
                AttemptSnapshot.Unclaimed,
                null!));

        Assert.Equal("binding", error.ParamName);
    }

    [Fact]
    public void AdvanceRejectsAMissingBinding()
    {
        AttemptSnapshot claimed = AttemptStateMachine.Claim(
            AttemptSnapshot.Unclaimed,
            ValidBinding());

        ArgumentNullException error = Assert.Throws<ArgumentNullException>(
            () => AttemptStateMachine.Advance(
                claimed,
                AttemptState.DOWNLOADING,
                null!));

        Assert.Equal("binding", error.ParamName);
    }

    [Fact]
    public void AttemptBindingRejectsAShortNodeId()
    {
        ArgumentException error = Assert.Throws<ArgumentException>(
            () => new AttemptBinding(
                "bimnode_0123456789abcdef",
                OpaqueAttemptHandle('2'),
                7,
                new string('a', 64)));

        Assert.Equal("nodeId", error.ParamName);
    }

    [Fact]
    public void AttemptBindingUsesTheFrozenAttemptHandleName()
    {
        AttemptBinding binding = ValidBinding();

        Assert.Equal(OpaqueAttemptHandle('2'), binding.AttemptHandle);
    }

    [Fact]
    public void AttemptBindingRejectsNonOpaqueAttemptHandles()
    {
        string[] invalidHandles =
        {
            "bimattempt_0123456789abcdef",
            "bimattempt_" + new string('A', 64),
            "project_505",
            "https://datahub.invalid/attempt/7",
            "C:\\bim-worker\\attempt-7",
            "/var/tmp/bim-worker/attempt-7",
            OpaqueAttemptHandle('3') + "\r\n",
        };

        foreach (string invalidHandle in invalidHandles)
        {
            ArgumentException error = Assert.Throws<ArgumentException>(
                () => new AttemptBinding(
                    OpaqueNodeId('1'),
                    invalidHandle,
                    7,
                    new string('a', 64)));

            Assert.Equal("attemptHandle", error.ParamName);
        }
    }

    private static AttemptBinding ValidBinding()
    {
        return new AttemptBinding(
            OpaqueNodeId('1'),
            OpaqueAttemptHandle('2'),
            7,
            new string('a', 64));
    }

    private static AttemptSnapshot AwaitingPublication(AttemptBinding binding)
    {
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

        return snapshot;
    }

    private static PublicationReceipt ValidPublicationReceipt(
        AttemptBinding binding)
    {
        return new PublicationReceipt(
            binding,
            OpaquePublicationId('5'),
            OpaqueBatchHandle('6'),
            new string('7', 64),
            DateTimeOffset.Parse("2026-08-08T08:00:00Z"));
    }

    private static CleanupAuthorization ValidCleanupAuthorization(
        AttemptBinding binding,
        PublicationReceipt publication)
    {
        DateTimeOffset issuedAt = publication.PublishedAt.AddMinutes(1);
        return new CleanupAuthorization(
            OpaqueCleanupAuthorizationId('3'),
            OpaqueCleanupCredential('4'),
            binding,
            publication.PublicationId,
            publication.BatchHandle,
            publication.ArtifactSetDigest,
            issuedAt,
            issuedAt.AddMinutes(5));
    }

    private static AttemptSnapshot AuthorizedForCleanup(
        AttemptBinding binding,
        PublicationReceipt publication,
        CleanupAuthorization authorization)
    {
        AttemptSnapshot snapshot = AttemptStateMachine.ConfirmServerPublicationReady(
            AwaitingPublication(binding),
            binding,
            publication);
        return AttemptStateMachine.ConfirmServerCleanupAuthorized(
            snapshot,
            binding,
            authorization,
            authorization.IssuedAt.AddMinutes(1));
    }

    private static LocalCleanupResult ValidLocalCleanupResult(
        AttemptBinding binding,
        PublicationReceipt publication,
        CleanupAuthorization authorization)
    {
        return new LocalCleanupResult(
            authorization.AuthorizationId,
            binding,
            publication.PublicationId,
            publication.BatchHandle,
            publication.ArtifactSetDigest,
            LocalCleanupOutcome.DELETED,
            authorization.IssuedAt.AddMinutes(3),
            new string('8', 64));
    }

    private static CleanupAcknowledgement ValidCleanupAcknowledgement(
        AttemptBinding binding,
        PublicationReceipt publication,
        CleanupAuthorization authorization,
        LocalCleanupResult result)
    {
        return new CleanupAcknowledgement(
            OpaqueCleanupAcknowledgementId('9'),
            OpaqueRequestId('a'),
            authorization.AuthorizationId,
            binding,
            publication.PublicationId,
            publication.BatchHandle,
            publication.ArtifactSetDigest,
            result.EvidenceDigest,
            result.CompletedAt.AddSeconds(1));
    }

    private static TerminalCleanupCompletion ValidTerminalCleanupCompletion(
        AttemptState terminalState,
        AttemptBinding binding)
    {
        DateTimeOffset completedAt = DateTimeOffset.Parse(
            "2026-08-08T08:00:02Z");
        return new TerminalCleanupCompletion(
            terminalState,
            binding,
            "bimjob_" + new string('b', 64),
            "bimattemptcleanupauth_" + new string('c', 64),
            new string('d', 64),
            OpaqueRequestId('e'),
            "bimattemptcleanupack_" + new string('f', 64),
            WorkerCleanupOutcome.DELETED,
            new string('1', 64),
            new string('2', 64),
            completedAt,
            completedAt.AddSeconds(1));
    }

    private static AttemptSnapshot RegisterCleanupAcknowledgementRequest(
        AttemptSnapshot snapshot,
        AttemptBinding binding)
    {
        return AttemptStateMachine.RegisterCleanupAcknowledgementRequest(
            snapshot,
            binding,
            OpaqueRequestId('a'));
    }

    private static string OpaqueNodeId(char value)
    {
        return "bimnode_" + new string(value, 64);
    }

    private static string OpaqueAttemptHandle(char value)
    {
        return "bimattempt_" + new string(value, 64);
    }

    private static string OpaqueCleanupAuthorizationId(char value)
    {
        return "bimcleanupauth_" + new string(value, 64);
    }

    private static string OpaqueCleanupCredential(char value)
    {
        return "bimcleanup_" + new string(value, 64);
    }

    private static string OpaqueCleanupAcknowledgementId(char value)
    {
        return "bimcleanupack_" + new string(value, 64);
    }

    private static string OpaqueRequestId(char value)
    {
        return "bimrequest_" + new string(value, 64);
    }

    private static string OpaquePublicationId(char value)
    {
        return "bimpublication_" + new string(value, 64);
    }

    private static string OpaqueBatchHandle(char value)
    {
        return "bimbatch_" + new string(value, 64);
    }
}
