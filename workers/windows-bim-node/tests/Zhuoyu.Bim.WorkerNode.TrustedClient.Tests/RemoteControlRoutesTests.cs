using Xunit;
using Zhuoyu.Bim.WorkerNode.Core;

namespace Zhuoyu.Bim.WorkerNode.TrustedClient.Tests;

public sealed class RemoteControlRoutesTests
{
    [Fact]
    public void ExposesTheFrozenNodeDrainRoute()
    {
        Assert.Equal(
            "/api/internal/bim-worker/v1/nodes:drain",
            BimWorkerRemoteRoutes.NodeDrain);
    }

    [Fact]
    public void ExposesTheFrozenCancelAcknowledgementRoute()
    {
        string attempt = TestProtocol.Handle("bimattempt_", 'c');

        Assert.Equal(
            "/api/internal/bim-worker/v1/attempts/" + attempt
            + "/cancel-acknowledgements",
            BimWorkerRemoteRoutes.AttemptCancelAcknowledgements(attempt));
    }

    [Fact]
    public void KeepsTerminalCleanupAuthorizationSeparateFromPublicationCleanup()
    {
        string attempt = TestProtocol.Handle("bimattempt_", 'd');

        Assert.Equal(
            "/api/internal/bim-worker/v1/attempts/" + attempt
            + "/terminal-cleanup-authorization",
            BimWorkerRemoteRoutes.AttemptTerminalCleanupAuthorization(attempt));
        Assert.NotEqual(
            BimWorkerRemoteRoutes.CleanupAuthorization(attempt),
            BimWorkerRemoteRoutes.AttemptTerminalCleanupAuthorization(attempt));
    }

    [Fact]
    public void KeepsTerminalCleanupAcknowledgementSeparateFromPublicationCleanup()
    {
        string attempt = TestProtocol.Handle("bimattempt_", 'e');

        Assert.Equal(
            "/api/internal/bim-worker/v1/attempts/" + attempt
            + "/terminal-cleanup-acknowledgements",
            BimWorkerRemoteRoutes.AttemptTerminalCleanupAcknowledgements(attempt));
        Assert.NotEqual(
            BimWorkerRemoteRoutes.CleanupAcknowledgements(attempt),
            BimWorkerRemoteRoutes.AttemptTerminalCleanupAcknowledgements(attempt));
    }

    [Fact]
    public void ExposesTheCurrentFrozenControlPlaneRoutes()
    {
        string attempt = TestProtocol.Handle("bimattempt_", 'a');

        Assert.Equal(
            "/api/internal/bim-worker/v1/nodes:register",
            BimWorkerRemoteRoutes.NodeRegistration);
        Assert.Equal(
            "/api/internal/bim-worker/v1/nodes:heartbeat",
            BimWorkerRemoteRoutes.NodeHeartbeat);
        Assert.Equal(
            "/api/internal/bim-worker/v1/attempts:claim",
            BimWorkerRemoteRoutes.AttemptClaim);
        Assert.Equal(
            "/api/internal/bim-worker/v1/attempts/" + attempt + ":heartbeat",
            BimWorkerRemoteRoutes.AttemptLeaseRenew(attempt));
        Assert.Equal(
            "/api/internal/bim-worker/v1/attempts/" + attempt + ":final-status",
            BimWorkerRemoteRoutes.AttemptFinalStatus(attempt));
        Assert.Equal(
            "/api/internal/bim-worker/v1/attempts:recover",
            BimWorkerRemoteRoutes.AttemptRecovery);
    }
}
