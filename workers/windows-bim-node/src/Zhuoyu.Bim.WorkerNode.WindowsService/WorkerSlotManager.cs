namespace Zhuoyu.Bim.WorkerNode.WindowsService;

public enum WorkerSlotKind
{
    RVT_CONVERSION,
    IFC_CONVERSION,
    SOURCE_DOWNLOAD,
    ARTIFACT_UPLOAD,
}

public sealed record WorkerSlotLimits(
    int RvtConversions = 1,
    int IfcConversions = 1,
    int SourceDownloads = 2,
    int ArtifactUploads = 2)
{
    public WorkerSlotLimits Validate()
    {
        if (RvtConversions is < 0 or > 4
            || IfcConversions is < 0 or > 4
            || SourceDownloads is < 1 or > 8
            || ArtifactUploads is < 1 or > 8)
        {
            throw new ArgumentOutOfRangeException(
                nameof(WorkerSlotLimits),
                "Conversion slots must be between zero and four, and transfer slots between one and eight.");
        }

        return this;
    }
}

public sealed class WorkerSlotManager : IDisposable
{
    private readonly IReadOnlyDictionary<WorkerSlotKind, SemaphoreSlim> slots;
    private readonly IReadOnlySet<WorkerSlotKind> disabledKinds;
    private int disposed;

    public WorkerSlotManager(WorkerSlotLimits limits)
    {
        ArgumentNullException.ThrowIfNull(limits);
        WorkerSlotLimits safe = limits.Validate();
        slots = new Dictionary<WorkerSlotKind, SemaphoreSlim>
        {
            [WorkerSlotKind.RVT_CONVERSION] = NewSlot(safe.RvtConversions),
            [WorkerSlotKind.IFC_CONVERSION] = NewSlot(safe.IfcConversions),
            [WorkerSlotKind.SOURCE_DOWNLOAD] = NewSlot(safe.SourceDownloads),
            [WorkerSlotKind.ARTIFACT_UPLOAD] = NewSlot(safe.ArtifactUploads),
        };
        var disabled = new HashSet<WorkerSlotKind>();
        if (safe.RvtConversions == 0)
        {
            disabled.Add(WorkerSlotKind.RVT_CONVERSION);
        }
        if (safe.IfcConversions == 0)
        {
            disabled.Add(WorkerSlotKind.IFC_CONVERSION);
        }
        disabledKinds = disabled;
    }

    public async ValueTask<IDisposable> AcquireAsync(
        WorkerSlotKind kind,
        CancellationToken cancellationToken)
    {
        ObjectDisposedException.ThrowIf(
            Volatile.Read(ref disposed) != 0,
            this);
        if (!slots.TryGetValue(kind, out SemaphoreSlim? slot))
        {
            throw new ArgumentOutOfRangeException(nameof(kind), kind, null);
        }
        if (disabledKinds.Contains(kind))
        {
            throw new InvalidOperationException(
                $"{kind} is disabled on this worker node.");
        }

        await slot.WaitAsync(cancellationToken).ConfigureAwait(false);
        return new SlotLease(slot);
    }

    public void Dispose()
    {
        if (Interlocked.Exchange(ref disposed, 1) != 0)
        {
            return;
        }

        foreach (SemaphoreSlim slot in slots.Values)
        {
            slot.Dispose();
        }
    }

    private static SemaphoreSlim NewSlot(int count) =>
        count == 0 ? new SemaphoreSlim(0, 1) : new SemaphoreSlim(count, count);

    private sealed class SlotLease(SemaphoreSlim slot) : IDisposable
    {
        private SemaphoreSlim? current = slot;

        public void Dispose() => Interlocked.Exchange(ref current, null)?.Release();
    }
}
