namespace Zhuoyu.Bim.WorkerNode.Core;

public sealed record AttemptBinding(
    string NodeId,
    string AttemptHandle,
    long LeaseEpoch,
    string FencingTokenDigest)
{
    private string nodeId = ValidateNodeId(NodeId);
    private string attemptHandle = ValidateAttemptHandle(AttemptHandle);
    private long leaseEpoch = ValidateLeaseEpoch(LeaseEpoch);
    private string fencingTokenDigest = ValidateFencingTokenDigest(
        FencingTokenDigest);

    public string NodeId
    {
        get => nodeId;
        init => nodeId = ValidateNodeId(value);
    }

    public string AttemptHandle
    {
        get => attemptHandle;
        init => attemptHandle = ValidateAttemptHandle(value);
    }

    public long LeaseEpoch
    {
        get => leaseEpoch;
        init => leaseEpoch = ValidateLeaseEpoch(value);
    }

    public string FencingTokenDigest
    {
        get => fencingTokenDigest;
        init => fencingTokenDigest = ValidateFencingTokenDigest(value);
    }

    private static string ValidateNodeId(string? value)
    {
        return IsOpaqueHandle(value, "bimnode_")
            ? value!
            : throw new ArgumentException(
                "Node identity must be an opaque bimnode_ handle.",
                "nodeId");
    }

    private static string ValidateAttemptHandle(string? value)
    {
        return IsOpaqueHandle(value, "bimattempt_")
            ? value!
            : throw new ArgumentException(
                "Attempt identity must be an opaque bimattempt_ handle.",
                "attemptHandle");
    }

    private static long ValidateLeaseEpoch(long value)
    {
        return value > 0
            ? value
            : throw new ArgumentOutOfRangeException(
                "leaseEpoch",
                value,
                "Lease epoch must be positive.");
    }

    private static string ValidateFencingTokenDigest(string? value)
    {
        return IsLowercaseSha256(value)
            ? value!
            : throw new ArgumentException(
                "Fencing token digest must be a lowercase SHA-256 digest.",
                "fencingTokenDigest");
    }

    private static bool IsOpaqueHandle(string? value, string prefix)
    {
        if (value is null
            || !value.StartsWith(prefix, StringComparison.Ordinal))
        {
            return false;
        }

        ReadOnlySpan<char> suffix = value.AsSpan(prefix.Length);
        return suffix.Length == 64
            && IsLowercaseHex(suffix);
    }

    private static bool IsLowercaseSha256(string? value)
    {
        return value is { Length: 64 }
            && IsLowercaseHex(value);
    }

    private static bool IsLowercaseHex(ReadOnlySpan<char> value)
    {
        foreach (char character in value)
        {
            if (character is not (>= '0' and <= '9')
                and not (>= 'a' and <= 'f'))
            {
                return false;
            }
        }

        return true;
    }
}
