using System.Net.Security;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;

namespace Zhuoyu.Bim.WorkerNode.Core;

public sealed record WindowsBimWorkerClientOptions
{
    public WindowsBimWorkerClientOptions(
        Uri gatewayBaseAddress,
        string certificateThumbprint,
        StoreLocation certificateStoreLocation = StoreLocation.LocalMachine)
    {
        GatewayBaseAddress = gatewayBaseAddress
            ?? throw new ArgumentNullException(nameof(gatewayBaseAddress));
        if (!StringComparer.OrdinalIgnoreCase.Equals(
            gatewayBaseAddress.Scheme,
            Uri.UriSchemeHttps))
        {
            throw new ArgumentException(
                "The BIM worker gateway must use HTTPS.",
                nameof(gatewayBaseAddress));
        }
        if (!gatewayBaseAddress.IsAbsoluteUri
            || !string.IsNullOrEmpty(gatewayBaseAddress.Query)
            || !string.IsNullOrEmpty(gatewayBaseAddress.Fragment)
            || !string.IsNullOrEmpty(gatewayBaseAddress.UserInfo))
        {
            throw new ArgumentException(
                "The BIM worker gateway base address is invalid.",
                nameof(gatewayBaseAddress));
        }
        string normalized = certificateThumbprint?
            .Replace(" ", string.Empty, StringComparison.Ordinal)
            .ToUpperInvariant()
            ?? string.Empty;
        if (normalized.Length is not 40 and not 64
            || normalized.Any(value => !Uri.IsHexDigit(value)))
        {
            throw new ArgumentException(
                "The Windows certificate thumbprint is invalid.",
                nameof(certificateThumbprint));
        }
        CertificateThumbprint = normalized;
        CertificateStoreLocation = certificateStoreLocation;
    }

    public Uri GatewayBaseAddress { get; }

    public string CertificateThumbprint { get; }

    public StoreLocation CertificateStoreLocation { get; }

    public override string ToString() =>
        $"WindowsBimWorkerClientOptions {{ GatewayBaseAddress = {GatewayBaseAddress}, CertificateThumbprint = [REDACTED], CertificateStoreLocation = {CertificateStoreLocation} }}";
}

internal static class WindowsDeviceCertificateHttpClient
{
    private const string ClientAuthenticationOid = "1.3.6.1.5.5.7.3.2";

    internal static HttpClient Create(
        WindowsBimWorkerClientOptions options)
    {
        ArgumentNullException.ThrowIfNull(options);
        if (!OperatingSystem.IsWindows())
        {
            throw new PlatformNotSupportedException(
                "The production BIM worker client requires Windows Certificate Store.");
        }
        X509Certificate2 certificate = LoadCertificate(options);
        var client = new HttpClient(CreateHandler(certificate), disposeHandler: true)
        {
            BaseAddress = options.GatewayBaseAddress,
            Timeout = Timeout.InfiniteTimeSpan,
        };
        return client;
    }

    internal static HttpClientHandler CreateHandler(
        X509Certificate2 certificate)
    {
        RequireUsableClientCertificate(certificate, DateTimeOffset.UtcNow);
        var handler = new HttpClientHandler
        {
            AllowAutoRedirect = false,
            ClientCertificateOptions = ClientCertificateOption.Manual,
            CheckCertificateRevocationList = true,
            UseCookies = false,
        };
        handler.ClientCertificates.Add(certificate);
        return handler;
    }

#if WORKERNODE_TEST_BUILD
    internal static bool IsTrustedServer(SslPolicyErrors errors) =>
        errors == SslPolicyErrors.None;
#endif

    internal static void RequireUsableClientCertificate(
        X509Certificate2? certificate,
        DateTimeOffset now)
    {
        if (certificate is null
            || !certificate.HasPrivateKey
            || now < certificate.NotBefore.ToUniversalTime()
            || now >= certificate.NotAfter.ToUniversalTime()
            || !HasClientAuthenticationUsage(certificate))
        {
            throw new InvalidOperationException(
                "A valid Windows device client certificate is required.");
        }
    }

    private static X509Certificate2 LoadCertificate(
        WindowsBimWorkerClientOptions safe)
    {
        using var store = new X509Store(
            StoreName.My,
            safe.CertificateStoreLocation);
        store.Open(OpenFlags.ReadOnly | OpenFlags.OpenExistingOnly);
        X509Certificate2Collection matches = store.Certificates.Find(
            X509FindType.FindByThumbprint,
            safe.CertificateThumbprint,
            validOnly: false);
        if (matches.Count != 1)
        {
            throw new InvalidOperationException(
                "Exactly one Windows device certificate is required.");
        }
        X509Certificate2 selected = matches[0];
        RequireUsableClientCertificate(selected, DateTimeOffset.UtcNow);
        return selected;
    }

    private static bool HasClientAuthenticationUsage(
        X509Certificate2 certificate)
    {
        X509EnhancedKeyUsageExtension? usage = certificate.Extensions
            .OfType<X509EnhancedKeyUsageExtension>()
            .SingleOrDefault();
        return usage is not null
            && usage.EnhancedKeyUsages.Cast<Oid>()
                .Any(oid => StringComparer.Ordinal.Equals(
                    oid.Value,
                    ClientAuthenticationOid));
    }
}
