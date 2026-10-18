using System.Text.Json.Nodes;
using Xunit;
using Zhuoyu.Bim.WorkerNode.Protocol.V1;

namespace Zhuoyu.Bim.WorkerNode.Protocol.V1.Tests;

public sealed class RemoteControlProtocolTests
{
    [Fact]
    public void HeartbeatRejectsAnAttemptFromAnotherNode()
    {
        var binding = new WorkerBinding(
            Handle("bimnode_", '1'),
            Handle("bimattempt_", '2'),
            1,
            new string('3', 64));
        var attempt = new ActiveAttemptHeartbeat(
            binding,
            LocalAttemptPhase.CONVERTING,
            5_000,
            DateTimeOffset.Parse("2026-08-08T01:00:00Z"));

        Assert.Throws<ArgumentException>(() => new NodeHeartbeatRequest(
            new Metadata(
                BimWorkerProtocolV1.Version,
                Handle("bimrequest_", '4'),
                DateTimeOffset.Parse("2026-08-08T01:00:00Z")),
            Handle("bimnode_", '9'),
            NodeRuntimeState.ACTIVE,
            [attempt],
            new ResourceCapacity(8, 16, 64_000, 32_000, 1_000_000, 800_000, 0, 1, 2, 2)));
    }

    [Fact]
    public void AcceptedRegistrationRequiresAHeartbeatAfterServerTime()
    {
        DateTimeOffset sentAt = DateTimeOffset.Parse("2026-08-08T01:00:00Z");
        var response = new NodeRegistrationResponse(
            new Metadata(BimWorkerProtocolV1.Version, Handle("bimrequest_", '5'), sentAt),
            Handle("bimnode_", '6'),
            RegistrationDecision.ACCEPTED,
            sentAt.AddSeconds(30),
            sentAt);

        string json = BimWorkerProtocolJson.Serialize(response);
        NodeRegistrationResponse restored =
            BimWorkerProtocolJson.Deserialize<NodeRegistrationResponse>(json);

        Assert.Equal(RegistrationDecision.ACCEPTED, restored.Decision);
        Assert.Equal(sentAt.AddSeconds(30), restored.NextHeartbeatAt);
    }

    [Fact]
    public void CapabilityReportRoundTripsWithCanonicalToolOrder()
    {
        var report = new CapabilityReport(
            Handle("bimnode_", '1'),
            "1.0.0",
            new string('2', 64),
            "Windows",
            "10.0.26200",
            [NodeCapability.IFC_OPEN_SOURCE],
            [
                new ToolIdentity(ToolKind.WORKER_AGENT, "1.0.0", new string('3', 64)),
                new ToolIdentity(ToolKind.BIM_FRAGMENTS, "2.0.0", new string('4', 64)),
            ],
            new ResourceCapacity(8, 16, 64_000, 32_000, 1_000_000, 800_000, 0, 1, 2, 2),
            DateTimeOffset.Parse("2026-08-08T01:00:00Z"));

        string json = BimWorkerProtocolJson.Serialize(report);
        CapabilityReport restored = BimWorkerProtocolJson.Deserialize<CapabilityReport>(json);

        Assert.Equal(report.NodeId, restored.NodeId);
        Assert.Equal(report.Capabilities, restored.Capabilities);
        Assert.Equal([ToolKind.WORKER_AGENT, ToolKind.BIM_FRAGMENTS], restored.Tools.Select(tool => tool.Tool));
    }

    [Fact]
    public void AttemptClaimRequestRoundTripsWithCanonicalCapabilities()
    {
        var request = new AttemptClaimRequest(
            new Metadata(
                BimWorkerProtocolV1.Version,
                Handle("bimrequest_", '1'),
                DateTimeOffset.Parse("2026-08-08T01:00:00Z")),
            Handle("bimnode_", '2'),
            new string('3', 64),
            [NodeCapability.IFC_OPEN_SOURCE, NodeCapability.REVIT_BRIDGE],
            availableRvtSlots: 1,
            availableIfcSlots: 1);

        string json = BimWorkerProtocolJson.Serialize(request);
        AttemptClaimRequest restored =
            BimWorkerProtocolJson.Deserialize<AttemptClaimRequest>(json);
        JsonObject payload = JsonNode.Parse(json)!.AsObject();

        Assert.Equal(request.Metadata, restored.Metadata);
        Assert.Equal(request.AgentBuildDigest, restored.AgentBuildDigest);
        Assert.Equal(request.Capabilities, restored.Capabilities);
        Assert.Equal(1, restored.AvailableRvtSlots);
        Assert.Equal(1, restored.AvailableIfcSlots);
        Assert.Equal("bimnode_" + new string('2', 64), restored.NodeId);
        Assert.Equal(
            ["IFC_OPEN_SOURCE", "REVIT_BRIDGE"],
            payload["capabilities"]!.AsArray()
                .Select(value => value!.GetValue<string>())
                .ToArray());
    }

    [Fact]
    public void NodeDrainUsesOnlyTheFrozenModeAndReasonSets()
    {
        DateTimeOffset sentAt = DateTimeOffset.Parse("2026-08-08T01:00:00Z");
        var request = new NodeDrainRequest(
            new Metadata(
                BimWorkerProtocolV1.Version,
                Handle("bimrequest_", '5'),
                sentAt),
            Handle("bimnode_", '6'),
            DrainMode.GRACEFUL,
            DrainReason.LOW_WORK_DISK);
        var response = new NodeDrainResponse(
            request.Metadata,
            request.NodeId,
            accepted: true,
            sentAt);

        string json = BimWorkerProtocolJson.Serialize(request);
        NodeDrainRequest restored =
            BimWorkerProtocolJson.Deserialize<NodeDrainRequest>(json);

        Assert.Equal(DrainMode.GRACEFUL, restored.Mode);
        Assert.Equal(DrainReason.LOW_WORK_DISK, restored.Reason);
        Assert.True(response.Accepted);
    }

    private static string Handle(string prefix, char value) =>
        prefix + new string(value, 64);
}
