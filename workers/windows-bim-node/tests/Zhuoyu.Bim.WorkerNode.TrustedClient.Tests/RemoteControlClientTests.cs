using System.Net;
using Xunit;
using Zhuoyu.Bim.WorkerNode.Core;
using Zhuoyu.Bim.WorkerNode.Protocol.V1;

namespace Zhuoyu.Bim.WorkerNode.TrustedClient.Tests;

public sealed class RemoteControlClientTests : IDisposable
{
    private readonly string root = Path.Combine(
        Path.GetTempPath(),
        "zhuoyu-control-client-" + Guid.NewGuid().ToString("N"));

    [Fact]
    public async Task RegistersTheNodeAndVerifiesTheReturnedNodeIdentity()
    {
        Directory.CreateDirectory(root);
        DateTimeOffset sentAt = DateTimeOffset.Parse("2026-08-08T01:00:00Z");
        var request = new NodeRegistrationRequest(
            new Metadata(
                BimWorkerProtocolV1.Version,
                TestProtocol.Handle("bimrequest_", 'a'),
                sentAt),
            Capability());
        var handler = new QueueHttpHandler(_ => TestProtocol.Json(
            HttpStatusCode.OK,
            BimWorkerProtocolJson.Serialize(new NodeRegistrationResponse(
                request.Metadata,
                request.Report.NodeId,
                RegistrationDecision.ACCEPTED,
                sentAt.AddSeconds(30),
                sentAt))));
        using var client = new BimWorkerTrustedClient(
            TestProtocol.Client(handler),
            root);

        NodeRegistrationResponse response = await client.RegisterAsync(
            request,
            CancellationToken.None);

        Assert.Equal(RegistrationDecision.ACCEPTED, response.Decision);
        Assert.Equal(
            BimWorkerRemoteRoutes.NodeRegistration,
            Assert.Single(handler.Requests).RequestUri!.AbsolutePath);
    }

    [Fact]
    public async Task HeartbeatsThroughTheNodeRoute()
    {
        Directory.CreateDirectory(root);
        DateTimeOffset sentAt = DateTimeOffset.Parse("2026-08-08T01:00:00Z");
        CapabilityReport capability = Capability();
        var request = new NodeHeartbeatRequest(
            new Metadata(
                BimWorkerProtocolV1.Version,
                TestProtocol.Handle("bimrequest_", 'e'),
                sentAt),
            capability.NodeId,
            NodeRuntimeState.ACTIVE,
            [],
            capability.Resources);
        var handler = new QueueHttpHandler(_ => TestProtocol.Json(
            HttpStatusCode.OK,
            BimWorkerProtocolJson.Serialize(new NodeHeartbeatResponse(
                request.Metadata,
                request.NodeId,
                HeartbeatDirective.CONTINUE,
                sentAt.AddSeconds(30),
                sentAt))));
        using var client = new BimWorkerTrustedClient(
            TestProtocol.Client(handler),
            root);

        NodeHeartbeatResponse response = await client.HeartbeatAsync(
            request,
            CancellationToken.None);

        Assert.Equal(HeartbeatDirective.CONTINUE, response.Directive);
        Assert.Equal(
            BimWorkerRemoteRoutes.NodeHeartbeat,
            Assert.Single(handler.Requests).RequestUri!.AbsolutePath);
    }

    [Fact]
    public async Task DrainsTheExactRegisteredNode()
    {
        Directory.CreateDirectory(root);
        DateTimeOffset sentAt = DateTimeOffset.Parse("2026-08-08T01:00:00Z");
        var request = new NodeDrainRequest(
            new Metadata(
                BimWorkerProtocolV1.Version,
                TestProtocol.Handle("bimrequest_", 'e'),
                sentAt),
            TestProtocol.Handle("bimnode_", 'f'),
            DrainMode.GRACEFUL,
            DrainReason.SOFTWARE_UPDATE);
        var handler = new QueueHttpHandler(_ => TestProtocol.Json(
            HttpStatusCode.OK,
            BimWorkerProtocolJson.Serialize(new NodeDrainResponse(
                request.Metadata,
                request.NodeId,
                accepted: true,
                sentAt))));
        using var client = new BimWorkerTrustedClient(
            TestProtocol.Client(handler),
            root);

        NodeDrainResponse response = await client.DrainAsync(
            request,
            CancellationToken.None);

        Assert.True(response.Accepted);
        Assert.Equal(
            BimWorkerRemoteRoutes.NodeDrain,
            Assert.Single(handler.Requests).RequestUri!.AbsolutePath);
    }

