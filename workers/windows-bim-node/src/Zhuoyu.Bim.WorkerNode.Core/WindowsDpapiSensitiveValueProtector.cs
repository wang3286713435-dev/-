using System.Security.Cryptography;
using System.Text;
using System.Runtime.Versioning;

namespace Zhuoyu.Bim.WorkerNode.Core;

internal enum WindowsDpapiScope
{
    CurrentUser,
    LocalMachine,
}

internal sealed class WindowsDpapiSensitiveValueProtector
    : ISensitiveValueProtector
{
    private const string CurrentUserPrefix = "dpapi-v1:current-user:";
    private const string LocalMachinePrefix = "dpapi-v1:local-machine:";
    private readonly WindowsDpapiScope scope;

    public WindowsDpapiSensitiveValueProtector(WindowsDpapiScope scope)
    {
        if (!Enum.IsDefined(scope))
        {
            throw new ArgumentOutOfRangeException(nameof(scope));
        }

        this.scope = scope;
    }

    public string Protect(string plaintext, string purpose)
    {
        if (!OperatingSystem.IsWindows())
        {
            throw new PlatformNotSupportedException(
                "Windows DPAPI is required for production attempt persistence.");
        }

        ArgumentNullException.ThrowIfNull(plaintext);
        byte[] cleartext = Encoding.UTF8.GetBytes(plaintext);
        byte[] entropy = PurposeEntropy(purpose);
        try
        {
            byte[] protectedBytes = ProtectedData.Protect(
                cleartext,
                entropy,
                DataProtectionScope());
            try
            {
                return Prefix() + Convert.ToBase64String(protectedBytes);
            }
            finally
            {
                CryptographicOperations.ZeroMemory(protectedBytes);
            }
        }
        finally
        {
            CryptographicOperations.ZeroMemory(cleartext);
            CryptographicOperations.ZeroMemory(entropy);
        }
    }

    public string Unprotect(string protectedValue, string purpose)
    {
        if (!OperatingSystem.IsWindows())
        {
            throw new PlatformNotSupportedException(
                "Windows DPAPI is required for production attempt persistence.");
        }

        ArgumentNullException.ThrowIfNull(protectedValue);
        string prefix = Prefix();
        if (!protectedValue.StartsWith(prefix, StringComparison.Ordinal))
        {
            throw new CryptographicException(
                "DPAPI payload scope or version does not match this protector.");
        }

        byte[] ciphertext;
        try
        {
            ciphertext = Convert.FromBase64String(protectedValue[prefix.Length..]);
        }
        catch (FormatException error)
        {
            throw new CryptographicException("DPAPI payload is not valid base64.", error);
        }

        byte[] entropy = PurposeEntropy(purpose);
        try
        {
            byte[] cleartext = ProtectedData.Unprotect(
                ciphertext,
                entropy,
                DataProtectionScope());
            try
            {
                return Encoding.UTF8.GetString(cleartext);
            }
            finally
            {
                CryptographicOperations.ZeroMemory(cleartext);
            }
        }
        finally
        {
            CryptographicOperations.ZeroMemory(ciphertext);
            CryptographicOperations.ZeroMemory(entropy);
        }
    }

    private static byte[] PurposeEntropy(string purpose)
    {
        if (string.IsNullOrWhiteSpace(purpose))
        {
            throw new ArgumentException("Protection purpose is required.", nameof(purpose));
        }

        return SHA256.HashData(Encoding.UTF8.GetBytes(purpose));
    }

    [SupportedOSPlatform("windows")]
    private DataProtectionScope DataProtectionScope()
    {
        return scope == WindowsDpapiScope.CurrentUser
            ? System.Security.Cryptography.DataProtectionScope.CurrentUser
            : System.Security.Cryptography.DataProtectionScope.LocalMachine;
    }

    private string Prefix()
    {
        return scope == WindowsDpapiScope.CurrentUser
            ? CurrentUserPrefix
            : LocalMachinePrefix;
    }

}
