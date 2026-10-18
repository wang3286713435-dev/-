namespace Zhuoyu.Bim.WorkerNode.Protocol.V1;

/// <summary>
/// Server-owned wire statuses. The spelling is frozen by the Java contract.
/// </summary>
public enum ServerAttemptStatus
{
    QUEUED,
    RUNNING,
    VALIDATING,
    PUBLISHING,
    SUCCEEDED,
    RETRYABLE_FAILED,
    FINAL_FAILED,
    OUTCOME_UNKNOWN,
    CANCELED,
    SUPERSEDED,
}

/// <summary>
/// Protocol-local status vocabulary. This intentionally does not reference Core.
/// </summary>
public enum LocalAttemptStatus
{
    QUEUED,
    RUNNING,
    VALIDATING,
    PUBLISHING,
    SUCCEEDED,
    RETRYABLE_FAILED,
    FINAL_FAILED,
    OUTCOME_UNKNOWN,
    CANCELLED,
    SUPERSEDED,
}

public static class AttemptStatusMapper
{
    public static LocalAttemptStatus FromWire(ServerAttemptStatus status)
    {
        return status switch
        {
            ServerAttemptStatus.QUEUED => LocalAttemptStatus.QUEUED,
            ServerAttemptStatus.RUNNING => LocalAttemptStatus.RUNNING,
            ServerAttemptStatus.VALIDATING => LocalAttemptStatus.VALIDATING,
            ServerAttemptStatus.PUBLISHING => LocalAttemptStatus.PUBLISHING,
            ServerAttemptStatus.SUCCEEDED => LocalAttemptStatus.SUCCEEDED,
            ServerAttemptStatus.RETRYABLE_FAILED =>
                LocalAttemptStatus.RETRYABLE_FAILED,
            ServerAttemptStatus.FINAL_FAILED => LocalAttemptStatus.FINAL_FAILED,
            ServerAttemptStatus.OUTCOME_UNKNOWN =>
                LocalAttemptStatus.OUTCOME_UNKNOWN,
            ServerAttemptStatus.CANCELED => LocalAttemptStatus.CANCELLED,
            ServerAttemptStatus.SUPERSEDED => LocalAttemptStatus.SUPERSEDED,
            _ => throw new ArgumentOutOfRangeException(nameof(status), status, null),
        };
    }

    public static LocalAttemptStatus FromWireValue(string? value)
    {
        if (!Enum.TryParse(
            value,
            ignoreCase: false,
            out ServerAttemptStatus status)
            || !Enum.IsDefined(status))
        {
            throw new ArgumentException(
                $"Unknown server attempt status: {value ?? "<null>"}.",
                nameof(value));
        }

        return FromWire(status);
    }

    public static ServerAttemptStatus ToWire(LocalAttemptStatus status)
    {
        return status switch
        {
            LocalAttemptStatus.QUEUED => ServerAttemptStatus.QUEUED,
            LocalAttemptStatus.RUNNING => ServerAttemptStatus.RUNNING,
            LocalAttemptStatus.VALIDATING => ServerAttemptStatus.VALIDATING,
            LocalAttemptStatus.PUBLISHING => ServerAttemptStatus.PUBLISHING,
            LocalAttemptStatus.SUCCEEDED => ServerAttemptStatus.SUCCEEDED,
            LocalAttemptStatus.RETRYABLE_FAILED =>
                ServerAttemptStatus.RETRYABLE_FAILED,
            LocalAttemptStatus.FINAL_FAILED => ServerAttemptStatus.FINAL_FAILED,
            LocalAttemptStatus.OUTCOME_UNKNOWN =>
                ServerAttemptStatus.OUTCOME_UNKNOWN,
            LocalAttemptStatus.CANCELLED => ServerAttemptStatus.CANCELED,
            LocalAttemptStatus.SUPERSEDED => ServerAttemptStatus.SUPERSEDED,
            _ => throw new ArgumentOutOfRangeException(nameof(status), status, null),
        };
    }

    public static string ToWireValue(LocalAttemptStatus status)
    {
        return ToWire(status).ToString();
    }
}
