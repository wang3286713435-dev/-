using Zhuoyu.Bim.WorkerNode.Protocol.V1;
using Xunit;

namespace Zhuoyu.Bim.WorkerNode.Protocol.V1.Tests;

public sealed class CleanupAcknowledgementEvidenceTests
{
    [Fact]
    public void PublicDtosDoNotExposeCoreEvidenceConversionToOrdinaryHosts()
    {
        Assert.Null(
            typeof(CleanupAcknowledgementRequest).GetMethod(
                "ToCoreEvidence",
                System.Reflection.BindingFlags.Public
                    | System.Reflection.BindingFlags.Instance));
        Assert.Null(
            typeof(CleanupAcknowledgementResponse).GetMethod(
                "ToCoreEvidence",
                System.Reflection.BindingFlags.Public
                    | System.Reflection.BindingFlags.Instance));
    }

    [Fact]
    public void JavaCompatibleResponseRemainsPureWireEvidence()
    {
        CleanupAcknowledgementResponse response =
            BimWorkerProtocolJson.Deserialize<CleanupAcknowledgementResponse>(
                ReadGolden("cleanup-ack-response.json"));

        Assert.StartsWith("bimrequest_", response.Metadata.RequestId);
        Assert.StartsWith("bimcleanupauth_", response.AuthorizationHandle);
        Assert.StartsWith("bimcleanupack_", response.ReceiptHandle);
        Assert.Equal(CleanupResult.DELETED, response.Result);
    }

    private static string ReadGolden(string fileName)
    {
        return File.ReadAllText(
            Path.Combine(AppContext.BaseDirectory, "golden", fileName));
    }
}
