using Xunit;
using Wire = Zhuoyu.Bim.WorkerNode.Protocol.V1;

namespace Zhuoyu.Bim.WorkerNode.Core.Tests;

public sealed class ProtocolStateMappingTests
{
    [Fact]
    public void CleanupAcknowledgementMapsInsideCoreAssembly()
    {
        var response = new Wire.CleanupAcknowledgementResponse(
            new Wire.Metadata(
                Wire.BimWorkerProtocolV1.Version,
                Handle("bimrequest_", '1'),
                DateTimeOffset.Parse("2026-08-08T00:02:00Z")),
            Handle("bimcleanupauth_", '2'),
            Handle("bimcleanupack_", '3'),
            Wire.CleanupResult.DELETED,
            DateTimeOffset.Parse("2026-08-08T00:02:01Z"));

        CleanupAcknowledgementResponseEvidence evidence =
            response.ToCoreEvidence();

        Assert.Equal(response.Metadata.RequestId, evidence.RequestId);
        Assert.Equal(response.AuthorizationHandle, evidence.AuthorizationId);
        Assert.Equal(response.ReceiptHandle, evidence.ReceiptId);
        Assert.Equal(ServerCleanupOutcome.DELETED, evidence.Outcome);
        Assert.Equal(response.ServerTime, evidence.ServerTime);
    }

    private static string Handle(string prefix, char value) =>
        prefix + new string(value, 64);
}
