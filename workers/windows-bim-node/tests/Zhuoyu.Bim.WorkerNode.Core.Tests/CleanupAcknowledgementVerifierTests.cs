using Zhuoyu.Bim.WorkerNode.Core;
using Xunit;

namespace Zhuoyu.Bim.WorkerNode.Core.Tests;

public sealed class CleanupAcknowledgementVerifierTests
{
    [Fact]
    public void CleanupEvidenceAndVerifierAreInternalTrustedBoundaryTypes()
    {
        Assert.False(typeof(CleanupAcknowledgementRequestEvidence).IsPublic);
        Assert.False(typeof(CleanupAcknowledgementResponseEvidence).IsPublic);
        Assert.False(typeof(CleanupAcknowledgementVerifier).IsPublic);
    }

    [Fact]
    public void BareCleanupAcknowledgementCannotBeConstructedPublicly()
    {
        Assert.Empty(
            typeof(CleanupAcknowledgement).GetConstructors(
                System.Reflection.BindingFlags.Public
                    | System.Reflection.BindingFlags.Instance));
    }

    [Fact]
    public void FailedServerResponseCannotCompleteTheAttempt()
    {
        VerificationFixture fixture = CreateFixture();
        var failed = new CleanupAcknowledgementResponseEvidence(
            fixture.Request.RequestId,
            fixture.Request.AuthorizationId,
            Opaque("bimcleanupack_", '9'),
            ServerCleanupOutcome.FAILED,
            fixture.Request.CompletedAt.AddSeconds(1));

        InvalidOperationException error = Assert.Throws<InvalidOperationException>(
            () => CleanupAcknowledgementVerifier.Verify(
                fixture.Snapshot,
                fixture.Binding,
                fixture.Request,
                failed));

        Assert.Contains("sent request", error.Message, StringComparison.OrdinalIgnoreCase);
        Assert.Equal(AttemptState.AWAITING_CLEANUP_ACK, fixture.Snapshot.State);
    }

    [Fact]
    public void ResponseForAnotherRequestCannotCompleteTheAttempt()
    {
        VerificationFixture fixture = CreateFixture();
        var wrongRequest = new CleanupAcknowledgementResponseEvidence(
            Opaque("bimrequest_", 'b'),
            fixture.Request.AuthorizationId,
            Opaque("bimcleanupack_", '9'),
            ServerCleanupOutcome.DELETED,
            fixture.Request.CompletedAt.AddSeconds(1));

        InvalidOperationException error = Assert.Throws<InvalidOperationException>(
            () => CleanupAcknowledgementVerifier.Verify(
                fixture.Snapshot,
                fixture.Binding,
                fixture.Request,
                wrongRequest));

        Assert.Contains("sent request", error.Message, StringComparison.OrdinalIgnoreCase);
    }

    [Fact]
    public void RequestForAnotherPublicationCannotCompleteTheAttempt()
    {
        VerificationFixture fixture = CreateFixture();
        var wrongPublication = new CleanupAcknowledgementRequestEvidence(
            fixture.Request.RequestId,
            fixture.Binding,
            fixture.Request.AuthorizationId,
            Opaque("bimpublication_", 'c'),
            fixture.Request.BatchHandle,
            fixture.Request.ArtifactSetDigest,
            fixture.Request.Outcome,
            fixture.Request.CleanupEvidenceDigest,
            fixture.Request.CompletedAt);
        var response = new CleanupAcknowledgementResponseEvidence(
            fixture.Request.RequestId,
            fixture.Request.AuthorizationId,
            Opaque("bimcleanupack_", '9'),
            ServerCleanupOutcome.DELETED,
            fixture.Request.CompletedAt.AddSeconds(1));

        InvalidOperationException error = Assert.Throws<InvalidOperationException>(
            () => CleanupAcknowledgementVerifier.Verify(
                fixture.Snapshot,
                fixture.Binding,
                wrongPublication,
                response));

        Assert.Contains("local state", error.Message, StringComparison.OrdinalIgnoreCase);
    }

    [Fact]
    public void MissingServerResponseCannotCompleteTheAttempt()
    {
        VerificationFixture fixture = CreateFixture();

        ArgumentNullException error = Assert.Throws<ArgumentNullException>(
            () => CleanupAcknowledgementVerifier.Verify(
                fixture.Snapshot,
                fixture.Binding,
                fixture.Request,
                null!));

        Assert.Equal("response", error.ParamName);
        Assert.Equal(AttemptState.AWAITING_CLEANUP_ACK, fixture.Snapshot.State);
    }

    [Fact]
    public void CleanupAcknowledgementAllowsBoundedCrossMachineClockSkew()
    {
        VerificationFixture fixture = CreateFixture();
        var response = new CleanupAcknowledgementResponseEvidence(
            fixture.Request.RequestId,
            fixture.Request.AuthorizationId,
            Opaque("bimcleanupack_", '9'),
            ServerCleanupOutcome.DELETED,
            fixture.Request.CompletedAt.AddMilliseconds(-900));

        CleanupAcknowledgement acknowledgement =
            CleanupAcknowledgementVerifier.Verify(
                fixture.Snapshot,
                fixture.Binding,
                fixture.Request,
                response);

        Assert.Equal(response.ServerTime, acknowledgement.AcceptedAt);
    }

    [Fact]
    public void CleanupAcknowledgementRejectsExcessiveCrossMachineClockSkew()
    {
        VerificationFixture fixture = CreateFixture();
        var response = new CleanupAcknowledgementResponseEvidence(
            fixture.Request.RequestId,
            fixture.Request.AuthorizationId,
            Opaque("bimcleanupack_", '9'),
            ServerCleanupOutcome.DELETED,
            fixture.Request.CompletedAt.AddSeconds(-6));

        Assert.Throws<InvalidOperationException>(() =>
            CleanupAcknowledgementVerifier.Verify(
                fixture.Snapshot,
                fixture.Binding,
                fixture.Request,
                response));
    }

    private static VerificationFixture CreateFixture()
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
        snapshot = AttemptStateMachine.ConfirmServerCleanupAuthorized(
            snapshot,
            binding,
            authorization,
            authorization.IssuedAt.AddMinutes(1));
        snapshot = AttemptStateMachine.BeginLocalCleanup(
            snapshot,
            binding,
            authorization.IssuedAt.AddMinutes(2));
        var result = new LocalCleanupResult(
            authorization.AuthorizationId,
            binding,
            publication.PublicationId,
            publication.BatchHandle,
            publication.ArtifactSetDigest,
            LocalCleanupOutcome.DELETED,
            authorization.IssuedAt.AddMinutes(3),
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
        return new VerificationFixture(snapshot, binding, request);
    }

    private static string Opaque(string prefix, char value)
    {
        return prefix + new string(value, 64);
    }

    private sealed record VerificationFixture(
        AttemptSnapshot Snapshot,
        AttemptBinding Binding,
        CleanupAcknowledgementRequestEvidence Request);
}
