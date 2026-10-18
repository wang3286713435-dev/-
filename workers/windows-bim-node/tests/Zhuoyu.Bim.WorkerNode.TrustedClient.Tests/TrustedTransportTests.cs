using System.Net;
using System.Net.Http.Headers;
using System.Net.Security;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using Xunit;
using Zhuoyu.Bim.WorkerNode.Core;

namespace Zhuoyu.Bim.WorkerNode.TrustedClient.Tests;

public sealed class TrustedTransportTests
{
    [Fact]
    public void RejectsEmployeeAuthorizationOnInjectedClient()
    {
        var http = new HttpClient(new NeverCalledHandler())
        {
            BaseAddress = new Uri("https://datahub.internal/"),
        };
        http.DefaultRequestHeaders.Authorization =
            new AuthenticationHeaderValue("Bearer", "employee-secret");

        Assert.Throws<InvalidOperationException>(
            () => new BimWorkerTrustedHttpTransport(
                http));
    }

    [Fact]
    public void RejectsCallerSelectedNodeIdentityHeader()
    {
        var http = new HttpClient(new NeverCalledHandler())
        {
            BaseAddress = new Uri("https://datahub.internal/"),
        };
        http.DefaultRequestHeaders.Add("X-Bim-Node-Id", "forged-node");

        Assert.Throws<InvalidOperationException>(
            () => new BimWorkerTrustedHttpTransport(
                http));
    }

    [Fact]
    public void ProductionFactoryRejectsMissingClientCertificate()
    {
        Assert.Throws<InvalidOperationException>(() =>
            WindowsDeviceCertificateHttpClient.RequireUsableClientCertificate(
                null,
                DateTimeOffset.UtcNow));
    }

    [Theory]
    [InlineData(SslPolicyErrors.RemoteCertificateChainErrors)]
    [InlineData(SslPolicyErrors.RemoteCertificateNameMismatch)]
    [InlineData(
        SslPolicyErrors.RemoteCertificateChainErrors
        | SslPolicyErrors.RemoteCertificateNameMismatch)]
    public void ProductionServerPolicyRejectsUntrustedOrWrongHost(
        SslPolicyErrors errors)
    {
        Assert.False(WindowsDeviceCertificateHttpClient.IsTrustedServer(
            errors));
        Assert.True(WindowsDeviceCertificateHttpClient.IsTrustedServer(
            SslPolicyErrors.None));
    }

    [Fact]
    public void ProductionHandlerDisablesRedirectAndCarriesClientCertificate()
    {
        using X509Certificate2 certificate = CreateClientCertificate();
        using HttpClientHandler handler =
            WindowsDeviceCertificateHttpClient.CreateHandler(certificate);

        Assert.False(handler.AllowAutoRedirect);
        Assert.Null(handler.ServerCertificateCustomValidationCallback);
        Assert.Single(handler.ClientCertificates);
        Assert.Equal(
            certificate.GetCertHashString(),
            handler.ClientCertificates[0].GetCertHashString());
    }

    private static X509Certificate2 CreateClientCertificate()
    {
        using RSA rsa = RSA.Create(2048);
        var request = new CertificateRequest(
            "CN=zhuoyu-test-node",
            rsa,
            HashAlgorithmName.SHA256,
            RSASignaturePadding.Pkcs1);
        request.CertificateExtensions.Add(new X509EnhancedKeyUsageExtension(
            new OidCollection
            {
                new Oid("1.3.6.1.5.5.7.3.2"),
            },
            critical: true));
        return request.CreateSelfSigned(
            DateTimeOffset.UtcNow.AddMinutes(-1),
            DateTimeOffset.UtcNow.AddMinutes(10));
    }

    private sealed class NeverCalledHandler : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(
            HttpRequestMessage request,
            CancellationToken cancellationToken)
        {
            throw new InvalidOperationException("HTTP must not be called.");
        }
    }
}
