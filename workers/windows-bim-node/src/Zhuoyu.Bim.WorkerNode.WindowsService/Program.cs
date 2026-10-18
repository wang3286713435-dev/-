using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.Hosting;
using Zhuoyu.Bim.WorkerNode.Core;

namespace Zhuoyu.Bim.WorkerNode.WindowsService;

internal static class Program
{
    private const int NotConfiguredExitCode = 78;

    public static int Main(string[] args)
    {
        if (!OperatingSystem.IsWindows())
        {
            WriteFailClosed("PLATFORM_NOT_SUPPORTED");
            return NotConfiguredExitCode;
        }

        try
        {
            HostApplicationBuilder builder = Host.CreateApplicationBuilder(args);
            ServiceConfiguration configuration = ServiceConfiguration.Load(
                builder.Configuration.GetRequiredSection("BimWorker"));
            IIfcCanonicalConfigRegistry registry =
                IfcCanonicalConfigLoader.Load(configuration.Node);

            builder.Services.AddWindowsService(options =>
                options.ServiceName = "Zhuoyu BIM Worker Node");
            builder.Services.AddSingleton(configuration);
            builder.Services.AddSingleton(TimeProvider.System);
            builder.Services.AddSingleton(registry);
            builder.Services.AddSingleton(
                _ => new WorkerSlotManager(configuration.Slots));
            builder.Services.AddSingleton(_ =>
                WindowsAttemptWorkspace.CreateForWindowsService(
                    configuration.Node.WorkspaceRoot,
                    configuration.Node.QuarantineRoot,
                    configuration.Node.WindowsServiceSid!));
            builder.Services.AddSingleton<IIfcHostAttemptStateStore>(_ =>
                new DpapiIfcHostAttemptStateStore(
                    configuration.StateRoot,
                    configuration.Node.NodeId,
                    configuration.Node.WindowsServiceSid!));
            builder.Services.AddSingleton<IIfcHostAdapter>(provider =>
                new WslIfcHostAdapter(
                    CreateIfcAdapterOptions(
                        configuration.Node,
                        configuration.AgentBuildDigest),
                    provider.GetRequiredService<IIfcCanonicalConfigRegistry>()));
            builder.Services.AddSingleton<IWorkerAttemptHost>(provider =>
                new WindowsBimAttemptHost(
                    configuration.Node.WorkspaceRoot,
                    configuration.Node.NodeId,
                    provider.GetRequiredService<WindowsAttemptWorkspace>(),
                    provider.GetRequiredService<IIfcHostAdapter>(),
                    provider.GetRequiredService<IIfcHostAttemptStateStore>(),
                    provider.GetRequiredService<WorkerSlotManager>(),
                    provider.GetRequiredService<TimeProvider>()));
            builder.Services.AddSingleton(
                _ => new WindowsNodeCapabilityProbe(configuration.Node));
            builder.Services.AddSingleton<IWindowsWorkerResourceSampler,
                WindowsWorkerResourceSampler>();
            builder.Services.AddSingleton<IWorkerNodeStatusSource,
                WindowsWorkerNodeStatusSource>();
            builder.Services.AddSingleton<IWorkerServiceRuntimeFactory,
                CoreWorkerServiceRuntimeFactory>();
            builder.Services.AddSingleton<IWorkerServiceDelay,
                SystemWorkerServiceDelay>();
            builder.Services.AddSingleton<BimWorkerServiceLoop>();
            builder.Services.AddHostedService<BimWorkerBackgroundService>();

            using IHost host = builder.Build();
            host.Run();
            return Environment.ExitCode;
        }
        catch (Exception error) when (error is
            ArgumentException
            or InvalidDataException
            or InvalidOperationException
            or IOException
            or PlatformNotSupportedException)
        {
            WriteFailClosed(error.GetType().Name);
            return NotConfiguredExitCode;
        }
    }

    private static WslIfcHostAdapterOptions CreateIfcAdapterOptions(
        WorkerNodeOptions node,
        string agentBuildDigest) => new()
        {
            WslExecutablePath = node.WslExecutablePath!,
            DedicatedDistribution = node.DedicatedWslDistribution!,
            PythonExecutablePath = node.WslPythonExecutablePath!,
            HelperPath = node.IfcHelperPath!,
            WorkspaceRoot = node.WslWorkspaceRoot!,
            ContainerImage = node.IfcContainerImage!,
            WorkerBuildId = "sha256:" + agentBuildDigest,
            // The adapter writes beneath <workspace>/<attempt>/<marker>. The
            // attempt host then uploads only relative members from that exact,
            // claim-bound workspace.
            ArtifactStagingRoot = node.WorkspaceRoot,
            HelperTimeout = TimeSpan.FromSeconds(
                node.CapabilityCommandTimeoutSeconds),
        };

    private static void WriteFailClosed(string failureType) =>
        Console.Error.WriteLine(
            "Windows BIM worker startup failed closed ({0}).",
            failureType);
}
