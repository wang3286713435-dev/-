using System.Text.Json;
using System.Text.Json.Nodes;
using Zhuoyu.Bim.WorkerNode.Protocol.V1;
using Xunit;

namespace Zhuoyu.Bim.WorkerNode.Protocol.V1.Tests;

public sealed class StrictJsonTests
{
    [Fact]
    public void UnknownAdditiveFieldsAreIgnoredAtEveryObjectLevel()
    {
        JsonObject root = ReadGoldenObject("upload-finalize.json");
        root["futureTopLevel"] = "allowed";
        root["metadata"]!.AsObject()["futureMetadataField"] = 17;

        MultipartFinalizeResponse value =
            BimWorkerProtocolJson.Deserialize<MultipartFinalizeResponse>(
                root.ToJsonString());

        Assert.Equal(FinalizeState.UPLOAD_COMPLETE, value.State);
    }

    [Fact]
    public void MissingRequiredFieldIsRejectedEvenForAValueType()
    {
        JsonObject root = ReadGoldenObject("upload-finalize.json");
        root.Remove("idempotentReplay");

        Assert.Throws<JsonException>(
            () => BimWorkerProtocolJson.Deserialize<MultipartFinalizeResponse>(
                root.ToJsonString()));
    }

    [Fact]
    public void MissingRequiredFieldIsRejectedEvenWhenNullIsAllowed()
    {
        JsonObject root = ReadGoldenObject("claim-response.json");
        root.Remove("retryAfter");

        Assert.Throws<JsonException>(
            () => BimWorkerProtocolJson.Deserialize<AttemptClaimResponse>(
                root.ToJsonString()));
    }

    [Fact]
    public void DuplicateNestedFieldIsRejected()
    {
        string json = ReadGoldenText("upload-finalize.json").Replace(
            "\"contractVersion\": \"bim-worker-control/1\",",
            "\"contractVersion\": \"bim-worker-control/1\",\n"
                + "    \"contractVersion\": \"bim-worker-control/1\",",
            StringComparison.Ordinal);

        Assert.Throws<JsonException>(
            () => BimWorkerProtocolJson.Deserialize<MultipartFinalizeResponse>(json));
    }

    [Fact]
    public void TrailingJsonValueIsRejected()
    {
        string json = ReadGoldenText("upload-finalize.json") + "\n{}";

        Assert.Throws<JsonException>(
            () => BimWorkerProtocolJson.Deserialize<MultipartFinalizeResponse>(json));
    }

    [Fact]
    public void FrozenEnumTokensAreCaseSensitiveStrings()
    {
        JsonObject root = ReadGoldenObject("upload-finalize.json");
        root["state"] = "upload_complete";

        Assert.Throws<JsonException>(
            () => BimWorkerProtocolJson.Deserialize<MultipartFinalizeResponse>(
                root.ToJsonString()));
    }

    [Fact]
    public void LegacyIfcBimProfileNormalizesToBimView()
    {
        JsonObject root = ReadGoldenObject("claim-response.json");
        root["execution"]!.AsObject()["desiredProfile"] = "IFC_BIM";

        AttemptClaimResponse value =
            BimWorkerProtocolJson.Deserialize<AttemptClaimResponse>(
                root.ToJsonString());
        JsonObject rewritten = JsonNode.Parse(
            BimWorkerProtocolJson.Serialize(value))!.AsObject();

        Assert.Equal(BimProfile.BIM_VIEW, value.Execution!.DesiredProfile);
        Assert.Equal(
            "BIM_VIEW",
            rewritten["execution"]!["desiredProfile"]!.GetValue<string>());
    }

    [Fact]
    public void DateTimeOffsetAlwaysSerializesAsAStableUtcInstant()
    {
        var metadata = new Metadata(
            BimWorkerProtocolV1.Version,
            "bimrequest_" + new string('a', 64),
            new DateTimeOffset(
                2026,
                8,
                8,
                8,
                0,
                0,
                TimeSpan.FromHours(8)));

        JsonObject json = JsonNode.Parse(
            BimWorkerProtocolJson.Serialize(metadata))!.AsObject();

        Assert.Equal("2026-08-08T00:00:00Z", json["sentAt"]!.GetValue<string>());
    }

    [Fact]
    public void InstantRejectsANonIsoDateTimeSeparator()
    {
        JsonObject root = ReadGoldenObject("upload-finalize.json");
        root["serverTime"] = "2026-08-08 00:00:02Z";

        Assert.Throws<JsonException>(
            () => BimWorkerProtocolJson.Deserialize<MultipartFinalizeResponse>(
                root.ToJsonString()));
    }

    [Fact]
    public void CredentialsNeverAppearInToString()
    {
        AttemptClaimResponse claim =
            BimWorkerProtocolJson.Deserialize<AttemptClaimResponse>(
                ReadGoldenText("claim-response.json"));
        MultipartCreateRequest create =
            BimWorkerProtocolJson.Deserialize<MultipartCreateRequest>(
                ReadGoldenText("upload-create.json"));
        PublicationStatusResponse publication =
            BimWorkerProtocolJson.Deserialize<PublicationStatusResponse>(
                ReadGoldenText("publication-ready.json"));
        CleanupAcknowledgementRequest acknowledgement =
            BimWorkerProtocolJson.Deserialize<CleanupAcknowledgementRequest>(
                ReadGoldenText("cleanup-ack-request.json"));

        Assert.DoesNotContain(
            claim.ClaimedAttempt!.AttemptCredential,
            claim.ToString(),
            StringComparison.Ordinal);
        Assert.DoesNotContain(
            create.AttemptCredential,
            create.ToString(),
            StringComparison.Ordinal);
        Assert.DoesNotContain(
            publication.CleanupAuthorization!.CleanupCredential,
            publication.ToString(),
            StringComparison.Ordinal);
        Assert.DoesNotContain(
            acknowledgement.CleanupCredential,
            acknowledgement.ToString(),
            StringComparison.Ordinal);
    }

    [Fact]
    public void UploadCreateRejectsAnythingOtherThanTheExactNineSlots()
    {
        JsonObject root = ReadGoldenObject("upload-create.json");
        root["members"]!.AsArray().RemoveAt(8);

        ArgumentException error = Assert.Throws<ArgumentException>(
            () => BimWorkerProtocolJson.Deserialize<MultipartCreateRequest>(
                root.ToJsonString()));

        Assert.Contains("canonical", error.Message, StringComparison.OrdinalIgnoreCase);
    }

    [Fact]
    public void CleanupAuthorizationMustMatchTheExactPublicationIdentity()
    {
        JsonObject root = ReadGoldenObject("publication-ready.json");
        root["cleanupAuthorization"]!.AsObject()["batchHandle"] =
            "bimbatch_" + new string('a', 64);

        ArgumentException error = Assert.Throws<ArgumentException>(
            () => BimWorkerProtocolJson.Deserialize<PublicationStatusResponse>(
                root.ToJsonString()));

        Assert.Contains("identity", error.Message, StringComparison.OrdinalIgnoreCase);
    }

    private static JsonObject ReadGoldenObject(string fileName)
    {
        return JsonNode.Parse(ReadGoldenText(fileName))!.AsObject();
    }

    private static string ReadGoldenText(string fileName)
    {
        return File.ReadAllText(
            Path.Combine(AppContext.BaseDirectory, "golden", fileName));
    }
}