    [Fact]
    public async Task RenewsTheExactAttemptLease()
    {
        Directory.CreateDirectory(root);
        DateTimeOffset sentAt = DateTimeOffset.Parse("2026-08-08T01:00:00Z");
        WorkerAttemptContext attempt = TestProtocol.Attempt();
        var request = new AttemptLeaseRenewRequest(
            new Metadata(
                BimWorkerProtocolV1.Version,
                TestProtocol.Handle("bimrequest_", 'f'),
                sentAt),
            attempt.Binding,
            attempt.AttemptCredential,
            LocalAttemptPhase.CONVERTING,
            5_000,
            sentAt);
        var handler = new QueueHttpHandler(_ => TestProtocol.Json(
            HttpStatusCode.OK,
            BimWorkerProtocolJson.Serialize(new AttemptLeaseRenewResponse(
                request.Metadata,
                LeaseDirective.CONTINUE,
                request.Binding,
                sentAt.AddMinutes(5),
                null))));
        using var client = new BimWorkerTrustedClient(
            TestProtocol.Client(handler),
            root);

        AttemptLeaseRenewResponse response = await client.RenewAsync(
            request,
            CancellationToken.None);

        Assert.Equal(LeaseDirective.CONTINUE, response.Directive);
        Assert.Equal(
            BimWorkerRemoteRoutes.AttemptLeaseRenew(
                attempt.Binding.AttemptHandle),
            Assert.Single(handler.Requests).RequestUri!.AbsolutePath);
    }

    [Fact]
    public async Task ReportsTheExactAttemptFinalStatus()
    {
        Directory.CreateDirectory(root);
        DateTimeOffset sentAt = DateTimeOffset.Parse("2026-08-08T01:00:00Z");
        WorkerAttemptContext attempt = TestProtocol.Attempt();
        var request = new AttemptFinalReport(
            new Metadata(
                BimWorkerProtocolV1.Version,
                TestProtocol.Handle("bimrequest_", '0'),
                sentAt),
            attempt.Binding,
            attempt.AttemptCredential,
            ServerAttemptStatus.SUCCEEDED,
            null,
            null,
            TestProtocol.Digest('a'),
            sentAt);
        var handler = new QueueHttpHandler(_ => TestProtocol.Json(
            HttpStatusCode.OK,
            BimWorkerProtocolJson.Serialize(new AttemptFinalResponse(
                request.Metadata,
                request.Binding.AttemptHandle,
                ServerAttemptStatus.SUCCEEDED,
                true,
                sentAt))));
        using var client = new BimWorkerTrustedClient(
            TestProtocol.Client(handler),
            root);

        AttemptFinalResponse response = await client.ReportFinalAsync(
            request,
            CancellationToken.None);

        Assert.True(response.Accepted);
        Assert.Equal(
            BimWorkerRemoteRoutes.AttemptFinalStatus(
                attempt.Binding.AttemptHandle),
            Assert.Single(handler.Requests).RequestUri!.AbsolutePath);
    }

    [Fact]
    public async Task AcknowledgesCancellationForTheExactAttemptBinding()
    {
        Directory.CreateDirectory(root);
        DateTimeOffset sentAt = DateTimeOffset.Parse("2026-08-08T01:00:00Z");
        WorkerAttemptContext attempt = TestProtocol.Attempt();
        var request = new AttemptCancelAcknowledgement(
            new Metadata(
                BimWorkerProtocolV1.Version,
                TestProtocol.Handle("bimrequest_", 'b'),
                sentAt),
            attempt.Binding,
            attempt.AttemptCredential,
            CancellationReason.LEASE_LOST,
            LocalAttemptPhase.CONVERTING,
            sentAt);
        var handler = new QueueHttpHandler(_ => TestProtocol.Json(
            HttpStatusCode.OK,
            BimWorkerProtocolJson.Serialize(
                new AttemptCancelAcknowledgementResponse(
                    request.Metadata,
                    request.Binding,
                    TestProtocol.Handle("bimcancelack_", 'c'),
                    ServerAttemptStatus.CANCELED,
                    accepted: true,
                    sentAt))));
        using var client = new BimWorkerTrustedClient(
            TestProtocol.Client(handler),
            root);

        AttemptCancelAcknowledgementResponse response =
            await client.AcknowledgeCancelAsync(
                request,
                CancellationToken.None);

        Assert.True(response.Accepted);
        Assert.Equal(
            BimWorkerRemoteRoutes.AttemptCancelAcknowledgements(
                attempt.Binding.AttemptHandle),
            Assert.Single(handler.Requests).RequestUri!.AbsolutePath);
    }

