using System.Net.Http.Headers;

namespace Zhuoyu.Bim.WorkerNode.Core;

internal sealed class BimWorkerTrustedHttpTransport : IDisposable
{
    private readonly HttpClient client;

    public BimWorkerTrustedHttpTransport(
        WindowsBimWorkerClientOptions options)
    {
        client = WindowsDeviceCertificateHttpClient.Create(options);
        RequireDeviceCertificateOnly(client);
    }

#if WORKERNODE_TEST_BUILD
    internal BimWorkerTrustedHttpTransport(HttpClient testClient)
    {
        client = testClient
            ?? throw new ArgumentNullException(nameof(testClient));
        RequireDeviceCertificateOnly(client);
    }
#endif

    internal HttpClient Client => client;

    public void Dispose() => client.Dispose();

    private static void RequireDeviceCertificateOnly(HttpClient candidate)
    {
        Uri baseAddress = candidate.BaseAddress
            ?? throw new InvalidOperationException(
                "The trusted gateway HTTPS base address is required.");
        if (!StringComparer.OrdinalIgnoreCase.Equals(
            baseAddress.Scheme,
            Uri.UriSchemeHttps))
        {
            throw new InvalidOperationException(
                "The trusted gateway requires HTTPS.");
        }

        HttpRequestHeaders headers = candidate.DefaultRequestHeaders;
        if (headers.Authorization is not null
            || headers.Contains("X-Bim-Node-Id"))
        {
            throw new InvalidOperationException(
                "The trusted gateway accepts only the injected device certificate.");
        }
    }
}
