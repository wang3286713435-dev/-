using System.Text.Json.Nodes;
using Zhuoyu.Bim.WorkerNode.Protocol.V1;
using Xunit;

namespace Zhuoyu.Bim.WorkerNode.Protocol.V1.Tests;

public sealed class GoldenProtocolTests
{
    [Fact]
    public void ClaimResponseGoldenRoundTripsStructurally()
    {
        string json = ReadGolden("claim-response.json");

        AttemptClaimResponse value =
            BimWorkerProtocolJson.Deserialize<AttemptClaimResponse>(json);
        string rewritten = BimWorkerProtocolJson.Serialize(value);

        AssertJsonEquivalent(json, rewritten);
    }

    [Fact]
    public void UploadCreateGoldenRoundTripsStructurally()
    {
        string json = ReadGolden("upload-create.json");

        MultipartCreateRequest value =
            BimWorkerProtocolJson.Deserialize<MultipartCreateRequest>(json);
        string rewritten = BimWorkerProtocolJson.Serialize(value);

        AssertJsonEquivalent(json, rewritten);
    }

    [Fact]
    public void UploadFinalizeGoldenRoundTripsStructurally()
    {
        string json = ReadGolden("upload-finalize.json");

        MultipartFinalizeResponse value =
            BimWorkerProtocolJson.Deserialize<MultipartFinalizeResponse>(json);
        string rewritten = BimWorkerProtocolJson.Serialize(value);

        AssertJsonEquivalent(json, rewritten);
    }

    [Fact]
    public void PublicationReadyGoldenRoundTripsStructurally()
    {
        string json = ReadGolden("publication-ready.json");

        PublicationStatusResponse value =
            BimWorkerProtocolJson.Deserialize<PublicationStatusResponse>(json);
        string rewritten = BimWorkerProtocolJson.Serialize(value);

        AssertJsonEquivalent(json, rewritten);
    }

    [Fact]
    public void CleanupAcknowledgementGoldenRoundTripsStructurally()
    {
        string json = ReadGolden("cleanup-ack-request.json");

        CleanupAcknowledgementRequest value =
            BimWorkerProtocolJson.Deserialize<CleanupAcknowledgementRequest>(json);
        string rewritten = BimWorkerProtocolJson.Serialize(value);

        AssertJsonEquivalent(json, rewritten);
    }

    [Fact]
    public void CleanupAcknowledgementResponseGoldenRoundTripsStructurally()
    {
        string json = ReadGolden("cleanup-ack-response.json");

        CleanupAcknowledgementResponse value =
            BimWorkerProtocolJson.Deserialize<CleanupAcknowledgementResponse>(json);
        string rewritten = BimWorkerProtocolJson.Serialize(value);

        AssertJsonEquivalent(json, rewritten);
    }

    [Fact]
    public void UnknownErrorGoldenRoundTripsStructurally()
    {
        string json = ReadGolden("error-unknown.json");

        ErrorEnvelope value =
            BimWorkerProtocolJson.Deserialize<ErrorEnvelope>(json);
        string rewritten = BimWorkerProtocolJson.Serialize(value);

        Assert.Null(value.KnownCode);
        AssertJsonEquivalent(json, rewritten);
    }

    private static string ReadGolden(string fileName)
    {
        return File.ReadAllText(
            Path.Combine(AppContext.BaseDirectory, "golden", fileName));
    }

    private static void AssertJsonEquivalent(string expected, string actual)
    {
        JsonNode? expectedNode = JsonNode.Parse(expected);
        JsonNode? actualNode = JsonNode.Parse(actual);

        Assert.True(
            JsonNode.DeepEquals(expectedNode, actualNode),
            $"Expected structurally equivalent JSON.\nExpected: {expected}\nActual: {actual}");
    }
}
