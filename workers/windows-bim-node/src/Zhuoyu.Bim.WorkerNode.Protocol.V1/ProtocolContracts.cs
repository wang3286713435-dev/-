using System.Text.Json.Serialization;
using System.Text.RegularExpressions;

namespace Zhuoyu.Bim.WorkerNode.Protocol.V1;

public static class BimWorkerProtocolV1
{
    public const string Version = "bim-worker-control/1";

    public const string ExactSourcePackageSchemaVersion =
        "bim-lw-artifact-set/3";
}

public sealed record Metadata
{
    [JsonConstructor]
    public Metadata(string? contractVersion, string? requestId, DateTimeOffset sentAt)
    {
        if (!StringComparer.Ordinal.Equals(
            contractVersion,
            BimWorkerProtocolV1.Version))
        {
            throw new ArgumentException(
                $"contractVersion must be {BimWorkerProtocolV1.Version}.",
                nameof(contractVersion));
        }

        ContractVersion = contractVersion;
        RequestId = ProtocolValidation.RequireHandle(
            requestId,
            "bimrequest_",
            nameof(requestId));
        SentAt = sentAt;
    }

    [JsonInclude]
    [JsonRequired]
    public string ContractVersion { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string RequestId { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public DateTimeOffset SentAt { get; private init; }
}

public sealed record WorkerBinding
{
    [JsonConstructor]
    public WorkerBinding(
        string? nodeId,
        string? attemptHandle,
        long leaseEpoch,
        string? fencingTokenDigest)
    {
        NodeId = ProtocolValidation.RequireHandle(
            nodeId,
            "bimnode_",
            nameof(nodeId));
        AttemptHandle = ProtocolValidation.RequireHandle(
            attemptHandle,
            "bimattempt_",
            nameof(attemptHandle));
        LeaseEpoch = ProtocolValidation.RequirePositive(
            leaseEpoch,
            nameof(leaseEpoch));
        FencingTokenDigest = ProtocolValidation.RequireDigest(
            fencingTokenDigest,
            nameof(fencingTokenDigest));
    }

    [JsonInclude]
    [JsonRequired]
    public string NodeId { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string AttemptHandle { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public long LeaseEpoch { get; private init; }

    [JsonInclude]
    [JsonRequired]
    public string FencingTokenDigest { get; private init; }
}

internal static partial class ProtocolValidation
{
    internal const long MaxCrossLanguageSafeInteger = 9_007_199_254_740_991L;

    [GeneratedRegex("^[0-9a-f]{64}$", RegexOptions.CultureInvariant)]
    private static partial Regex Sha256Regex();

    [GeneratedRegex("^[A-Z][A-Z0-9_]{0,63}$", RegexOptions.CultureInvariant)]
    private static partial Regex ProviderIdRegex();

    [GeneratedRegex("^[A-Z][A-Z0-9_]{0,95}$", RegexOptions.CultureInvariant)]
    private static partial Regex FailureCodeRegex();

    [GeneratedRegex("^[0-9a-f]{32}$", RegexOptions.CultureInvariant)]
    private static partial Regex TraceIdRegex();

    internal static string RequireHandle(
        string? value,
        string prefix,
        string parameterName)
    {
        if (value is null
            || !value.StartsWith(prefix, StringComparison.Ordinal)
            || !Sha256Regex().IsMatch(value.AsSpan(prefix.Length)))
        {
            throw new ArgumentException(
                $"{parameterName} must be an opaque {prefix} handle.",
                parameterName);
        }

        return value;
    }

    internal static string RequireCredential(
        string? value,
        string prefix,
        string parameterName)
    {
        try
        {
            return RequireHandle(value, prefix, parameterName);
        }
        catch (ArgumentException)
        {
            throw new ArgumentException(
                $"{parameterName} must be an opaque 256-bit credential.",
                parameterName);
        }
    }

    internal static string RequireDigest(string? value, string parameterName)
    {
        if (value is null || !Sha256Regex().IsMatch(value))
        {
            throw new ArgumentException(
                $"{parameterName} must be a lowercase SHA-256 digest.",
                parameterName);
        }

        return value;
    }

    internal static long RequirePositive(long value, string parameterName)
    {
        if (value <= 0)
        {
            throw new ArgumentOutOfRangeException(
                parameterName,
                value,
                $"{parameterName} must be positive.");
        }

        return value;
    }

    internal static string RequireProviderId(string? value, string parameterName)
    {
        if (value is null || !ProviderIdRegex().IsMatch(value))
        {
            throw new ArgumentException(
                $"{parameterName} must be a stable uppercase identifier.",
                parameterName);
        }

        return value;
    }

    internal static string RequireFailureCode(string? value, string parameterName)
    {
        if (value is null || !FailureCodeRegex().IsMatch(value))
        {
            throw new ArgumentException(
                $"{parameterName} must be a stable uppercase protocol code.",
                parameterName);
        }

        return value;
    }

    internal static string RequireTraceId(string? value, string parameterName)
    {
        if (value is null || !TraceIdRegex().IsMatch(value))
        {
            throw new ArgumentException(
                $"{parameterName} must be a server-issued 32-character hex value.",
                parameterName);
        }

        return value;
    }

    internal static string RequireSafeText(
        string? value,
        string parameterName,
        int maxLength)
    {
        string normalized = value?.Trim()
            ?? throw new ArgumentException(
                $"{parameterName} is required.",
                parameterName);
        if (normalized.Length is 0 || normalized.Length > maxLength)
        {
            throw new ArgumentException(
                $"{parameterName} must contain between one and {maxLength} characters.",
                parameterName);
        }

        if (normalized.Any(char.IsControl))
        {
            throw new ArgumentException(
                $"{parameterName} must not contain control characters.",
                parameterName);
        }

        return normalized;
    }
}
