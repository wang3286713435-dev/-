using System.Net;
using System.Net.Http.Headers;
using System.Security.Cryptography;
using System.Text;
using Zhuoyu.Bim.WorkerNode.Protocol.V1;

namespace Zhuoyu.Bim.WorkerNode.Core;

public sealed record ArtifactUploadFile(
    UploadSlot Slot,
    string RelativePath);

public sealed record ArtifactUploadCommand(
    WorkerAttemptContext Attempt,
    string CommandHandle,
    string InventoryDigest,
    IReadOnlyList<UploadMember> Members,
    IReadOnlyList<ArtifactUploadFile> Files);

public sealed record ArtifactUploadResult(
    string BatchHandle,
    string CommandHandle,
    FinalizeState State,
    string InventoryDigest,
    bool IdempotentReplay);

public sealed partial class BimWorkerTrustedClient
{
    public async Task<ArtifactUploadResult> UploadArtifactPackageAsync(
        ArtifactUploadCommand command,
        CancellationToken cancellationToken)
    {
        ArgumentNullException.ThrowIfNull(command);
        ValidatedUpload upload = await ValidateUploadAsync(
            command,
            cancellationToken).ConfigureAwait(false);
        MultipartCreateResponse session = await CreateUploadSessionAsync(
            command,
            cancellationToken).ConfigureAwait(false);

        if (!session.RequiresUpload)
        {
            try
            {
                MultipartFinalizeResponse existing = await FinalizeUploadAsync(
                    command,
                    session,
                    cancellationToken).ConfigureAwait(false);
                return Finalized(existing);
            }
            catch (BimWorkerTrustedClientException unknown) when (
                StringComparer.Ordinal.Equals(
                    unknown.Code,
                    "UPLOAD_FINALIZE_OUTCOME_UNKNOWN"))
            {
                return OutcomeUnknown(command, session);
            }
        }

        foreach (UploadMember member in command.Members)
        {
            UploadObjectTarget target = session.Targets.Single(
                candidate => candidate.Slot == member.Slot);
            string path = upload.Paths[member.Slot];
            await UploadOneMemberAsync(
                command,
                session,
                target,
                member,
                path,
                cancellationToken).ConfigureAwait(false);
        }

        try
        {
            MultipartFinalizeResponse finalized = await FinalizeUploadAsync(
                command,
                session,
                cancellationToken).ConfigureAwait(false);
            return Finalized(finalized);
        }
        catch (BimWorkerTrustedClientException unknown) when (
            StringComparer.Ordinal.Equals(
                unknown.Code,
                "UPLOAD_FINALIZE_OUTCOME_UNKNOWN"))
        {
            return OutcomeUnknown(command, session);
        }
    }

    private static ArtifactUploadResult Finalized(
        MultipartFinalizeResponse finalized) => new(
            finalized.BatchHandle,
            finalized.CommandHandle,
            finalized.State,
            finalized.InventoryDigest,
            finalized.IdempotentReplay);

    private static ArtifactUploadResult OutcomeUnknown(
        ArtifactUploadCommand command,
        MultipartCreateResponse session) => new(
            session.BatchHandle,
            command.CommandHandle,
            FinalizeState.OUTCOME_UNKNOWN,
            command.InventoryDigest,
            false);

    private MultipartCreateRequest NewCreateRequest(
        ArtifactUploadCommand command) => new(
            ProtocolWireValidation.NewMetadata(timeProvider),
            command.Attempt.Binding,
            command.Attempt.AttemptCredential,
            ProtocolWireValidation.RequireHandle(
                command.CommandHandle,
                "bimcmd_",
                nameof(command.CommandHandle)),
            BimWorkerProtocolV1.ExactSourcePackageSchemaVersion,
            command.Members,
            ProtocolWireValidation.RequireDigest(
            command.InventoryDigest,
                nameof(command.InventoryDigest)));

    private async Task<MultipartCreateResponse> CreateUploadSessionAsync(
        ArtifactUploadCommand command,
        CancellationToken cancellationToken)
    {
        for (int attempt = 1; attempt <= 3; attempt++)
        {
            MultipartCreateRequest request = NewCreateRequest(command);
            try
            {
                MultipartCreateResponse response = await PostJsonAsync<
                    MultipartCreateRequest,
                    MultipartCreateResponse>(
                        BimWorkerRemoteRoutes.ArtifactUploads,
                        request,
                        cancellationToken).ConfigureAwait(false);
                RequireCreateResponse(response, request);
                return response;
            }
            catch (HttpRequestException)
            {
                cancellationToken.ThrowIfCancellationRequested();
                if (attempt == 3) break;
                // A fresh requestId plus the stable commandHandle reconciles a
                // response lost after the server committed create.
            }
        }

        throw new BimWorkerTrustedClientException(
            "UPLOAD_CREATE_OUTCOME_UNKNOWN");
    }