    [Fact]
    public async Task RequestsTerminalCleanupForTheExactFailedAttempt()
    {
        Directory.CreateDirectory(root);
        DateTimeOffset sentAt = DateTimeOffset.Parse("2026-08-08T01:00:00Z");
        WorkerAttemptContext attempt = TestProtocol.Attempt();
        var request = new AttemptTerminalCleanupAuthorizationRequest(
            new Metadata(
                BimWorkerProtocolV1.Version,
                TestProtocol.Handle("bimrequest_", 'd'),
                sentAt),
            attempt.Binding,
            attempt.AttemptCredential);
        var handler = new QueueHttpHandler(_ => TestProtocol.Json(
            HttpStatusCode.OK,
            BimWorkerProtocolJson.Serialize(
                new AttemptTerminalCleanupAuthorizationResponse(
                    request.Metadata,
                    request.Binding,
                    TestProtocol.Handle("bimattemptcleanupauth_", 'e'),
                    TestProtocol.Handle("bimattemptcleanup_", 'f'),
                    ServerAttemptStatus.FINAL_FAILED,
                    sentAt,
                    sentAt.AddMinutes(10)))));
        using var client = new BimWorkerTrustedClient(
            TestProtocol.Client(handler),
            root);

        AttemptTerminalCleanupAuthorizationResponse response =
            await client.AuthorizeTerminalCleanupAsync(
                request,
                CancellationToken.None);

        Assert.Equal(ServerAttemptStatus.FINAL_FAILED, response.TerminalStatus);
        Assert.Equal(
            BimWorkerRemoteRoutes.AttemptTerminalCleanupAuthorization(
                attempt.Binding.AttemptHandle),
            Assert.Single(handler.Requests).RequestUri!.AbsolutePath);
    }

    [Fact]
    public async Task AcknowledgesTerminalCleanupForTheExactAuthorization()
    {
        Directory.CreateDirectory(root);
        DateTimeOffset sentAt = DateTimeOffset.Parse("2026-08-08T01:00:00Z");
        WorkerAttemptContext attempt = TestProtocol.Attempt();
        string authorization =
            TestProtocol.Handle("bimattemptcleanupauth_", '0');
        var request = new AttemptTerminalCleanupAcknowledgement(
            new Metadata(
                BimWorkerProtocolV1.Version,
                TestProtocol.Handle("bimrequest_", '1'),
                sentAt),
            attempt.Binding,
            authorization,
            TestProtocol.Handle("bimattemptcleanup_", '2'),
            AttemptCleanupResult.DELETED,
            null,
            null,
            TestProtocol.Digest('3'),
            sentAt);
        var handler = new QueueHttpHandler(_ => TestProtocol.Json(
            HttpStatusCode.OK,
            BimWorkerProtocolJson.Serialize(
                new AttemptTerminalCleanupAcknowledgementResponse(
                    request.Metadata,
                    request.Binding,
                    authorization,
                    TestProtocol.Handle("bimattemptcleanupack_", '4'),
                    AttemptCleanupResult.DELETED,
                    accepted: true,
                    sentAt))));
        using var client = new BimWorkerTrustedClient(
            TestProtocol.Client(handler),
            root);

        AttemptTerminalCleanupAcknowledgementResponse response =
            await client.AcknowledgeTerminalCleanupAsync(
                request,
                CancellationToken.None);

        Assert.True(response.Accepted);
        Assert.Equal(
            BimWorkerRemoteRoutes.AttemptTerminalCleanupAcknowledgements(
                attempt.Binding.AttemptHandle),
            Assert.Single(handler.Requests).RequestUri!.AbsolutePath);
    }

