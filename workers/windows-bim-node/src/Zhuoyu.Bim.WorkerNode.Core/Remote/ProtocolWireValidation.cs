using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;
using Zhuoyu.Bim.WorkerNode.Protocol.V1;

namespace Zhuoyu.Bim.WorkerNode.Core;

internal static partial class ProtocolWireValidation
{
    internal const int MaximumPartBytes = 64 * 1024 * 1024;

    [GeneratedRegex("^[0-9a-f]{64}$", RegexOptions.CultureInvariant)]
    private static partial Regex DigestPattern();

    internal static string RequireHandle(
        string? value,
        string prefix,
        string parameterName)
    {
        if (value is null
            || !value.StartsWith(prefix, StringComparison.Ordinal)
            || !DigestPattern().IsMatch(value.AsSpan(prefix.Length)))
        {
            throw new ArgumentException(
                $"{parameterName} must be an opaque {prefix} handle.",
                parameterName);
        }

        return value;
    }

    internal static string RequireDigest(string? value, string parameterName)
    {
        if (value is null || !DigestPattern().IsMatch(value))
        {
            throw new ArgumentException(
                $"{parameterName} must be a lowercase SHA-256 digest.",
                parameterName);
        }

        return value;
    }

    internal static Metadata NewMetadata(TimeProvider timeProvider)
    {
        byte[] random = RandomNumberGenerator.GetBytes(32);
        return new Metadata(
            BimWorkerProtocolV1.Version,
            "bimrequest_" + Convert.ToHexString(random).ToLowerInvariant(),
            timeProvider.GetUtcNow());
    }

    internal static bool FixedDigestEquals(string left, string right) =>
        CryptographicOperations.FixedTimeEquals(
            Encoding.ASCII.GetBytes(left),
            Encoding.ASCII.GetBytes(right));
}