    private async Task UploadOneMemberAsync(
        ArtifactUploadCommand command,
        MultipartCreateResponse session,
        UploadObjectTarget target,
        UploadMember member,
        string path,
        CancellationToken cancellationToken)
    {
        await using var input = new FileStream(
            path,
            FileMode.Open,
            FileAccess.Read,
            FileShare.Read,
            bufferSize: 1024 * 1024,
            FileOptions.Asynchronous | FileOptions.SequentialScan);
        using IncrementalHash uploadedDigest = IncrementalHash.CreateHash(
            HashAlgorithmName.SHA256);
        long offset = 0;
        int partNumber = 1;
        while (offset < member.SizeBytes)
        {
            int length = checked((int)Math.Min(
                session.PartSizeBytes,
                member.SizeBytes - offset));
            byte[] bytes = new byte[length];
            await ReadExactAsync(input, bytes, cancellationToken)
                .ConfigureAwait(false);
            string digest = Convert.ToHexString(
                SHA256.HashData(bytes)).ToLowerInvariant();
            uploadedDigest.AppendData(bytes);
            await SendPartWithRetryAsync(
                command,
                session,
                target,
                member,
                partNumber,
                offset,
                bytes,
                digest,
                offset + length == member.SizeBytes,
                cancellationToken).ConfigureAwait(false);
            offset += length;
            partNumber++;
        }
        if (input.ReadByte() >= 0)
        {
            throw new BimWorkerTrustedClientException(
                "ARTIFACT_SIZE_MISMATCH");
        }
        string actualDigest = Convert.ToHexString(
            uploadedDigest.GetHashAndReset()).ToLowerInvariant();
        if (!ProtocolWireValidation.FixedDigestEquals(
            actualDigest,
            member.ContentSha256))
        {
            throw new BimWorkerTrustedClientException(
                "ARTIFACT_DIGEST_MISMATCH");
        }
    }

    private async Task SendPartWithRetryAsync(
        ArtifactUploadCommand command,
        MultipartCreateResponse session,
        UploadObjectTarget target,
        UploadMember member,
        int partNumber,
        long offset,
        byte[] bytes,
        string digest,
        bool finalPart,
        CancellationToken cancellationToken)
    {
        for (int attempt = 1; attempt <= 3; attempt++)
        {
            var request = new PartUploadRequest(
                ProtocolWireValidation.NewMetadata(timeProvider),
                command.Attempt.Binding,
                session.SessionHandle,
                session.UploadCredential,
                member.Slot,
                target.ObjectHandle,
                partNumber,
                offset,
                bytes.Length,
                digest,
                finalPart);
            try
            {
                PartUploadResponse response = await SendPartAsync(
                    request,
                    bytes,
                    cancellationToken).ConfigureAwait(false);
                RequirePartResponse(response, request);
                return;
            }
            catch (HttpRequestException)
            {
                cancellationToken.ThrowIfCancellationRequested();
                if (attempt == 3) break;
                // The part identity and digest stay stable while requestId is
                // refreshed, allowing the server to return the committed
                // receipt when only the response was lost.
            }
        }

        throw new BimWorkerTrustedClientException(
            "UPLOAD_PART_OUTCOME_UNKNOWN");
    }

    private async Task<MultipartFinalizeResponse> FinalizeUploadAsync(
        ArtifactUploadCommand command,
        MultipartCreateResponse session,
        CancellationToken cancellationToken)
    {
        for (int attempt = 1; attempt <= 3; attempt++)
        {
            var request = new MultipartFinalizeRequest(
                ProtocolWireValidation.NewMetadata(timeProvider),
                command.Attempt.Binding,
                command.Attempt.AttemptCredential,
                session.SessionHandle,
                session.UploadCredential,
                session.BatchHandle,
                command.CommandHandle,
                command.InventoryDigest);
            try
            {
                MultipartFinalizeResponse response = await PostJsonAsync<
                    MultipartFinalizeRequest,
                    MultipartFinalizeResponse>(
                        BimWorkerRemoteRoutes.ArtifactFinalize(
                            session.SessionHandle),
                        request,
                        cancellationToken).ConfigureAwait(false);
                RequireFinalizeResponse(response, request);
                return response;
            }
            catch (HttpRequestException)
            {
                cancellationToken.ThrowIfCancellationRequested();
                if (attempt == 3) break;
                // commandHandle, batch and inventory stay stable; only the
                // transport requestId changes for safe reconciliation.
            }
            catch (BimWorkerTrustedClientException transient) when (
                IsFinalizeOutcomeUnknown(transient))
            {
                cancellationToken.ThrowIfCancellationRequested();
                if (attempt == 3) break;
                // The server may have committed READY after the response
                // boundary failed. Re-submit only the stable finalize command;
                // never resend the already verified 8+1 members here.
            }
        }

        throw new BimWorkerTrustedClientException(
            "UPLOAD_FINALIZE_OUTCOME_UNKNOWN");
    }