    [Fact]
    public async Task RecoversTheNodeWithARefreshedAttemptAndExecutionPlan()
    {
        Directory.CreateDirectory(root);
        DateTimeOffset sentAt = DateTimeOffset.Parse("2026-08-08T01:00:00Z");
        WorkerAttemptContext attempt = TestProtocol.Attempt();
        var request = new AttemptRecoveryRequest(
            new Metadata(
                BimWorkerProtocolV1.Version,
                TestProtocol.Handle("bimrequest_", '5'),
                sentAt),
            attempt.Binding.NodeId,
            [new RecoveryCandidate(
                attempt.Binding,
                LocalAttemptPhase.UPLOADING,
                TestProtocol.Digest('6'),
                sentAt)]);
        ClaimedAttempt refreshedAttempt = TestProtocol.ClaimedAttempt();
        AttemptExecutionDescriptor execution = TestProtocol.Execution();
        var handler = new QueueHttpHandler(_ => TestProtocol.Json(
            HttpStatusCode.OK,
            BimWorkerProtocolJson.Serialize(new AttemptRecoveryResponse(
                request.Metadata,
                request.NodeId,
                [new RecoveryDecision(
                    attempt.Binding.AttemptHandle,
                    RecoveryAction.RESUME,
                    refreshedAttempt,
                    execution)],
                sentAt))));
        using var client = new BimWorkerTrustedClient(
            TestProtocol.Client(handler),
            root);

        AttemptRecoveryResponse response = await client.RecoverAsync(
            request,
            CancellationToken.None);

        RecoveryDecision decision = Assert.Single(response.Decisions);
        Assert.NotNull(decision.Execution);
        Assert.Equal(execution.AttemptNumber, decision.Execution.AttemptNumber);
        Assert.Equal(execution.ProviderId, decision.Execution.ProviderId);
        Assert.Equal(
            execution.PackagePlan.PlanDigest,
            decision.Execution.PackagePlan.PlanDigest);
        Assert.Equal(
            execution.PackagePlan.RequiredSlots,
            decision.Execution.PackagePlan.RequiredSlots);
        Assert.Equal(
            BimWorkerRemoteRoutes.AttemptRecovery,
            Assert.Single(handler.Requests).RequestUri!.AbsolutePath);
    }

    [Fact]
    public async Task RejectsARecoveryDecisionForAnUnrequestedAttempt()
    {
        Directory.CreateDirectory(root);
        DateTimeOffset sentAt = DateTimeOffset.Parse("2026-08-08T01:00:00Z");
        WorkerAttemptContext attempt = TestProtocol.Attempt();
        var request = new AttemptRecoveryRequest(
            new Metadata(
                BimWorkerProtocolV1.Version,
                TestProtocol.Handle("bimrequest_", '7'),
                sentAt),
            attempt.Binding.NodeId,
            [new RecoveryCandidate(
                attempt.Binding,
                LocalAttemptPhase.CONVERTING,
                TestProtocol.Digest('8'),
                sentAt)]);
        var handler = new QueueHttpHandler(_ => TestProtocol.Json(
            HttpStatusCode.OK,
            BimWorkerProtocolJson.Serialize(new AttemptRecoveryResponse(
                request.Metadata,
                request.NodeId,
                [new RecoveryDecision(
                    TestProtocol.Handle("bimattempt_", '9'),
                    RecoveryAction.STOP_AND_QUARANTINE,
                    null,
                    null)],
                sentAt))));
        using var client = new BimWorkerTrustedClient(
            TestProtocol.Client(handler),
            root);

        BimWorkerTrustedClientException error = await Assert.ThrowsAsync<
            BimWorkerTrustedClientException>(() => client.RecoverAsync(
                request,
                CancellationToken.None));

        Assert.Equal("RECOVERY_ATTEMPT_MISMATCH", error.Code);
    }

