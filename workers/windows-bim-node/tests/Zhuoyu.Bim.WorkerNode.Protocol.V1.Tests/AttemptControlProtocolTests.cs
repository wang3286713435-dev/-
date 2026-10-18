using Xunit;
using Zhuoyu.Bim.WorkerNode.Protocol.V1;

namespace Zhuoyu.Bim.WorkerNode.Protocol.V1.Tests;

public sealed class AttemptControlProtocolTests
{
    [Fact]
    public void SuccessfulFinalReportCannotCarryFailureDetails()
    {
        DateTimeOffset sentAt = DateTimeOffset.Parse("2026-08-08T01:00:00Z");
        var metadata = new Metadata(
            BimWorkerProtocolV1.Version,
            Handle("bimrequest_", '5'),
            sentAt);
        var binding = new WorkerBinding(
            Handle("bimnode_", '6'),
            Handle("bimattempt_", '7'),
            1,
            new string('8', 64));

        Assert.Throws<ArgumentException>(() => new AttemptFinalReport(
            metadata,
            binding,
            Handle("bimcred_", '9'),
            ServerAttemptStatus.SUCCEEDED,
            "CONVERSION_FAILED",
            "unexpected",
            new string('a', 64),
            sentAt));
    }

    [Fact]
    public void CancelLeaseResponseRequiresACancellationReason()
    {
        DateTimeOffset sentAt = DateTimeOffset.Parse("2026-08-08T01:00:00Z");
        var metadata = new Metadata(
            BimWorkerProtocolV1.Version,
            Handle("bimrequest_", '1'),
            sentAt);
        var binding = new WorkerBinding(
            Handle("bimnode_", '2'),
            Handle("bimattempt_", '3'),
            4,
            new string('4', 64));

        Assert.Throws<ArgumentException>(() => new AttemptLeaseRenewResponse(
            metadata,
            LeaseDirective.CANCEL,
            binding,
            sentAt.AddMinutes(1),
            null));
    }

    [Fact]
    public void CancelAcknowledgementIsCredentialRedactedAndServerCanceled()
    {
        DateTimeOffset sentAt = DateTimeOffset.Parse("2026-08-08T01:00:00Z");
        var metadata = new Metadata(
            BimWorkerProtocolV1.Version,
            Handle("bimrequest_", '5'),
            sentAt);
        var binding = new WorkerBinding(
            Handle("bimnode_", '6'),
            Handle("bimattempt_", '7'),
            8,
            new string('9', 64));
        string credential = Handle("bimcred_", 'a');
        var request = new AttemptCancelAcknowledgement(
            metadata,
            binding,
            credential,
            CancellationReason.LEASE_LOST,
            LocalAttemptPhase.CONVERTING,
            sentAt);
        var response = new AttemptCancelAcknowledgementResponse(
            metadata,
            binding,
            Handle("bimcancelack_", 'b'),
            ServerAttemptStatus.CANCELED,
            accepted: true,
            sentAt);

        Assert.DoesNotContain(credential, request.ToString());
        Assert.True(response.Accepted);
        Assert.Throws<ArgumentException>(() =>
            new AttemptCancelAcknowledgementResponse(
                metadata,
                binding,
                Handle("bimcancelack_", 'b'),
                ServerAttemptStatus.SUCCEEDED,
                accepted: true,
                sentAt));
    }