    private static bool IsFinalizeOutcomeUnknown(
        BimWorkerTrustedClientException failure)
    {
        if (StringComparer.Ordinal.Equals(
            failure.Code,
            BimWorkerErrorCode.PUBLICATION_OUTCOME_UNKNOWN.ToString()))
        {
            return true;
        }
        if (!failure.Code.StartsWith("HTTP_5", StringComparison.Ordinal)
            || failure.Code.Length != 8)
        {
            return false;
        }
        return int.TryParse(
            failure.Code.AsSpan(5),
            System.Globalization.NumberStyles.None,
            System.Globalization.CultureInfo.InvariantCulture,
            out int status)
            && status is >= 500 and <= 599;
    }

    private async Task<PartUploadResponse> SendPartAsync(
        PartUploadRequest request,
        byte[] bytes,
        CancellationToken cancellationToken)
    {
        using var multipart = new MultipartFormDataContent();
        var metadata = new StringContent(
            BimWorkerProtocolJson.Serialize(request),
            Encoding.UTF8,
            "application/json");
        var content = new ByteArrayContent(bytes);
        content.Headers.ContentType = new MediaTypeHeaderValue(
            "application/octet-stream");
        multipart.Add(metadata, "metadata");
        multipart.Add(content, "content", "part.bin");
        using var message = new HttpRequestMessage(
            HttpMethod.Post,
            BimWorkerRemoteRoutes.ArtifactParts(request.SessionHandle))
        {
            Content = multipart,
        };
        message.Headers.Accept.Add(
            new MediaTypeWithQualityHeaderValue("application/json"));
        using HttpResponseMessage response = await transport.Client.SendAsync(
            message,
            HttpCompletionOption.ResponseHeadersRead,
            cancellationToken).ConfigureAwait(false);
        if (!response.IsSuccessStatusCode)
        {
            throw BimWorkerTrustedClientException.Http(response.StatusCode);
        }
        string json = await response.Content.ReadAsStringAsync(
            cancellationToken).ConfigureAwait(false);
        try
        {
            return BimWorkerProtocolJson.Deserialize<PartUploadResponse>(json);
        }
        catch (Exception error) when (
            error is System.Text.Json.JsonException
            or ArgumentException
            or InvalidOperationException)
        {
            throw new BimWorkerTrustedClientException(
                "PROTOCOL_RESPONSE_INVALID");
        }
    }

    private async Task<ValidatedUpload> ValidateUploadAsync(
        ArtifactUploadCommand command,
        CancellationToken cancellationToken)
    {
        WorkerAttemptContext attempt = command.Attempt
            ?? throw new ArgumentNullException(nameof(command.Attempt));
        _ = attempt;
        UploadSlot[] slots = Enum.GetValues<UploadSlot>();
        if (!command.Members.Select(member => member.Slot).SequenceEqual(slots)
            || !command.Files.Select(file => file.Slot).SequenceEqual(slots))
        {
            throw new ArgumentException(
                "The package must contain the canonical eight plus one slots.",
                nameof(command));
        }

        var paths = new Dictionary<UploadSlot, string>();
        foreach ((UploadMember member, ArtifactUploadFile file) in
            command.Members.Zip(command.Files))
        {
            cancellationToken.ThrowIfCancellationRequested();
            string path = ResolveOwnedPath(file.RelativePath);
            if (!File.Exists(path))
            {
                throw new BimWorkerTrustedClientException(
                    "ARTIFACT_FILE_MISSING");
            }
            var info = new FileInfo(path);
            if (info.Length != member.SizeBytes)
            {
                throw new BimWorkerTrustedClientException(
                    "ARTIFACT_SIZE_MISMATCH");
            }
            await using FileStream input = File.OpenRead(path);
            string digest = Convert.ToHexString(
                await SHA256.HashDataAsync(input, cancellationToken)
                    .ConfigureAwait(false)).ToLowerInvariant();
            if (!ProtocolWireValidation.FixedDigestEquals(
                digest,
                member.ContentSha256))
            {
                throw new BimWorkerTrustedClientException(
                    "ARTIFACT_DIGEST_MISMATCH");
            }
            paths.Add(member.Slot, path);
        }
        return new ValidatedUpload(paths);
    }

