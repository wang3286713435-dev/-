using Zhuoyu.Bim.WorkerNode.WindowsService;
using Xunit;

namespace Zhuoyu.Bim.WorkerNode.WindowsService.Tests;

public sealed class WorkerSlotManagerTests
{
    [Fact]
    public async Task DefaultIfcSlotSerializesTwoConversions()
    {
        using var manager = new WorkerSlotManager(new WorkerSlotLimits());
        using IDisposable first = await manager.AcquireAsync(
            WorkerSlotKind.IFC_CONVERSION,
            CancellationToken.None);
        Task<IDisposable> second = manager.AcquireAsync(
                WorkerSlotKind.IFC_CONVERSION,
                CancellationToken.None)
            .AsTask();

        Assert.False(second.IsCompleted);
        first.Dispose();

        using IDisposable acquired = await second.WaitAsync(TimeSpan.FromSeconds(1));
    }

    [Fact]
    public async Task DefaultTransferSlotsAllowTwoConcurrentOperations()
    {
        using var manager = new WorkerSlotManager(new WorkerSlotLimits());

        using IDisposable first = await manager.AcquireAsync(
            WorkerSlotKind.SOURCE_DOWNLOAD,
            CancellationToken.None);
        using IDisposable second = await manager.AcquireAsync(
            WorkerSlotKind.SOURCE_DOWNLOAD,
            CancellationToken.None);
        using var cancellation = new CancellationTokenSource(
            TimeSpan.FromMilliseconds(50));

        await Assert.ThrowsAnyAsync<OperationCanceledException>(() =>
            manager.AcquireAsync(
                    WorkerSlotKind.SOURCE_DOWNLOAD,
                    cancellation.Token)
                .AsTask());
    }

    [Fact]
    public async Task DisabledRvtCapabilityFailsWithoutWaiting()
    {
        using var manager = new WorkerSlotManager(
            new WorkerSlotLimits(RvtConversions: 0));

        await Assert.ThrowsAsync<InvalidOperationException>(() =>
            manager.AcquireAsync(
                    WorkerSlotKind.RVT_CONVERSION,
                    CancellationToken.None)
                .AsTask());
    }

    [Fact]
    public void RejectsUnsafeConcurrencyLimits()
    {
        Assert.Throws<ArgumentOutOfRangeException>(() =>
            new WorkerSlotManager(new WorkerSlotLimits(IfcConversions: 5)));
        Assert.Throws<ArgumentOutOfRangeException>(() =>
            new WorkerSlotManager(new WorkerSlotLimits(SourceDownloads: 0)));
    }
}