    [Fact]
    public void TerminalCleanupAuthorizationOnlyAllowsFailedOrCanceledAttempts()
    {
        DateTimeOffset issuedAt = DateTimeOffset.Parse("2026-08-08T01:00:00Z");
        var metadata = new Metadata(
            BimWorkerProtocolV1.Version,
            Handle("bimrequest_", '1'),
            issuedAt);
        var binding = new WorkerBinding(
            Handle("bimnode_", '2'),
            Handle("bimattempt_", '3'),
            4,
            new string('5', 64));
        string cleanupCredential = Handle("bimattemptcleanup_", '6');
        var request = new AttemptTerminalCleanupAuthorizationRequest(
            metadata,
            binding,
            Handle("bimcred_", '7'));
        var response = new AttemptTerminalCleanupAuthorizationResponse(
            metadata,
            binding,
            Handle("bimattemptcleanupauth_", '8'),
            cleanupCredential,
            ServerAttemptStatus.CANCELED,
            issuedAt,
            issuedAt.AddMinutes(10));

        Assert.DoesNotContain(request.AttemptCredential, request.ToString());
        Assert.DoesNotContain(cleanupCredential, response.ToString());
        Assert.Throws<ArgumentException>(() =>
            new AttemptTerminalCleanupAuthorizationResponse(
                metadata,
                binding,
                Handle("bimattemptcleanupauth_", '8'),
                cleanupCredential,
                ServerAttemptStatus.SUCCEEDED,
                issuedAt,
                issuedAt.AddMinutes(10)));
    }

    [Fact]
    public void TerminalCleanupAcknowledgementSeparatesSuccessAndFailureDetails()
    {
        DateTimeOffset completedAt = DateTimeOffset.Parse("2026-08-08T01:00:00Z");
        var metadata = new Metadata(
            BimWorkerProtocolV1.Version,
            Handle("bimrequest_", '1'),
            completedAt);
        var binding = new WorkerBinding(
            Handle("bimnode_", '2'),
            Handle("bimattempt_", '3'),
            4,
            new string('5', 64));
        string credential = Handle("bimattemptcleanup_", '6');
        string authorization = Handle("bimattemptcleanupauth_", '7');
        var acknowledgement = new AttemptTerminalCleanupAcknowledgement(
            metadata,
            binding,
            authorization,
            credential,
            AttemptCleanupResult.DELETED,
            null,
            null,
            new string('8', 64),
            completedAt);
        var response = new AttemptTerminalCleanupAcknowledgementResponse(
            metadata,
            binding,
            authorization,
            Handle("bimattemptcleanupack_", '9'),
            AttemptCleanupResult.DELETED,
            accepted: true,
            completedAt);

        Assert.DoesNotContain(credential, acknowledgement.ToString());
        Assert.True(response.Accepted);
        Assert.Throws<ArgumentException>(() =>
            new AttemptTerminalCleanupAcknowledgement(
                metadata,
                binding,
                authorization,
                credential,
                AttemptCleanupResult.DELETED,
                "DELETE_FAILED",
                "unexpected",
                new string('8', 64),
                completedAt));
    }

    [Fact]
    public void RecoveryResumeRequiresARefreshedAttemptAndCompleteExecutionPlan()
    {
        ClaimedAttempt refreshedAttempt = Claimed();
        AttemptExecutionDescriptor execution = Execution();
        var resumed = new RecoveryDecision(
            refreshedAttempt.AttemptHandle,
            RecoveryAction.RESUME,
            refreshedAttempt,
            execution);
        var quarantined = new RecoveryDecision(
            refreshedAttempt.AttemptHandle,
            RecoveryAction.STOP_AND_QUARANTINE,
            null,
            null);

        Assert.Equal(execution, resumed.Execution);
        Assert.Null(quarantined.RefreshedAttempt);
        Assert.Throws<ArgumentException>(() => new RecoveryDecision(
            refreshedAttempt.AttemptHandle,
            RecoveryAction.RESUME,
            refreshedAttempt,
            null));
        Assert.Throws<ArgumentException>(() => new RecoveryDecision(
            refreshedAttempt.AttemptHandle,
            RecoveryAction.STOP_AND_QUARANTINE,
            refreshedAttempt,
            execution));
    }