    [Fact]
    public async Task RejectsRecoveryCleanupAuthorityWithMismatchedExactBinding()
    {
        Directory.CreateDirectory(root);
        DateTimeOffset sentAt = DateTimeOffset.Parse("2026-08-08T01:00:00Z");
        WorkerAttemptContext attempt = TestProtocol.Attempt();
        var request = new AttemptRecoveryRequest(
            new Metadata(
                BimWorkerProtocolV1.Version,
                TestProtocol.Handle("bimrequest_", 'a'),
                sentAt),
            attempt.Binding.NodeId,
            [new RecoveryCandidate(
                attempt.Binding,
                LocalAttemptPhase.CONVERTING,
                TestProtocol.Digest('b'),
                sentAt)]);
        var mismatchedBinding = new WorkerBinding(
            attempt.Binding.NodeId,
            attempt.Binding.AttemptHandle,
            attempt.Binding.LeaseEpoch + 1,
            attempt.Binding.FencingTokenDigest);
        var authorization = new RecoveryCleanupAuthorization(
            mismatchedBinding,
            TestProtocol.Handle("bimattemptcleanupauth_", 'c'),
            TestProtocol.Handle("bimattemptcleanup_", 'd'),
            ServerAttemptStatus.CANCELED,
            null,
            null,
            null,
            sentAt,
            sentAt.AddMinutes(10));
        var handler = new QueueHttpHandler(_ => TestProtocol.Json(
            HttpStatusCode.OK,
            BimWorkerProtocolJson.Serialize(new AttemptRecoveryResponse(
                request.Metadata,
                request.NodeId,
                [new RecoveryDecision(
                    attempt.Binding.AttemptHandle,
                    RecoveryAction.STOP_AND_QUARANTINE,
                    null,
                    null,
                    authorization)],
                sentAt))));
        using var client = new BimWorkerTrustedClient(
            TestProtocol.Client(handler),
            root);

        BimWorkerTrustedClientException error = await Assert.ThrowsAsync<
            BimWorkerTrustedClientException>(() => client.RecoverAsync(
                request,
                CancellationToken.None));

        Assert.Equal("RECOVERY_BINDING_MISMATCH", error.Code);
    }

    [Fact]
    public async Task ClaimsThroughTheFrozenRouteAndEchoesStableRequestIdentity()
    {
        Directory.CreateDirectory(root);
        var request = new AttemptClaimRequest(
            new Metadata(
                BimWorkerProtocolV1.Version,
                TestProtocol.Handle("bimrequest_", '1'),
                DateTimeOffset.Parse("2026-08-08T01:00:00Z")),
            TestProtocol.Handle("bimnode_", '2'),
            TestProtocol.Digest('3'),
            [NodeCapability.IFC_OPEN_SOURCE],
            availableRvtSlots: 0,
            availableIfcSlots: 1);
        var handler = new QueueHttpHandler(message => TestProtocol.Json(
            HttpStatusCode.OK,
            BimWorkerProtocolJson.Serialize(new AttemptClaimResponse(
                request.Metadata,
                ClaimDisposition.NO_WORK,
                null,
                null,
                request.Metadata.SentAt.AddSeconds(10)))));
        using var client = new BimWorkerTrustedClient(
            TestProtocol.Client(handler),
            root);

        AttemptClaimResponse response = await client.ClaimAsync(
            request,
            CancellationToken.None);

        Assert.Equal(ClaimDisposition.NO_WORK, response.Disposition);
        HttpRequestMessage sent = Assert.Single(handler.Requests);
        Assert.Equal(BimWorkerRemoteRoutes.AttemptClaim, sent.RequestUri!.AbsolutePath);
        string body = Assert.Single(handler.RequestBodies)!;
        AttemptClaimRequest wire =
            BimWorkerProtocolJson.Deserialize<AttemptClaimRequest>(body);
        Assert.Equal(request.Metadata.RequestId, wire.Metadata.RequestId);
        Assert.Equal(request.NodeId, wire.NodeId);
    }

    public void Dispose()
    {
        if (Directory.Exists(root)) Directory.Delete(root, recursive: true);
    }

    private static CapabilityReport Capability() => new(
        TestProtocol.Handle("bimnode_", 'b'),
        "1.0.0",
        TestProtocol.Digest('c'),
        "Windows",
        "10.0.26200",
        [NodeCapability.IFC_OPEN_SOURCE],
        [new ToolIdentity(
            ToolKind.WORKER_AGENT,
            "1.0.0",
            TestProtocol.Digest('d'))],
        new ResourceCapacity(
            8,
            16,
            64_000,
            32_000,
            1_000_000,
            800_000,
            0,
            1,
            2,
            2),
        DateTimeOffset.Parse("2026-08-08T01:00:00Z"));
}
