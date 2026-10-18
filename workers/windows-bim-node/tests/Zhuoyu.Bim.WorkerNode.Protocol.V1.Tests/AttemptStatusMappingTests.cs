using Zhuoyu.Bim.WorkerNode.Protocol.V1;
using Xunit;

namespace Zhuoyu.Bim.WorkerNode.Protocol.V1.Tests;

public sealed class AttemptStatusMappingTests
{
    [Fact]
    public void WireCanceledMapsExplicitlyToLocalCancelledAndBack()
    {
        Assert.Equal(
            LocalAttemptStatus.CANCELLED,
            AttemptStatusMapper.FromWire(ServerAttemptStatus.CANCELED));
        Assert.Equal(
            LocalAttemptStatus.CANCELLED,
            AttemptStatusMapper.FromWireValue("CANCELED"));
        Assert.Equal(
            ServerAttemptStatus.CANCELED,
            AttemptStatusMapper.ToWire(LocalAttemptStatus.CANCELLED));
        Assert.Equal(
            "CANCELED",
            AttemptStatusMapper.ToWireValue(LocalAttemptStatus.CANCELLED));
        Assert.Throws<ArgumentException>(
            () => AttemptStatusMapper.FromWireValue("CANCELLED"));
    }
}