    [Fact]
    public void RecoveryTerminalDecisionCarriesShortLivedCleanupAuthority()
    {
        DateTimeOffset issuedAt = DateTimeOffset.Parse("2026-08-08T01:00:00Z");
        ClaimedAttempt attempt = Claimed();
        var binding = new WorkerBinding(
            attempt.NodeId,
            attempt.AttemptHandle,
            attempt.LeaseEpoch,
            attempt.FencingTokenDigest);
        var authorization = new RecoveryCleanupAuthorization(
            binding,
            Handle("bimattemptcleanupauth_", '6'),
            Handle("bimattemptcleanup_", '7'),
            ServerAttemptStatus.CANCELED,
            null,
            null,
            null,
            issuedAt,
            issuedAt.AddMinutes(10));
        var decision = new RecoveryDecision(
            attempt.AttemptHandle,
            RecoveryAction.STOP_AND_QUARANTINE,
            null,
            null,
            authorization);

        Assert.Equal(authorization, decision.CleanupAuthorization);
        Assert.DoesNotContain(authorization.CleanupCredential, authorization.ToString());
    }

    [Fact]
    public void RecoveryRequestAndResponseStayBoundToOneNodeAndUniqueAttempts()
    {
        DateTimeOffset observedAt = DateTimeOffset.Parse("2026-08-08T01:00:00Z");
        ClaimedAttempt refreshedAttempt = Claimed();
        var binding = new WorkerBinding(
            refreshedAttempt.NodeId,
            refreshedAttempt.AttemptHandle,
            refreshedAttempt.LeaseEpoch,
            refreshedAttempt.FencingTokenDigest);
        var candidate = new RecoveryCandidate(
            binding,
            LocalAttemptPhase.UPLOADING,
            new string('f', 64),
            observedAt);
        var metadata = new Metadata(
            BimWorkerProtocolV1.Version,
            Handle("bimrequest_", '1'),
            observedAt);
        var request = new AttemptRecoveryRequest(
            metadata,
            refreshedAttempt.NodeId,
            [candidate]);
        var decision = new RecoveryDecision(
            refreshedAttempt.AttemptHandle,
            RecoveryAction.RESUME,
            refreshedAttempt,
            Execution());
        var response = new AttemptRecoveryResponse(
            metadata,
            refreshedAttempt.NodeId,
            [decision],
            observedAt);

        Assert.Single(request.Candidates);
        Assert.Single(response.Decisions);
        Assert.Throws<ArgumentException>(() => new AttemptRecoveryRequest(
            metadata,
            Handle("bimnode_", '9'),
            [candidate]));
        Assert.Throws<ArgumentException>(() => new AttemptRecoveryResponse(
            metadata,
            refreshedAttempt.NodeId,
            [decision, decision],
            observedAt));
    }

    private static ClaimedAttempt Claimed()
    {
        DateTimeOffset issuedAt = DateTimeOffset.Parse("2026-08-08T01:00:00Z");
        return new ClaimedAttempt(
            Handle("bimcred_", 'a'),
            Handle("bimnode_", '2'),
            Handle("bimjob_", 'b'),
            Handle("bimattempt_", '3'),
            NodeCapability.IFC_OPEN_SOURCE,
            4,
            new string('5', 64),
            issuedAt,
            issuedAt.AddMinutes(10),
            new SourceDescriptor(
                Handle("bimsource_", '6'),
                Handle("bimproject_", '7'),
                Handle("bimmodel_", '8'),
                Handle("bimfile_", '9'),
                Handle("bimrevision_", 'a'),
                new string('b', 64),
                SourceFormat.IFC,
                1_024,
                new string('c', 64),
                "application/ifc"));
    }

    private static AttemptExecutionDescriptor Execution() => new(
        4,
        BimProfile.BIM_VIEW,
        "IFC_OPEN_SOURCE",
        new string('d', 64),
        new ArtifactPackagePlan(
            BimWorkerProtocolV1.ExactSourcePackageSchemaVersion,
            Enum.GetValues<BimArtifactPayloadSlot>(),
            new string('e', 64)));

    private static string Handle(string prefix, char value) =>
        prefix + new string(value, 64);
}
