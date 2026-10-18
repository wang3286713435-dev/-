namespace Zhuoyu.Bim.WorkerNode.Core;

internal static class ContractValueValidation
{
    internal static string RequireOpaqueHandle(
        string? value,
        string prefix,
        string parameterName)
    {
        if (value is null || !value.StartsWith(prefix, StringComparison.Ordinal))
        {
            throw new ArgumentException(
                $"{parameterName} must be an opaque {prefix} handle.",
                parameterName);
        }

        ReadOnlySpan<char> suffix = value.AsSpan(prefix.Length);
        if (suffix.Length != 64 || !IsLowercaseHex(suffix))
        {
            throw new ArgumentException(
                $"{parameterName} must be an opaque {prefix} handle.",
                parameterName);
        }

        return value;
    }

    internal static string RequireLowercaseSha256(
        string? value,
        string parameterName)
    {
        if (value is not { Length: 64 } || !IsLowercaseHex(value))
        {
            throw new ArgumentException(
                $"{parameterName} must be a lowercase SHA-256 digest.",
                parameterName);
        }

        return value;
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
