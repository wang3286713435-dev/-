using System.Security.Cryptography.X509Certificates;
using Xunit;
using Zhuoyu.Bim.WorkerNode.Protocol.V1;
using Zhuoyu.Bim.WorkerNode.Core;

namespace Zhuoyu.Bim.WorkerNode.TrustedClient.Tests;

public sealed class CredentialRedactionTests
{
    [Fact]
    public void LocalDiagnosticStringsNeverExposeCredentialsOrThumbprint()
    {
        WorkerAttemptContext attempt = TestProtocol.Attempt();
        string ticket = TestProtocol.Handle("bimticket_", '5');
        string sessionCredential = TestProtocol.Handle("bimsession_", '6');
        string uploadCredential = TestProtocol.Handle("bimuploadcred_", '7');
        string thumbprint = new('A', 64);
        Metadata metadata = new(
            BimWorkerProtocolV1.Version,
            TestProtocol.Handle("bimrequest_", '8'),
            DateTimeOffset.Parse("2026-08-08T00:00:00Z"));
        var options = new WindowsBimWorkerClientOptions(
            new Uri("https://datahub.internal/"),
            thumbprint,
            StoreLocation.LocalMachine);
        object[] diagnostics =
        [
            attempt,
            options,
            new ExportTicketRequest(
                metadata,
                attempt.Binding,
                attempt.AttemptCredential),
            new TicketExchangeRequest(
                ticket,
                TestProtocol.Handle("bimissuer_", '9'),
                attempt.AttemptCredential,
                attempt.Binding.NodeId,
                attempt.Binding.AttemptHandle,
                attempt.Binding.LeaseEpoch,
                attempt.Binding.FencingTokenDigest),
            new RangeRequest(
                sessionCredential,
                TestProtocol.Handle("bimissuer_", '9'),
                attempt.AttemptCredential,
                attempt.Binding.NodeId,
                attempt.Binding.AttemptHandle,
                attempt.Binding.LeaseEpoch,
                attempt.Binding.FencingTokenDigest,
                0,
                1024),
            new PartUploadRequest(
                metadata,
                attempt.Binding,
                TestProtocol.Handle("bimupload_", 'a'),
                uploadCredential,
                UploadSlot.FRAGMENTS_MODEL,
                TestProtocol.Handle("bimuploadobject_", 'b'),
                1,
                0,
                1024,
                TestProtocol.Digest('c'),
                true),
            new MultipartFinalizeRequest(
                metadata,
                attempt.Binding,
                attempt.AttemptCredential,
                TestProtocol.Handle("bimupload_", 'a'),
                uploadCredential,
                TestProtocol.Handle("bimbatch_", 'd'),
                TestProtocol.Handle("bimcmd_", 'e'),
                TestProtocol.Digest('f')),
        ];

        string combined = string.Join(
            Environment.NewLine,
            diagnostics.Select(value => value.ToString()));

        Assert.DoesNotContain(attempt.AttemptCredential, combined);
        Assert.DoesNotContain(ticket, combined);
        Assert.DoesNotContain(sessionCredential, combined);
        Assert.DoesNotContain(uploadCredential, combined);
        Assert.DoesNotContain(thumbprint, combined);
        Assert.Contains("[REDACTED]", combined);
    }
}
