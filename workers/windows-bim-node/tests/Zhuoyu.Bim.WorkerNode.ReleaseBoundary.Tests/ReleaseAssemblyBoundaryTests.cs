using System.Reflection;
using System.Runtime.CompilerServices;
using Xunit;
using Zhuoyu.Bim.WorkerNode.Core;
using Zhuoyu.Bim.WorkerNode.Protocol.V1;

namespace Zhuoyu.Bim.WorkerNode.ReleaseBoundary.Tests;

public sealed class ReleaseAssemblyBoundaryTests
{
    [Fact]
    public void ReleaseHasOneCoreRuntimeAndPureWireProtocol()
    {
        Assembly core = typeof(AttemptStateMachine).Assembly;
        Assembly protocol = typeof(BimWorkerProtocolV1).Assembly;

        Assert.Contains(
            protocol.GetName().Name,
            core.GetReferencedAssemblies().Select(name => name.Name));
        Assert.DoesNotContain(
            core.GetName().Name,
            protocol.GetReferencedAssemblies().Select(name => name.Name));
        Assert.Empty(core.GetCustomAttributes<InternalsVisibleToAttribute>());
        Assert.Empty(protocol.GetCustomAttributes<InternalsVisibleToAttribute>());
        Assert.Empty(core.GetName().GetPublicKeyToken() ?? []);
        Assert.Empty(protocol.GetName().GetPublicKeyToken() ?? []);

        Type? client = core.GetType(
            "Zhuoyu.Bim.WorkerNode.Core.BimWorkerTrustedClient");
        Assert.NotNull(client);
        Assert.Null(core.GetType(
            "Zhuoyu.Bim.WorkerNode.Core.ITrustedBimWorkerHttpClientFactory"));
        Assert.Null(core.GetType(
            "Zhuoyu.Bim.WorkerNode.Core.WindowsCertificateHttpClientFactory"));

        ConstructorInfo constructor = Assert.Single(client!.GetConstructors(
            BindingFlags.Instance | BindingFlags.Public));
        ParameterInfo[] parameters = constructor.GetParameters();
        Assert.Equal(
            "WindowsBimWorkerClientOptions",
            parameters[0].ParameterType.Name);
        Assert.DoesNotContain(
            parameters,
            parameter => typeof(HttpClient).IsAssignableFrom(
                parameter.ParameterType)
                || typeof(HttpMessageHandler).IsAssignableFrom(
                    parameter.ParameterType)
                || parameter.ParameterType.Name.Contains(
                    "Factory",
                    StringComparison.Ordinal));

        ConstructorInfo[] allReleaseConstructors = client.GetConstructors(
            BindingFlags.Instance
            | BindingFlags.Public
            | BindingFlags.NonPublic);
        Assert.All(
            allReleaseConstructors,
            releaseConstructor => Assert.DoesNotContain(
                releaseConstructor.GetParameters(),
                parameter => typeof(HttpClient).IsAssignableFrom(
                    parameter.ParameterType)
                    || typeof(HttpMessageHandler).IsAssignableFrom(
                        parameter.ParameterType)
                    || parameter.ParameterType.Name.Contains(
                        "Factory",
                        StringComparison.Ordinal)));
    }

    [Fact]
    public void RepositoryContainsNoSigningOrThirdProductionAssemblyShortcut()
    {
        string root = FindWorkerRoot();

        Assert.False(File.Exists(Path.Combine(root, "Directory.Build.props")));
        Assert.Empty(Directory.EnumerateFiles(
            root,
            "*.snk",
            SearchOption.AllDirectories));
        Assert.False(Directory.Exists(Path.Combine(
            root,
            "src",
            "Zhuoyu.Bim.WorkerNode.TrustedClient")));
        Assert.Empty(Directory.EnumerateFiles(
            Path.Combine(root, "src"),
            "Zhuoyu.Bim.WorkerNode.TrustedClient.dll",
            SearchOption.AllDirectories));
    }

    private static string FindWorkerRoot()
    {
        DirectoryInfo? current = new(AppContext.BaseDirectory);
        while (current is not null
            && !File.Exists(Path.Combine(
                current.FullName,
                "Zhuoyu.Bim.WorkerNode.sln")))
        {
            current = current.Parent;
        }

        return current?.FullName
            ?? throw new InvalidOperationException(
                "Worker node repository root was not found.");
    }
}
