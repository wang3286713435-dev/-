using Zhuoyu.Bim.WorkerNode.Core;

namespace Zhuoyu.Bim.WorkerNode.WindowsService;

internal sealed class CoreWorkerServiceRuntimeFactory(
    ServiceConfiguration configuration,
    IWorkerAttemptHost host) : IWorkerServiceRuntimeFactory
{
    private readonly ServiceConfiguration configuration = configuration
        ?? throw new ArgumentNullException(nameof(configuration));
    private readonly IWorkerAttemptHost host = host
        ?? throw new ArgumentNullException(nameof(host));

    public IWorkerServiceRuntime Create() => new CoreWorkerServiceRuntime(
        BimWorkerNodeRuntime.CreateForWindowsService(
            configuration.Client,
            configuration.ToRuntimeOptions(),
            host));
}

internal sealed class CoreWorkerServiceRuntime(BimWorkerNodeRuntime runtime)
    : IWorkerServiceRuntime
{
    private readonly BimWorkerNodeRuntime runtime = runtime
        ?? throw new ArgumentNullException(nameof(runtime));

    public Task<WorkerRegistrationResult> RegisterAsync(
        WorkerNodeCapabilityReport report,
        CancellationToken cancellationToken) =>
        runtime.RegisterAsync(report, cancellationToken);

    public Task<IReadOnlyList<WorkerRecoveryResult>> RecoverAsync(
        CancellationToken cancellationToken) =>
        runtime.RecoverAsync(cancellationToken);

    public Task<WorkerHeartbeatResult> HeartbeatAsync(
        WorkerResourceCapacity resources,
        CancellationToken cancellationToken) =>
        runtime.HeartbeatAsync(resources, cancellationToken);

    public Task<WorkerCycleResult> TryRunOneAsync(
        WorkerClaimCapacity capacity,
        CancellationToken cancellationToken) =>
        runtime.TryRunOneAsync(capacity, cancellationToken);

    public Task DrainAsync(
        WorkerDrainReason reason,
        CancellationToken cancellationToken) =>
        runtime.DrainAsync(reason, cancellationToken);

    public ValueTask DisposeAsync() => runtime.DisposeAsync();
}
