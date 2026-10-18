using System.Text.Json.Serialization;

namespace Zhuoyu.Bim.WorkerNode.Protocol.V1;

public enum RequiredAction
{
    NONE,
    RE_REGISTER,
    RENEW_CERTIFICATE,
    UPGRADE_AGENT,
    RECLAIM_ATTEMPT,
    RESTART_TRANSFER,
    STOP_ATTEMPT,
    DRAIN_NODE,
}

public enum BimWorkerErrorCode
{
    PROTOCOL_VERSION_UNSUPPORTED,
    PROTOCOL_MESSAGE_INVALID,
    REQUEST_REPLAYED,
    NODE_NOT_REGISTERED,
    NODE_IDENTITY_MISMATCH,
    NODE_CERTIFICATE_EXPIRED,
    NODE_CERTIFICATE_REVOKED,
    NODE_DRAINING,
    NODE_CAPABILITY_MISMATCH,
    NODE_RESOURCE_LIMIT,
    AGENT_UPGRADE_REQUIRED,
    CLOCK_SKEW_TOO_LARGE,
    ATTEMPT_NOT_AVAILABLE,
    ATTEMPT_NOT_RUNNING,
    ATTEMPT_BINDING_MISMATCH,
    ATTEMPT_CREDENTIAL_INVALID,
    ATTEMPT_CANCELED,
    LEASE_EXPIRED,
    LEASE_EPOCH_MISMATCH,
    FENCING_TOKEN_MISMATCH,
    SOURCE_BINDING_CHANGED,
    EXPORT_TICKET_INVALID,
    EXPORT_TICKET_EXPIRED,
    EXPORT_TICKET_REPLAYED,
    TRANSFER_SESSION_INVALID,
    TRANSFER_SESSION_EXPIRED,
    TRANSFER_SESSION_INSTANCE_MISMATCH,
    TRANSFER_RANGE_OUT_OF_ORDER,
    TRANSFER_RANGE_TOO_LARGE,
    TRANSFER_RANGE_NOT_SATISFIABLE,
    TRANSFER_BACKPRESSURE,
    UPLOAD_SESSION_INVALID,
    UPLOAD_SESSION_EXPIRED,
    UPLOAD_SESSION_REPLAYED,
    UPLOAD_PART_OUT_OF_ORDER,
    UPLOAD_PART_TOO_LARGE,
    UPLOAD_PART_MISMATCH,
    UPLOAD_INCOMPLETE,
    UPLOAD_BACKPRESSURE,
    ARTIFACT_SET_INVALID,
    ARTIFACT_SET_DIGEST_MISMATCH,
    PUBLICATION_NOT_READY,
    PUBLICATION_REJECTED,
    PUBLICATION_OUTCOME_UNKNOWN,
    CLEANUP_AUTHORIZATION_INVALID,
    CLEANUP_AUTHORIZATION_EXPIRED,
    CLEANUP_AUTHORIZATION_MISMATCH,
    CLEANUP_ACK_REPLAYED,
}

public sealed record ErrorEnvelope
{
    [JsonConstructor]
    public ErrorEnvelope(
        Metadata? metadata,
        string? rawCode,
        string? message,
        bool retryable,
        long? retryAfterSeconds,
        string? traceId,
        RequiredAction requiredAction,
        DateTimeOffset serverTime)
    {
        Metadata = metadata ?? throw new ArgumentNullException(nameof(metadata));
        RawCode = ProtocolValidation.RequireFailureCode(rawCode, nameof(rawCode));
        Message = ProtocolValidation.RequireSafeText(message, nameof(message), 512);
        if (retryAfterSeconds is <= 0)
        {
            throw new ArgumentOutOfRangeException(
                nameof(retryAfterSeconds),
                retryAfterSeconds,
                "retryAfterSeconds must be positive when present.");
        }

        if (!retryable && retryAfterSeconds is not null)
        {
            throw new ArgumentException(
                "A non-retryable error cannot carry retryAfterSeconds.",
                nameof(retryAfterSeconds));
        }

        Retryable = retryable;
        RetryAfterSeconds = retryAfterSeconds;
        TraceId = ProtocolValidation.RequireTraceId(traceId, nameof(traceId));
        RequiredAction = Enum.IsDefined(requiredAction)
            ? requiredAction
            : throw new ArgumentOutOfRangeException(nameof(requiredAction));
        ServerTime = serverTime;
    }

    [JsonInclude]
    [JsonRequired]
    public Metadata Metadata { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string RawCode { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string Message { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public bool Retryable { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public long? RetryAfterSeconds { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string TraceId { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public RequiredAction RequiredAction { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public DateTimeOffset ServerTime { get; private init; }

    [JsonIgnore]
    public BimWorkerErrorCode? KnownCode
    {
        get
        {
            return Enum.TryParse(
                RawCode,
                ignoreCase: false,
                out BimWorkerErrorCode code)
                && Enum.IsDefined(code)
                    ? code
                    : null;
        }
    }
}