    private static void RequireCreateResponse(
        MultipartCreateResponse response,
        MultipartCreateRequest request)
    {
        RequireResponseMetadata(response.Metadata, request.Metadata);
        RequireExactBinding(response.Binding, request.Binding);
        ProtocolWireValidation.RequireHandle(
            response.BatchHandle,
            "bimbatch_",
            "batchHandle");
        ProtocolWireValidation.RequireHandle(
            response.SessionHandle,
            "bimupload_",
            "sessionHandle");
        ProtocolWireValidation.RequireHandle(
            response.UploadCredential,
            "bimuploadcred_",
            "uploadCredential");
        if (response.PartSizeBytes < 1
            || response.PartSizeBytes > ProtocolWireValidation.MaximumPartBytes
            || response.Targets.Count != Enum.GetValues<UploadSlot>().Length
            || !response.Targets.Select(target => target.Slot)
                .SequenceEqual(Enum.GetValues<UploadSlot>())
            || response.Targets.Select(target => target.ObjectHandle)
                .Distinct(StringComparer.Ordinal).Count() != response.Targets.Count)
        {
            throw new BimWorkerTrustedClientException(
                "UPLOAD_SESSION_INVALID");
        }
        foreach (UploadObjectTarget target in response.Targets)
        {
            ProtocolWireValidation.RequireHandle(
                target.ObjectHandle,
                "bimuploadobject_",
                "objectHandle");
        }
    }

    private static void RequirePartResponse(
        PartUploadResponse response,
        PartUploadRequest request)
    {
        RequireResponseMetadata(response.Metadata, request.Metadata);
        RequireExactBinding(response.Binding, request.Binding);
        ProtocolWireValidation.RequireHandle(
            response.PartReceiptHandle,
            "bimpart_",
            "partReceiptHandle");
        if (!StringComparer.Ordinal.Equals(
                response.SessionHandle,
                request.SessionHandle)
            || response.Slot != request.Slot
            || !StringComparer.Ordinal.Equals(
                response.ObjectHandle,
                request.ObjectHandle)
            || response.PartNumber != request.PartNumber
            || response.NextOffset != request.Offset + request.Length)
        {
            throw new BimWorkerTrustedClientException(
                "UPLOAD_PART_RECEIPT_MISMATCH");
        }
    }

    private static void RequireFinalizeResponse(
        MultipartFinalizeResponse response,
        MultipartFinalizeRequest request)
    {
        RequireResponseMetadata(response.Metadata, request.Metadata);
        RequireExactBinding(response.Binding, request.Binding);
        if (!StringComparer.Ordinal.Equals(
                response.BatchHandle,
                request.BatchHandle)
            || !StringComparer.Ordinal.Equals(
                response.CommandHandle,
                request.CommandHandle)
            || !ProtocolWireValidation.FixedDigestEquals(
                response.InventoryDigest,
                request.InventoryDigest))
        {
            throw new BimWorkerTrustedClientException(
                "UPLOAD_FINALIZE_MISMATCH");
        }
    }

    private static void RequireResponseMetadata(
        Metadata response,
        Metadata request)
    {
        if (!StringComparer.Ordinal.Equals(
            response.RequestId,
            request.RequestId))
        {
            throw new BimWorkerTrustedClientException(
                "RESPONSE_REQUEST_MISMATCH");
        }
    }

    private static void RequireExactBinding(
        WorkerBinding actual,
        WorkerBinding expected)
    {
        if (actual != expected)
        {
            throw new BimWorkerTrustedClientException(
                "ATTEMPT_BINDING_MISMATCH");
        }
    }

    private static async Task ReadExactAsync(
        Stream input,
        byte[] bytes,
        CancellationToken cancellationToken)
    {
        int offset = 0;
        while (offset < bytes.Length)
        {
            int read = await input.ReadAsync(
                bytes.AsMemory(offset),
                cancellationToken).ConfigureAwait(false);
            if (read == 0)
            {
                throw new BimWorkerTrustedClientException(
                    "ARTIFACT_SIZE_MISMATCH");
            }
            offset += read;
        }
    }

    private sealed record ValidatedUpload(
        IReadOnlyDictionary<UploadSlot, string> Paths);
}
