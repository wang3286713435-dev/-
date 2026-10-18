using System.Reflection;
using Xunit;

namespace Zhuoyu.Bim.WorkerNode.Core.Tests;

public sealed class BimWorkerNodeRuntimePublicSurfaceTests
{
    [Fact]
    public void ProductionFactoryExposesOnlySafeWindowsInputs()
    {
        MethodInfo factory = Assert.Single(
            typeof(BimWorkerNodeRuntime).GetMethods(BindingFlags.Public
                | BindingFlags.Static),
            method => method.Name == "CreateForWindowsService");

        Assert.Equal(
            [
                typeof(WindowsBimWorkerClientOptions),
                typeof(BimWorkerNodeRuntimeOptions),
                typeof(IWorkerAttemptHost),
            ],
            factory.GetParameters().Select(parameter => parameter.ParameterType));
        Assert.Equal(typeof(BimWorkerNodeRuntime), factory.ReturnType);
    }

    [Fact]
    public void RuntimeOffersOnlyHighLevelLifecycleOperations()
    {
        string[] methods = typeof(BimWorkerNodeRuntime)
            .GetMethods(BindingFlags.Public | BindingFlags.Instance)
            .Where(method => method.DeclaringType == typeof(BimWorkerNodeRuntime))
            .Select(method => method.Name)
            .Order(StringComparer.Ordinal)
            .ToArray();

        Assert.Equal(
            [
                "DisposeAsync",
                "DrainAsync",
                "HeartbeatAsync",
                "RecoverAsync",
                "RegisterAsync",
                "TryRunOneAsync",
            ],
            methods);
    }

    [Fact]
    public void RuntimeAndHostContractsDoNotExposeTrustedInternalsOrSecrets()
    {
        Type[] forbidden =
        [
            typeof(IAttemptClaimClient),
            typeof(AttemptBinding),
            typeof(VersionedAttemptSnapshot),
            typeof(FileAttemptSnapshotRepository),
            typeof(ITrustedClock),
            typeof(TimeProvider),
        ];
        var visited = new HashSet<Type>();
        var pending = new Queue<Type>();
        foreach (MethodInfo method in typeof(BimWorkerNodeRuntime)
                     .GetMethods(BindingFlags.Public | BindingFlags.Instance
                         | BindingFlags.Static)
                     .Where(method =>
                         method.DeclaringType == typeof(BimWorkerNodeRuntime)))
        {
            pending.Enqueue(method.ReturnType);
            foreach (ParameterInfo parameter in method.GetParameters())
            {
                if (parameter.ParameterType
                    != typeof(WindowsBimWorkerClientOptions))
                {
                    pending.Enqueue(parameter.ParameterType);
                }
            }
        }
        pending.Enqueue(typeof(IWorkerAttemptHost));

        while (pending.TryDequeue(out Type? type))
        {
            if (type.IsByRef || type.IsArray)
            {
                pending.Enqueue(type.GetElementType()!);
                continue;
            }
            if (type.IsGenericType)
            {
                foreach (Type argument in type.GetGenericArguments())
                {
                    pending.Enqueue(argument);
                }
            }
            if (!visited.Add(type)) continue;
            Assert.DoesNotContain(type, forbidden);
            Assert.DoesNotContain("Credential", type.Name, StringComparison.Ordinal);
            Assert.DoesNotContain("Repository", type.Name, StringComparison.Ordinal);
            Assert.DoesNotContain("Clock", type.Name, StringComparison.Ordinal);
            if (type.Namespace != typeof(BimWorkerNodeRuntime).Namespace) continue;

            foreach (PropertyInfo property in type.GetProperties(
                         BindingFlags.Public | BindingFlags.Instance))
            {
                Assert.DoesNotContain(
                    "Credential",
                    property.Name,
                    StringComparison.Ordinal);
                if (property.Name.Contains("Token", StringComparison.Ordinal))
                {
                    Assert.EndsWith("Digest", property.Name, StringComparison.Ordinal);
                }
                pending.Enqueue(property.PropertyType);
            }
            foreach (MethodInfo method in type.GetMethods(
                         BindingFlags.Public | BindingFlags.Instance)
                     .Where(method => method.DeclaringType == type))
            {
                pending.Enqueue(method.ReturnType);
                foreach (ParameterInfo parameter in method.GetParameters())
                {
                    pending.Enqueue(parameter.ParameterType);
                }
            }
        }
    }
}
