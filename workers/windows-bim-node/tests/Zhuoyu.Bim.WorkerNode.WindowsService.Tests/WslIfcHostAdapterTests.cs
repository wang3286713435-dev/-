using System.Security.Cryptography;
using System.Diagnostics;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using Zhuoyu.Bim.WorkerNode.Protocol.V1;
using Zhuoyu.Bim.WorkerNode.WindowsService;
using Xunit;

namespace Zhuoyu.Bim.WorkerNode.WindowsService.Tests;

public sealed class WslIfcHostAdapterTests
{
    private const string AttemptHandle =
        "bimattempt_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private const string NodeId =
        "bimnode_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private const string JobHandle =
        "bimjob_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private const string ModelHandle =
        "bimmodel_cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc";
    private const string FenceDigest =
        "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    private const string MarkerDigest =
        "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc";
    private const string SourceDigest =
        "dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd";
    private const string ImageDigest =
        "eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee";
    private const string ContainerName =
        "zhuoyu-bim-ifc-aaaaaaaaaaaaaaaaaaaaaaaa";
    private const string ContainerSpecDigest =
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff";
    private const string ContainerIdDigest =
        "1111111111111111111111111111111111111111111111111111111111111111";
    private const string WorkerBuildId =
        "sha256:2222222222222222222222222222222222222222222222222222222222222222";

    private static readonly string CanonicalConfig =
        """
        {
          "fragments": {
            "compressed": true,
            "coordinateToOrigin": true,
            "includeRelationNames": true,
            "includeUniqueAttributes": true,
            "packageVersion": "3.4.7",
            "webIfcVersion": "0.0.77"
          },
          "ifcAnalysis": {
            "converter": {
              "imageDigest": "sha256:eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee",
              "name": "IFCOPENSHELL",
              "version": "0.8.3",
              "workerBuildId": "git-1111111111111111111111111111111111111111"
            },
            "manifestSchemaVersion": "bim-lw-ifc-analysis/1",
            "profile": "IFC_OPEN_SHELL_ANALYSIS_V1"
          },
          "preview": {
            "height": 900,
            "renderer": "SOFTWARE_SURFACE_V1",
            "width": 1600
          },
          "thumbnail": {
            "height": 512,
            "renderer": "SOFTWARE_SURFACE_V1",
            "width": 512
          }
        }
        """ + "\n";

    private static readonly string ConfigDigest = Convert.ToHexString(
        SHA256.HashData(Encoding.UTF8.GetBytes(CanonicalConfig)))
        .ToLowerInvariant();

    [Fact]
    public void ProcessRunnerPreservesOnlyTheDerivedWindowsRootsAndFixedWorkerEnvironment()
    {
        var invocation = new WslIfcHostProcessInvocation(
            @"C:\Windows\System32\wsl.exe",
            ["-d", "ZhuoyuBimWorker", "--", "/usr/bin/python3", "/opt/zhuoyu/ifc_helper.py"],
            new Dictionary<string, string>(StringComparer.Ordinal)
            {
                ["WSLENV"] = "ZHUOYU_BIM_WSL_ROOT:ZHUOYU_BIM_IFC_IMAGE",
                ["ZHUOYU_BIM_WSL_ROOT"] = "/srv/zhuoyu-bim-worker",
                ["ZHUOYU_BIM_IFC_IMAGE"] = "converter@sha256:" + ImageDigest,
            },
            TimeSpan.FromSeconds(30),
            64 * 1024,
            4 * 1024);

        ProcessStartInfo startInfo =
            ProcessWslIfcHostProcessRunner.CreateStartInfo(invocation);

        Assert.Equal(@"C:\Windows", startInfo.Environment["SystemRoot"]);
        Assert.Equal(@"C:\Windows", startInfo.Environment["WINDIR"]);
        Assert.Equal(invocation.EnvironmentVariables["WSLENV"], startInfo.Environment["WSLENV"]);
        Assert.Equal(5, startInfo.Environment.Count);
        Assert.DoesNotContain("PATH", startInfo.Environment.Keys);
        Assert.DoesNotContain("USERPROFILE", startInfo.Environment.Keys);
    }

    [Fact]
    public async Task IncompleteContainerProofFailsClosedBeforeCallingWsl()
    {
        var runner = new RecordingWslProcessRunner();
        WslIfcHostAdapter adapter = CreateAdapter(runner);
        IfcHostAttempt incomplete = BoundAttempt() with
        {
            ContainerSpecDigest = ContainerSpecDigest,
            ContainerIdDigest = null,
        };

        await Assert.ThrowsAsync<ArgumentException>(() =>
            adapter.ConvertAndExportAsync(
                incomplete,
                static (_, _) => Task.CompletedTask,
                CancellationToken.None));

        Assert.Empty(runner.Calls);
    }

    [Fact]
    public async Task UnknownExecutionConfigDigestFailsClosedBeforeStartingWsl()
    {
        var runner = new RecordingWslProcessRunner();
        WslIfcHostAdapter adapter = CreateAdapter(
            runner,
            new ReleasePinnedIfcCanonicalConfigRegistry(
                "windows-worker-release-1",
                new Dictionary<string, string>
                {
                    [ConfigDigest] = CanonicalConfig,
                }));
        var source = new MemoryStream(Encoding.ASCII.GetBytes("ISO-10303-21;"));
        IfcHostAttempt attempt = Attempt(
            source,
            new string('0', 64));

        InvalidOperationException error = await Assert.ThrowsAsync<InvalidOperationException>(
            () => adapter.PrepareAndImportAsync(
                attempt,
                @"C:\BimWorker\source\model.ifc",
                source,
                CancellationToken.None));

        Assert.Contains("release-pinned", error.Message, StringComparison.OrdinalIgnoreCase);
        Assert.Empty(runner.Calls);
    }

    [Fact]
    public async Task InvalidLogicalModelHandleFailsBeforeStartingWsl()
    {
        byte[] sourceBytes = Encoding.ASCII.GetBytes("ISO-10303-21;");
        IfcHostAttempt attempt = Attempt(sourceBytes) with
        {
            ModelHandle = "bimmodel_invalid",
        };
        var runner = new RecordingWslProcessRunner();
        WslIfcHostAdapter adapter = CreateAdapter(runner);

        await Assert.ThrowsAsync<ArgumentException>(() =>
            adapter.PrepareAndImportAsync(
                attempt,
                @"C:\BimWorker\source\model.ifc",
                new MemoryStream(sourceBytes, writable: false),
                CancellationToken.None));

        Assert.Empty(runner.Calls);
    }

    [Fact]
    public async Task PrepareAndImportUseOnlyFixedWslArgumentsAndStreamTheModelOnStdin()
    {
        byte[] sourceBytes = Encoding.ASCII.GetBytes(
            "ISO-10303-21;" + new string('x', 3 * 1024 * 1024));
        var source = new BoundedReadStream(sourceBytes, 64 * 1024);
        IfcHostAttempt attempt = Attempt(sourceBytes);
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueSuccess(PrepareResult);
        runner.EnqueueSuccess(call => ImportResult(call, sourceBytes.Length));
        WslIfcHostAdapter adapter = CreateAdapter(runner);

        IfcHostAttempt prepared = await adapter.PrepareAndImportAsync(
            attempt,
            @"C:\BimWorker\source\confidential-project-name.ifc",
            source,
            CancellationToken.None);

        Assert.Equal(
            MarkerDigestForPrepare(runner.Calls[0].Payload),
            prepared.MarkerDigest);
        Assert.Equal(ContainerName, prepared.ContainerName);
        Assert.Equal(2, runner.Calls.Count);
        Assert.Equal("prepare", runner.Calls[0].Verb);
        Assert.Equal("import-source", runner.Calls[1].Verb);
        Assert.Equal(64 * 1024, source.MaximumRequestedBytes);
        Assert.Equal(sourceBytes.Length, runner.Calls[1].BinaryBody.Length);
        Assert.Equal(sourceBytes, runner.Calls[1].BinaryBody);
        Assert.All(runner.Calls, call =>
        {
            Assert.Equal("bim-wsl-ifc-helper/3", call.ProtocolVersion);
            Assert.Equal(@"C:\Windows\System32\wsl.exe", call.Invocation.FileName);
            Assert.Equal(
                [
                    "-d",
                    "ZhuoyuBimWorker",
                    "--",
                    "/usr/bin/python3",
                    "/opt/zhuoyu/ifc_helper.py",
                ],
                call.Invocation.Arguments);
            Assert.DoesNotContain(
                "confidential-project-name",
                string.Join(" ", call.Invocation.Arguments),
                StringComparison.OrdinalIgnoreCase);
            Assert.DoesNotContain(
                "confidential-project-name",
                string.Join(" ", call.Invocation.EnvironmentVariables.Values),
                StringComparison.OrdinalIgnoreCase);
        });
        Assert.Equal(
            sourceBytes.Length,
            runner.Calls[1].Payload.GetProperty("sourceSizeBytes").GetInt64());
        Assert.Equal(
            ModelHandle,
            runner.Calls[0].Payload.GetProperty("modelHandle").GetString());
    }

    [Fact]
    public async Task ImportProtocolFailureCarriesOnlyItsSafeStageCode()
    {
        byte[] sourceBytes = Encoding.ASCII.GetBytes(
            "ISO-10303-21;import-protocol-failure");
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueSuccess(PrepareResult);
        runner.EnqueueSuccess(_ => Encoding.UTF8.GetBytes("{}"));
        WslIfcHostAdapter adapter = CreateAdapter(runner);

        InvalidDataException error = await Assert.ThrowsAsync<InvalidDataException>(
            () => adapter.PrepareAndImportAsync(
                Attempt(sourceBytes),
                @"C:\BimWorker\source\confidential-project-name.ifc",
                new MemoryStream(sourceBytes, writable: false),
                CancellationToken.None));

        Assert.Equal(
            "IFC_HELPER_IMPORT_PROTOCOL_FAILED",
            error.Data["BimWorkerSafeFailureCode"]);
        Assert.DoesNotContain(
            "confidential-project-name",
            error.Data.Values.Cast<object?>().Select(value => value?.ToString())
                .Where(value => value is not null),
            StringComparer.OrdinalIgnoreCase);
    }

    [Fact]
    public async Task PrepareProtocolFailureCarriesOnlyItsSafeStageCode()
    {
        byte[] sourceBytes = Encoding.ASCII.GetBytes(
            "ISO-10303-21;prepare-protocol-failure");
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueSuccess(_ => Encoding.UTF8.GetBytes("{}"));
        WslIfcHostAdapter adapter = CreateAdapter(runner);

        InvalidDataException error = await Assert.ThrowsAsync<InvalidDataException>(
            () => adapter.PrepareAndImportAsync(
                Attempt(sourceBytes),
                @"C:\BimWorker\source\confidential-project-name.ifc",
                new MemoryStream(sourceBytes, writable: false),
                CancellationToken.None));

        Assert.Equal(
            "IFC_HELPER_PREPARE_PROTOCOL_FAILED",
            error.Data["BimWorkerSafeFailureCode"]);
    }

    [Fact]
    public async Task EmptyHelperResponseCarriesOnlyItsSafeStageCode()
    {
        byte[] sourceBytes = Encoding.ASCII.GetBytes(
            "ISO-10303-21;empty-helper-response");
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueResult(_ => new WslIfcHostProcessResult(1, [], []));
        WslIfcHostAdapter adapter = CreateAdapter(runner);

        InvalidDataException error = await Assert.ThrowsAsync<InvalidDataException>(
            () => adapter.PrepareAndImportAsync(
                Attempt(sourceBytes),
                @"C:\BimWorker\source\confidential-project-name.ifc",
                new MemoryStream(sourceBytes, writable: false),
                CancellationToken.None));

        Assert.Equal(
            "IFC_HELPER_STDOUT_EMPTY",
            error.Data["BimWorkerSafeFailureCode"]);
    }

    [Fact]
    public async Task MalformedHelperJsonCarriesOnlyItsSafeStageCode()
    {
        byte[] sourceBytes = Encoding.ASCII.GetBytes(
            "ISO-10303-21;malformed-helper-json");
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueResult(_ => new WslIfcHostProcessResult(
            1,
            Encoding.UTF8.GetBytes("not-json"),
            []));
        WslIfcHostAdapter adapter = CreateAdapter(runner);

        InvalidDataException error = await Assert.ThrowsAsync<InvalidDataException>(
            () => adapter.PrepareAndImportAsync(
                Attempt(sourceBytes),
                @"C:\BimWorker\source\confidential-project-name.ifc",
                new MemoryStream(sourceBytes, writable: false),
                CancellationToken.None));

        Assert.Equal(
            "IFC_WSL_PROCESS_TEXT_NONZERO",
            error.Data["BimWorkerSafeFailureCode"]);
    }

    [Fact]
    public async Task Utf16HelperOutputIsRejectedWithOneSafeEncodingCode()
    {
        byte[] sourceBytes = Encoding.ASCII.GetBytes(
            "ISO-10303-21;utf16-helper-output");
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueResult(_ => new WslIfcHostProcessResult(
            1,
            Encoding.Unicode.GetPreamble()
                .Concat(Encoding.Unicode.GetBytes("not-protocol-json"))
                .ToArray(),
            []));
        WslIfcHostAdapter adapter = CreateAdapter(runner);

        InvalidDataException error = await Assert.ThrowsAsync<InvalidDataException>(
            () => adapter.PrepareAndImportAsync(
                Attempt(sourceBytes),
                @"C:\BimWorker\source\confidential-project-name.ifc",
                new MemoryStream(sourceBytes, writable: false),
                CancellationToken.None));

        Assert.Equal(
            "IFC_HELPER_JSON_ENCODING_INVALID",
            error.Data["BimWorkerSafeFailureCode"]);
    }

    [Fact]
    public async Task WslServiceFailureTextCarriesOnlyItsSafeStageCode()
    {
        byte[] sourceBytes = Encoding.ASCII.GetBytes(
            "ISO-10303-21;wsl-service-failure");
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueResult(_ => new WslIfcHostProcessResult(
            1,
            Encoding.UTF8.GetBytes(
                "localized launcher text Wsl/Service/WSL_E_DISTRO_NOT_FOUND"),
            []));
        WslIfcHostAdapter adapter = CreateAdapter(runner);

        InvalidDataException error = await Assert.ThrowsAsync<InvalidDataException>(
            () => adapter.PrepareAndImportAsync(
                Attempt(sourceBytes),
                @"C:\BimWorker\source\confidential-project-name.ifc",
                new MemoryStream(sourceBytes, writable: false),
                CancellationToken.None));

        Assert.Equal(
            "IFC_WSL_SERVICE_ERROR",
            error.Data["BimWorkerSafeFailureCode"]);
    }

    [Fact]
    public async Task WslDiagnosticTextCarriesOnlyItsSafeStageCode()
    {
        byte[] sourceBytes = Encoding.ASCII.GetBytes(
            "ISO-10303-21;wsl-diagnostic");
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueResult(_ => new WslIfcHostProcessResult(
            1,
            Encoding.UTF8.GetBytes("wsl: fixed launcher diagnostic"),
            []));
        WslIfcHostAdapter adapter = CreateAdapter(runner);

        InvalidDataException error = await Assert.ThrowsAsync<InvalidDataException>(
            () => adapter.PrepareAndImportAsync(
                Attempt(sourceBytes),
                @"C:\BimWorker\source\confidential-project-name.ifc",
                new MemoryStream(sourceBytes, writable: false),
                CancellationToken.None));

        Assert.Equal(
            "IFC_WSL_DIAGNOSTIC",
            error.Data["BimWorkerSafeFailureCode"]);
    }

    [Fact]
    public async Task PythonFailureTextCarriesOnlyItsSafeStageCode()
    {
        byte[] sourceBytes = Encoding.ASCII.GetBytes(
            "ISO-10303-21;python-diagnostic");
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueResult(_ => new WslIfcHostProcessResult(
            1,
            Encoding.UTF8.GetBytes("Traceback (most recent call last):"),
            []));
        WslIfcHostAdapter adapter = CreateAdapter(runner);

        InvalidDataException error = await Assert.ThrowsAsync<InvalidDataException>(
            () => adapter.PrepareAndImportAsync(
                Attempt(sourceBytes),
                @"C:\BimWorker\source\confidential-project-name.ifc",
                new MemoryStream(sourceBytes, writable: false),
                CancellationToken.None));

        Assert.Equal(
            "IFC_HELPER_PYTHON_FAILURE",
            error.Data["BimWorkerSafeFailureCode"]);
    }

    [Fact]
    public async Task MissingPythonHelperTextCarriesOnlyItsSafeStageCode()
    {
        byte[] sourceBytes = Encoding.ASCII.GetBytes(
            "ISO-10303-21;missing-python-helper");
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueResult(_ => new WslIfcHostProcessResult(
            2,
            Encoding.UTF8.GetBytes("python3: can't open file: No such file"),
            []));
        WslIfcHostAdapter adapter = CreateAdapter(runner);

        InvalidDataException error = await Assert.ThrowsAsync<InvalidDataException>(
            () => adapter.PrepareAndImportAsync(
                Attempt(sourceBytes),
                @"C:\BimWorker\source\confidential-project-name.ifc",
                new MemoryStream(sourceBytes, writable: false),
                CancellationToken.None));

        Assert.Equal(
            "IFC_HELPER_PATH_UNAVAILABLE",
            error.Data["BimWorkerSafeFailureCode"]);
    }

    [Fact]
    public async Task ImportIdentityFailureCarriesOnlyItsSafeStageCode()
    {
        byte[] sourceBytes = Encoding.ASCII.GetBytes(
            "ISO-10303-21;import-identity-failure");
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueSuccess(PrepareResult);
        runner.EnqueueSuccess(call => ImportResult(
            call,
            sourceBytes.Length + 1));
        WslIfcHostAdapter adapter = CreateAdapter(runner);

        InvalidDataException error = await Assert.ThrowsAsync<InvalidDataException>(
            () => adapter.PrepareAndImportAsync(
                Attempt(sourceBytes),
                @"C:\BimWorker\source\confidential-project-name.ifc",
                new MemoryStream(sourceBytes, writable: false),
                CancellationToken.None));

        Assert.Equal(
            "IFC_HELPER_IMPORT_SIZE_INVALID",
            error.Data["BimWorkerSafeFailureCode"]);
        Assert.DoesNotContain(
            "confidential-project-name",
            error.Data.Values.Cast<object?>().Select(value => value?.ToString())
                .Where(value => value is not null),
            StringComparer.OrdinalIgnoreCase);
    }

    [Fact]
    public async Task PrepareRejectsAnArbitraryValidMarkerDigestBeforeImport()
    {
        byte[] sourceBytes = Encoding.ASCII.GetBytes("ISO-10303-21;arbitrary-marker");
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueSuccess(call => PrepareResult(call, MarkerDigest));
        WslIfcHostAdapter adapter = CreateAdapter(runner);

        InvalidDataException error = await Assert.ThrowsAsync<InvalidDataException>(() =>
            adapter.PrepareAndImportAsync(
                Attempt(sourceBytes),
                @"C:\BimWorker\source\model.ifc",
                new MemoryStream(sourceBytes, writable: false),
                CancellationToken.None));

        Assert.Equal(
            "IFC_HELPER_PREPARE_RESULT_INVALID",
            error.Data["BimWorkerSafeFailureCode"]);
        Assert.Single(runner.Calls);
        Assert.Equal("prepare", runner.Calls[0].Verb);
    }

    [Fact]
    public async Task PrepareRejectsAMarkerDigestBoundToAnotherLogicalModel()
    {
        byte[] sourceBytes = Encoding.ASCII.GetBytes("ISO-10303-21;wrong-model-marker");
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueSuccess(call => PrepareResult(
            call,
            MarkerDigestForPrepare(
                call.Payload,
                "bimmodel_" + new string('f', 64))));
        WslIfcHostAdapter adapter = CreateAdapter(runner);

        await Assert.ThrowsAsync<InvalidDataException>(() =>
            adapter.PrepareAndImportAsync(
                Attempt(sourceBytes),
                @"C:\BimWorker\source\model.ifc",
                new MemoryStream(sourceBytes, writable: false),
                CancellationToken.None));

        Assert.Single(runner.Calls);
        Assert.Equal("prepare", runner.Calls[0].Verb);
    }

    [Fact]
    public async Task AdapterFramesRequestsForTheRealPythonHelperProcess()
    {
        if (!File.Exists("/usr/bin/python3"))
        {
            return;
        }
        using var workspace = new TemporaryDirectory();
        string helperPath = FindHelperPath();
        Assert.True(File.Exists(helperPath), helperPath);
        var runner = new DirectPythonHelperRunner(helperPath, workspace.Path);
        WslIfcHostAdapter adapter = CreateAdapter(runner);
        byte[] source = Encoding.ASCII.GetBytes("ISO-10303-21;real-process-framing");

        IfcHostAttempt bound = await adapter.PrepareAndImportAsync(
            Attempt(source),
            Path.Combine(workspace.Path, "source.ifc"),
            new MemoryStream(source, writable: false),
            CancellationToken.None);

        Assert.Equal(MarkerDigest.Length, bound.MarkerDigest!.Length);
        string imported = Path.Combine(
            workspace.Path,
            "active",
            AttemptHandle,
            "input",
            "model.ifc");
        Assert.Equal(source, await File.ReadAllBytesAsync(imported));
        IfcHostAttempt rehydrated = await adapter.RehydrateAndVerifyAsync(
            Attempt(source),
            CancellationToken.None);
        Assert.Equal(bound.MarkerDigest, rehydrated.MarkerDigest);
        Assert.Equal(bound.ContainerName, rehydrated.ContainerName);
        Assert.Equal(3, runner.Invocations);
    }

    [Fact]
    public async Task RealHelperReplaysDeletedCleanupWithoutAnActiveOrQuarantineWorkspace()
    {
        if (!File.Exists("/usr/bin/python3"))
        {
            return;
        }
        using var workspace = new TemporaryDirectory();
        string helperPath = FindHelperPath();
        Assert.True(File.Exists(helperPath), helperPath);
        var runner = new DirectPythonHelperRunner(helperPath, workspace.Path);
        WslIfcHostAdapter adapter = CreateAdapter(runner);
        byte[] source = Encoding.ASCII.GetBytes("ISO-10303-21;cleanup-replay");
        IfcHostAttempt bound = await adapter.PrepareAndImportAsync(
            Attempt(source),
            Path.Combine(workspace.Path, "source.ifc"),
            new MemoryStream(source, writable: false),
            CancellationToken.None);
        string markerPath = Path.Combine(
            workspace.Path,
            "active",
            AttemptHandle,
            ".attempt-marker.json");
        JsonObject marker = JsonNode.Parse(await File.ReadAllTextAsync(markerPath))!
            .AsObject();
        marker["state"] = "SUCCEEDED";
        await File.WriteAllTextAsync(markerPath, marker.ToJsonString());
        var authorization = new IfcHostCleanupAuthorizationDigest(
            new WorkerBinding(NodeId, AttemptHandle, 7, FenceDigest),
            JobHandle,
            new string('6', 64),
            ServerAttemptStatus.SUCCEEDED,
            "bimpublication_" + new string('3', 64),
            "bimbatch_" + new string('4', 64),
            new string('5', 64),
            DateTimeOffset.UtcNow.AddMinutes(-1),
            DateTimeOffset.UtcNow.AddMinutes(5));

        IfcHostDeletionReceiptIdentity first = await adapter.QuarantineAndDeleteAsync(
            bound,
            authorization,
            CancellationToken.None);
        Assert.False(Directory.Exists(Path.Combine(workspace.Path, "active", AttemptHandle)));
        Assert.False(Directory.Exists(Path.Combine(workspace.Path, "quarantine", AttemptHandle)));
        int firstCleanupInvocationCount = runner.Invocations;
        IfcHostCleanupAuthorizationDigest expiredPersistedAuthorization = authorization with
        {
            IssuedAt = DateTimeOffset.UtcNow.AddMinutes(-10),
            ExpiresAt = DateTimeOffset.UtcNow.AddMinutes(-5),
        };

        IfcHostDeletionReceiptIdentity replayed = await adapter.QuarantineAndDeleteAsync(
            bound,
            expiredPersistedAuthorization,
            CancellationToken.None);

        Assert.Equal(first, replayed);
        Assert.Equal(firstCleanupInvocationCount + 1, runner.Invocations);
        Assert.True(File.Exists(Path.Combine(
            workspace.Path,
            "deletion-tombstones",
            AttemptHandle + ".json")));
    }

    [Fact]
    public async Task RealHelperCompletesDeletePendingAfterTheWorkspaceWasAlreadyRemoved()
    {
        if (OperatingSystem.IsWindows() || !File.Exists("/usr/bin/python3"))
        {
            return;
        }
        using var workspace = new TemporaryDirectory();
        var runner = new DirectPythonHelperRunner(FindHelperPath(), workspace.Path);
        WslIfcHostAdapter adapter = CreateAdapter(runner);
        byte[] source = Encoding.ASCII.GetBytes("ISO-10303-21;pending-cleanup-replay");
        IfcHostAttempt bound = await adapter.PrepareAndImportAsync(
            Attempt(source),
            Path.Combine(workspace.Path, "source.ifc"),
            new MemoryStream(source, writable: false),
            CancellationToken.None);
        string cleanupAuthorizationDigest = new('6', 64);
        string activeWorkspace = Path.Combine(workspace.Path, "active", AttemptHandle);
        string markerPath = Path.Combine(activeWorkspace, ".attempt-marker.json");
        JsonObject marker = JsonNode.Parse(await File.ReadAllTextAsync(markerPath))!
            .AsObject();
        marker["state"] = "QUARANTINED";
        marker["cleanupAuthorizationDigest"] = cleanupAuthorizationDigest;
        await File.WriteAllTextAsync(markerPath, marker.ToJsonString());
        string quarantineWorkspace = Path.Combine(
            workspace.Path,
            "quarantine",
            AttemptHandle);
        Directory.Move(activeWorkspace, quarantineWorkspace);
        IfcHostDeletionReceiptIdentity expected = DeletionIdentity(
            bound,
            cleanupAuthorizationDigest);
        string tombstoneRoot = Path.Combine(workspace.Path, "deletion-tombstones");
        Directory.CreateDirectory(tombstoneRoot);
        File.SetUnixFileMode(
            tombstoneRoot,
            UnixFileMode.UserRead | UnixFileMode.UserWrite | UnixFileMode.UserExecute);
        string tombstonePath = Path.Combine(tombstoneRoot, AttemptHandle + ".json");
        await File.WriteAllBytesAsync(
            tombstonePath,
            JsonSerializer.SerializeToUtf8Bytes(new Dictionary<string, object?>
            {
                ["protocolVersion"] = "bim-wsl-ifc-helper/3",
                ["nodeId"] = expected.NodeId,
                ["jobHandle"] = expected.JobHandle,
                ["attemptHandle"] = expected.AttemptHandle,
                ["leaseEpoch"] = expected.LeaseEpoch,
                ["fencingTokenDigest"] = expected.FencingTokenDigest,
                ["markerDigest"] = expected.MarkerDigest,
                ["cleanupAuthorizationDigest"] = expected.CleanupAuthorizationDigest,
                ["deletionTombstoneDigest"] = expected.DeletionTombstoneDigest,
                ["state"] = "DELETE_PENDING",
            }));
        File.SetUnixFileMode(
            tombstonePath,
            UnixFileMode.UserRead | UnixFileMode.UserWrite);
        Directory.Delete(quarantineWorkspace, recursive: true);
        var persistedAuthorization = new IfcHostCleanupAuthorizationDigest(
            new WorkerBinding(NodeId, AttemptHandle, 7, FenceDigest),
            JobHandle,
            cleanupAuthorizationDigest,
            ServerAttemptStatus.SUCCEEDED,
            "bimpublication_" + new string('3', 64),
            "bimbatch_" + new string('4', 64),
            new string('5', 64),
            DateTimeOffset.UtcNow.AddMinutes(-10),
            DateTimeOffset.UtcNow.AddMinutes(-5));

        IfcHostDeletionReceiptIdentity recovered = await adapter.QuarantineAndDeleteAsync(
            bound,
            persistedAuthorization,
            CancellationToken.None);
        IfcHostDeletionReceipt receipt = await adapter.QueryDeletionReceiptAsync(
            recovered,
            CancellationToken.None);

        Assert.Equal(expected, recovered);
        Assert.Equal(IfcHostDeletionReceiptState.DELETED, receipt.State);
        Assert.False(Directory.Exists(quarantineWorkspace));
    }

    [Fact]
    public async Task RehydrateReconstructsThePythonMarkerAndVerifiesItWithHelperStatus()
    {
        const string ExpectedMarker =
            "19d322f7df857b301e4a3996aec8c46a3c4cceeb7aac1170b82cf80fffe31f75";
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueSuccess(call => Success(
            call.RequestId,
            new Dictionary<string, object?>
            {
                ["state"] = "PREPARED",
                ["attemptHandle"] = AttemptHandle,
                ["containerName"] = ContainerName,
                ["markerDigest"] = ExpectedMarker,
                ["exitCode"] = null,
            }));
        WslIfcHostAdapter adapter = CreateAdapter(runner);
        IfcHostAttempt persisted = BoundAttempt() with
        {
            MarkerDigest = null,
            ContainerName = null,
        };

        IfcHostAttempt rehydrated = await adapter.RehydrateAndVerifyAsync(
            persisted,
            CancellationToken.None);

        Assert.Equal(ExpectedMarker, rehydrated.MarkerDigest);
        Assert.Equal(ContainerName, rehydrated.ContainerName);
        CapturedCall status = Assert.Single(runner.Calls);
        Assert.Equal("status", status.Verb);
        Assert.Equal(
            JsonValueKind.Null,
            status.Payload.GetProperty(
                "expectedContainerSpecDigest").ValueKind);
        Assert.Equal(
            JsonValueKind.Null,
            status.Payload.GetProperty(
                "expectedContainerIdDigest").ValueKind);
    }

    [Fact]
    public async Task RehydrateSendsThePersistedContainerProofToTheFirstStatus()
    {
        const string ExpectedMarker =
            "19d322f7df857b301e4a3996aec8c46a3c4cceeb7aac1170b82cf80fffe31f75";
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueSuccess(call => Success(
            call.RequestId,
            new Dictionary<string, object?>
            {
                ["state"] = "PREPARED",
                ["attemptHandle"] = AttemptHandle,
                ["containerName"] = ContainerName,
                ["markerDigest"] = ExpectedMarker,
                ["exitCode"] = null,
            }));
        WslIfcHostAdapter adapter = CreateAdapter(runner);
        IfcHostAttempt persisted = BoundAttempt() with
        {
            MarkerDigest = null,
            ContainerName = null,
            ContainerSpecDigest = ContainerSpecDigest,
            ContainerIdDigest = ContainerIdDigest,
        };

        _ = await adapter.RehydrateAndVerifyAsync(
            persisted,
            CancellationToken.None);

        CapturedCall status = Assert.Single(runner.Calls);
        Assert.Equal(
            ContainerSpecDigest,
            status.Payload.GetProperty("expectedContainerSpecDigest").GetString());
        Assert.Equal(
            ContainerIdDigest,
            status.Payload.GetProperty("expectedContainerIdDigest").GetString());
    }

    [Fact]
    public async Task RehydrateAcceptsOneCompletePersistedHostBinding()
    {
        const string ExpectedMarker =
            "19d322f7df857b301e4a3996aec8c46a3c4cceeb7aac1170b82cf80fffe31f75";
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueSuccess(call => Success(
            call.RequestId,
            new Dictionary<string, object?>
            {
                ["state"] = "PREPARED",
                ["attemptHandle"] = AttemptHandle,
                ["containerName"] = ContainerName,
                ["markerDigest"] = ExpectedMarker,
                ["exitCode"] = null,
            }));
        WslIfcHostAdapter adapter = CreateAdapter(runner);
        IfcHostAttempt persisted = BoundAttempt() with
        {
            MarkerDigest = ExpectedMarker,
            ContainerSpecDigest = ContainerSpecDigest,
            ContainerIdDigest = ContainerIdDigest,
        };

        IfcHostAttempt rehydrated = await adapter.RehydrateAndVerifyAsync(
            persisted,
            CancellationToken.None);

        Assert.Equal(ExpectedMarker, rehydrated.MarkerDigest);
        Assert.Equal(ContainerName, rehydrated.ContainerName);
        CapturedCall status = Assert.Single(runner.Calls);
        Assert.Equal("status", status.Verb);
        Assert.Equal(
            ContainerSpecDigest,
            status.Payload.GetProperty("expectedContainerSpecDigest").GetString());
        Assert.Equal(
            ContainerIdDigest,
            status.Payload.GetProperty("expectedContainerIdDigest").GetString());
    }

    [Fact]
    public async Task RestartAfterNoProofContainmentDoesNotInventContainerProof()
    {
        const string ExpectedMarker =
            "19d322f7df857b301e4a3996aec8c46a3c4cceeb7aac1170b82cf80fffe31f75";
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueSuccess(call => Success(
            call.RequestId,
            new Dictionary<string, object?>
            {
                ["state"] = "CANCELED",
                ["attemptHandle"] = AttemptHandle,
                ["containerName"] = ContainerName,
                ["markerDigest"] = ExpectedMarker,
                ["exitCode"] = null,
            }));
        WslIfcHostAdapter adapter = CreateAdapter(runner);
        IfcHostAttempt durableWithoutProof = BoundAttempt() with
        {
            MarkerDigest = null,
            ContainerName = null,
            ContainerSpecDigest = null,
            ContainerIdDigest = null,
        };

        _ = await adapter.RehydrateAndVerifyAsync(
            durableWithoutProof,
            CancellationToken.None);

        CapturedCall status = Assert.Single(runner.Calls);
        Assert.Equal("status", status.Verb);
        Assert.Equal(
            JsonValueKind.Null,
            status.Payload.GetProperty("expectedContainerSpecDigest").ValueKind);
        Assert.Equal(
            JsonValueKind.Null,
            status.Payload.GetProperty("expectedContainerIdDigest").ValueKind);
    }

    private static string FindHelperPath()
    {
        DirectoryInfo? candidate = new(AppContext.BaseDirectory);
        while (candidate is not null)
        {
            string path = Path.Combine(candidate.FullName, "wsl", "ifc_helper.py");
            if (File.Exists(path))
            {
                return path;
            }
            candidate = candidate.Parent;
        }
        throw new FileNotFoundException("The real WSL IFC helper source was not found.");
    }

    [Fact]
    public async Task ConvertSelectsCanonicalConfigByDigestAndReturnsStrictEightPlusOneInventory()
    {
        using var artifacts = new TemporaryDirectory();
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueSuccess(call => ContainerProofPendingResult(call.RequestId));
        runner.EnqueueSuccess(call => RunResult(call.RequestId));
        runner.EnqueueSuccess(call => StatusResult(call.RequestId, "SUCCEEDED", 0));
        runner.EnqueueSuccess(call => ExportResult(call.RequestId));
        foreach (Dictionary<string, object?> member in Members())
        {
            runner.EnqueueSuccess(_ => MemberBytes(member));
        }
        WslIfcHostAdapter adapter = CreateAdapter(
            runner,
            artifactStagingRoot: artifacts.Path);

        IfcArtifactPackage package = await adapter.ConvertAndExportAsync(
            BoundAttempt(),
            AcceptContainerProofAsync,
            CancellationToken.None);

        Assert.Equal(9, package.Members.Count);
        Assert.Equal(InventoryDigest(Members()), package.InventoryDigest);
        Assert.Equal(
            [
                "FRAGMENTS_MODEL",
                "PROPERTIES",
                "RELATIONS",
                "COMPONENT_INDEX",
                "MODEL_METADATA",
                "QUALITY_REPORT",
                "THUMBNAIL_IMAGE",
                "PREVIEW_IMAGE",
                "CANDIDATE_MANIFEST",
            ],
            package.Members.Select(member => member.UploadSlot));
        Assert.Collection(
            package.Members,
            member => AssertMember(member, "FRAGMENTS_MODEL", "model.frag", "application/octet-stream"),
            member => AssertMember(member, "PROPERTIES", "properties.json", "application/json"),
            member => AssertMember(member, "RELATIONS", "relations.json", "application/json"),
            member => AssertMember(member, "COMPONENT_INDEX", "component-index.json", "application/json"),
            member => AssertMember(member, "MODEL_METADATA", "model-metadata.json", "application/json"),
            member => AssertMember(member, "QUALITY_REPORT", "quality-report.json", "application/json"),
            member => AssertMember(member, "THUMBNAIL_IMAGE", "thumbnail.png", "image/png"),
            member => AssertMember(member, "PREVIEW_IMAGE", "preview.png", "image/png"),
            member => AssertMember(member, "CANDIDATE_MANIFEST", "manifest.json", "application/json"));
        Assert.Equal(
            ["run", "run", "status", "export-package"],
            runner.Calls.Take(4).Select(call => call.Verb));
        Assert.Equal(9, runner.Calls.Count(call => call.Verb == "export-member"));
        Assert.Equal(
            CanonicalConfig,
            runner.Calls[0].Payload.GetProperty("canonicalConfigJson").GetString());
        Assert.Equal(
            ConfigDigest,
            runner.Calls[0].Payload.GetProperty("expectedConfigDigest").GetString());
        Assert.Equal(
            CanonicalConfig,
            runner.Calls[3].Payload.GetProperty("canonicalConfigJson").GetString());
    }

    [Fact]
    public async Task ContainerProofIsPersistedBetweenCreateAndStartRequests()
    {
        using var artifacts = new TemporaryDirectory();
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueSuccess(call => ContainerProofPendingResult(call.RequestId));
        runner.EnqueueSuccess(call => RunResult(call.RequestId));
        runner.EnqueueSuccess(call => StatusResult(call.RequestId, "SUCCEEDED", 0));
        runner.EnqueueSuccess(call => ExportResult(call.RequestId));
        foreach (Dictionary<string, object?> member in Members())
        {
            runner.EnqueueSuccess(_ => MemberBytes(member));
        }
        WslIfcHostAdapter adapter = CreateAdapter(
            runner,
            artifactStagingRoot: artifacts.Path);
        int callsWhenProofWasPersisted = -1;

        _ = await adapter.ConvertAndExportAsync(
            BoundAttempt(),
            (_, _) =>
            {
                callsWhenProofWasPersisted = runner.Calls.Count;
                return Task.CompletedTask;
            },
            CancellationToken.None);

        Assert.Equal(1, callsWhenProofWasPersisted);
        Assert.Equal(
            ["run", "run", "status", "export-package"],
            runner.Calls.Take(4).Select(call => call.Verb));
        Assert.Equal(
            JsonValueKind.Null,
            runner.Calls[0].Payload
                .GetProperty("expectedContainerSpecDigest").ValueKind);
        Assert.Equal(
            ContainerSpecDigest,
            runner.Calls[1].Payload
                .GetProperty("expectedContainerSpecDigest").GetString());
        Assert.Equal(
            ContainerIdDigest,
            runner.Calls[1].Payload
                .GetProperty("expectedContainerIdDigest").GetString());
    }

    [Fact]
    public async Task FailedContainerProofPersistenceContainsWithoutTheUncommittedProof()
    {
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueSuccess(call => ContainerProofPendingResult(call.RequestId));
        runner.EnqueueSuccess(call => CancelResult(call.RequestId));
        runner.EnqueueSuccess(call => StatusResult(call.RequestId, "CANCELED", null));
        WslIfcHostAdapter adapter = CreateAdapter(runner);

        IOException error = await Assert.ThrowsAsync<IOException>(() =>
            adapter.ConvertAndExportAsync(
                BoundAttempt(),
                (_, _) => throw new IOException("simulated DPAPI save failure"),
                CancellationToken.None));

        Assert.Contains("DPAPI", error.Message, StringComparison.Ordinal);
        Assert.Equal(1, runner.Calls.Count(call => call.Verb == "run"));
        Assert.Equal(
            ["run", "cancel", "status"],
            runner.Calls.Select(call => call.Verb));
        Assert.Equal(
            JsonValueKind.Null,
            runner.Calls[1].Payload
                .GetProperty("expectedContainerSpecDigest").ValueKind);
        Assert.Equal(
            JsonValueKind.Null,
            runner.Calls[1].Payload
                .GetProperty("expectedContainerIdDigest").ValueKind);
        Assert.Equal(
            JsonValueKind.Null,
            runner.Calls[2].Payload
                .GetProperty("expectedContainerSpecDigest").ValueKind);
        Assert.Equal(
            JsonValueKind.Null,
            runner.Calls[2].Payload
                .GetProperty("expectedContainerIdDigest").ValueKind);
    }

    [Fact]
    public async Task PersistedProofResumesThePendingContainerAtTheStartPhase()
    {
        using var artifacts = new TemporaryDirectory();
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueSuccess(call => StatusResult(call.RequestId, "PREPARED", null));
        runner.EnqueueSuccess(call => RunResult(call.RequestId));
        runner.EnqueueSuccess(call => StatusResult(call.RequestId, "SUCCEEDED", 0));
        runner.EnqueueSuccess(call => ExportResult(call.RequestId));
        foreach (Dictionary<string, object?> member in Members())
        {
            runner.EnqueueSuccess(_ => MemberBytes(member));
        }
        WslIfcHostAdapter adapter = CreateAdapter(
            runner,
            artifactStagingRoot: artifacts.Path);
        IfcHostAttempt recovered = BoundAttempt() with
        {
            ContainerSpecDigest = ContainerSpecDigest,
            ContainerIdDigest = ContainerIdDigest,
        };

        _ = await adapter.ConvertAndExportAsync(
            recovered,
            (_, _) => throw new InvalidOperationException(
                "A durable proof must not be persisted a second time."),
            CancellationToken.None);

        Assert.Equal(
            ["status", "run", "status", "export-package"],
            runner.Calls.Take(4).Select(call => call.Verb));
        Assert.Equal(
            ContainerSpecDigest,
            runner.Calls[0].Payload
                .GetProperty("expectedContainerSpecDigest").GetString());
        Assert.Equal(
            ContainerIdDigest,
            runner.Calls[0].Payload
                .GetProperty("expectedContainerIdDigest").GetString());
    }

    [Fact]
    public async Task PersistedProofResumesAnAlreadySucceededContainerWithoutStartingAgain()
    {
        using var artifacts = new TemporaryDirectory();
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueSuccess(call => StatusResult(call.RequestId, "SUCCEEDED", 0));
        runner.EnqueueSuccess(call => ExportResult(call.RequestId));
        foreach (Dictionary<string, object?> member in Members())
        {
            runner.EnqueueSuccess(_ => MemberBytes(member));
        }
        WslIfcHostAdapter adapter = CreateAdapter(
            runner,
            artifactStagingRoot: artifacts.Path);
        IfcHostAttempt recovered = BoundAttempt() with
        {
            ContainerSpecDigest = ContainerSpecDigest,
            ContainerIdDigest = ContainerIdDigest,
        };

        IfcArtifactPackage package = await adapter.ConvertAndExportAsync(
            recovered,
            (_, _) => throw new InvalidOperationException(
                "A durable proof must not be persisted a second time."),
            CancellationToken.None);

        Assert.Equal(9, package.Members.Count);
        Assert.Equal(
            ["status", "export-package"],
            runner.Calls.Take(2).Select(call => call.Verb));
        Assert.Equal(
            WorkerBuildId,
            runner.Calls[1].Payload.GetProperty("workerBuildId").GetString());
        Assert.DoesNotContain(runner.Calls, call => call.Verb == "run");
    }

    [Fact]
    public async Task PersistedProofReusesAnAlreadyExportedPackageWithoutRunOrCancel()
    {
        using var artifacts = new TemporaryDirectory();
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueSuccess(call => StatusResult(call.RequestId, "SUCCEEDED", 0));
        runner.EnqueueSuccess(call => ExportResult(call.RequestId));
        foreach (Dictionary<string, object?> member in Members())
        {
            runner.EnqueueSuccess(_ => MemberBytes(member));
        }
        WslIfcHostAdapter adapter = CreateAdapter(
            runner,
            artifactStagingRoot: artifacts.Path);
        IfcHostAttempt recovered = BoundAttempt() with
        {
            ContainerSpecDigest = ContainerSpecDigest,
            ContainerIdDigest = ContainerIdDigest,
        };

        IfcArtifactPackage package = await adapter.ConvertAndExportAsync(
            recovered,
            (_, _) => throw new InvalidOperationException(
                "An exported attempt must not persist container proof again."),
            CancellationToken.None);

        Assert.Equal(9, package.Members.Count);
        Assert.Equal(
            ["status", "export-package"],
            runner.Calls.Take(2).Select(call => call.Verb));
        Assert.DoesNotContain(runner.Calls, call => call.Verb == "run");
        Assert.DoesNotContain(runner.Calls, call => call.Verb == "cancel");
    }

    [Fact]
    public async Task RunProofIsPersistedBeforeTheFirstStatusOrExportRequest()
    {
        using var artifacts = new TemporaryDirectory();
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueSuccess(call => ContainerProofPendingResult(call.RequestId));
        runner.EnqueueSuccess(call => RunResult(call.RequestId));
        runner.EnqueueSuccess(call => StatusResult(call.RequestId, "SUCCEEDED", 0));
        runner.EnqueueSuccess(call => ExportResult(call.RequestId));
        foreach (Dictionary<string, object?> member in Members())
        {
            runner.EnqueueSuccess(_ => MemberBytes(member));
        }
        WslIfcHostAdapter adapter = CreateAdapter(
            runner,
            artifactStagingRoot: artifacts.Path);
        int callsWhenProofWasPersisted = -1;
        IfcHostContainerProof? persistedProof = null;

        _ = await adapter.ConvertAndExportAsync(
            BoundAttempt(),
            (proof, _) =>
            {
                callsWhenProofWasPersisted = runner.Calls.Count;
                persistedProof = proof;
                return Task.CompletedTask;
            },
            CancellationToken.None);

        Assert.Equal(1, callsWhenProofWasPersisted);
        Assert.Equal(
            new IfcHostContainerProof(ContainerSpecDigest, ContainerIdDigest),
            persistedProof);
        Assert.Equal(
            JsonValueKind.Null,
            runner.Calls[0].Payload
                .GetProperty("expectedContainerSpecDigest").ValueKind);
        Assert.Equal(
            JsonValueKind.Null,
            runner.Calls[0].Payload
                .GetProperty("expectedContainerIdDigest").ValueKind);
        Assert.Equal(
            ContainerSpecDigest,
            runner.Calls[1].Payload
                .GetProperty("expectedContainerSpecDigest").GetString());
        Assert.Equal(
            ContainerIdDigest,
            runner.Calls[1].Payload
                .GetProperty("expectedContainerIdDigest").GetString());
        Assert.Equal(
            ContainerSpecDigest,
            runner.Calls[2].Payload
                .GetProperty("expectedContainerSpecDigest").GetString());
        Assert.Equal(
            ContainerIdDigest,
            runner.Calls[2].Payload
                .GetProperty("expectedContainerIdDigest").GetString());
    }

    [Fact]
    public async Task RunRejectsContainerProofDriftWithoutReplacingThePersistedProof()
    {
        const string PersistedSpecDigest =
            "2222222222222222222222222222222222222222222222222222222222222222";
        const string PersistedIdDigest =
            "3333333333333333333333333333333333333333333333333333333333333333";
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueSuccess(call => StatusResult(call.RequestId, "PREPARED", null));
        runner.EnqueueSuccess(call => RunResult(call.RequestId));
        runner.EnqueueSuccess(call => CancelResult(call.RequestId));
        runner.EnqueueSuccess(call => StatusResult(call.RequestId, "CANCELED", null));
        WslIfcHostAdapter adapter = CreateAdapter(runner);
        IfcHostAttempt persisted = BoundAttempt() with
        {
            ContainerSpecDigest = PersistedSpecDigest,
            ContainerIdDigest = PersistedIdDigest,
        };
        bool callbackCalled = false;

        await Assert.ThrowsAsync<InvalidDataException>(() =>
            adapter.ConvertAndExportAsync(
                persisted,
                (_, _) =>
                {
                    callbackCalled = true;
                    return Task.CompletedTask;
                },
                CancellationToken.None));

        Assert.False(callbackCalled);
        Assert.Equal(
            ["status", "run", "cancel", "status"],
            runner.Calls.Select(call => call.Verb));
        Assert.All(
            runner.Calls,
            call =>
            {
                Assert.Equal(
                    PersistedSpecDigest,
                    call.Payload.GetProperty(
                        "expectedContainerSpecDigest").GetString());
                Assert.Equal(
                    PersistedIdDigest,
                    call.Payload.GetProperty(
                        "expectedContainerIdDigest").GetString());
            });
    }

    [Fact]
    public async Task ConvertStreamsEveryBoundMemberToAnAtomicWindowsFile()
    {
        using var artifacts = new TemporaryDirectory();
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueSuccess(call => ContainerProofPendingResult(call.RequestId));
        runner.EnqueueSuccess(call => RunResult(call.RequestId));
        runner.EnqueueSuccess(call => StatusResult(call.RequestId, "SUCCEEDED", 0));
        runner.EnqueueSuccess(call => ExportResult(call.RequestId));
        foreach (Dictionary<string, object?> member in Members())
        {
            runner.EnqueueSuccess(_ => MemberBytes(member));
        }
        WslIfcHostAdapter adapter = CreateAdapter(
            runner,
            artifactStagingRoot: artifacts.Path);

        IfcArtifactPackage package = await adapter.ConvertAndExportAsync(
            BoundAttempt(),
            AcceptContainerProofAsync,
            CancellationToken.None);

        Assert.Equal(9, package.Members.Count);
        Assert.Equal(
            [
                "run",
                "run",
                "status",
                "export-package",
                "export-member",
                "export-member",
                "export-member",
                "export-member",
                "export-member",
                "export-member",
                "export-member",
                "export-member",
                "export-member",
            ],
            runner.Calls.Select(call => call.Verb));
        foreach (IfcArtifactPackageMember member in package.Members)
        {
            Assert.True(File.Exists(member.LocalPath));
            Assert.False(File.Exists(member.LocalPath + ".part"));
            Assert.DoesNotContain("\\\\wsl$", member.LocalPath, StringComparison.OrdinalIgnoreCase);
            byte[] bytes = await File.ReadAllBytesAsync(member.LocalPath);
            Assert.Equal(member.SizeBytes, bytes.LongLength);
            Assert.Equal(
                member.Sha256,
                Convert.ToHexString(SHA256.HashData(bytes)).ToLowerInvariant());
            CapturedCall export = Assert.Single(
                runner.Calls,
                call => call.Verb == "export-member"
                    && call.Payload.GetProperty("slot").GetString() == member.UploadSlot);
            Assert.Equal(AttemptHandle, export.Payload.GetProperty("attemptHandle").GetString());
            Assert.Equal(MarkerDigest, export.Payload.GetProperty("markerDigest").GetString());
            Assert.Equal(
                ContainerSpecDigest,
                export.Payload.GetProperty(
                    "expectedContainerSpecDigest").GetString());
            Assert.Equal(
                ContainerIdDigest,
                export.Payload.GetProperty(
                    "expectedContainerIdDigest").GetString());
            Assert.Equal(member.SizeBytes, export.Payload.GetProperty("expectedSizeBytes").GetInt64());
            Assert.Equal(member.Sha256, export.Payload.GetProperty("expectedSha256").GetString());
        }
    }

    [Fact]
    public async Task MemberLengthOrDigestDriftDeletesThePartialAndNeverPublishesAFile()
    {
        using var artifacts = new TemporaryDirectory();
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueSuccess(call => ContainerProofPendingResult(call.RequestId));
        runner.EnqueueSuccess(call => RunResult(call.RequestId));
        runner.EnqueueSuccess(call => StatusResult(call.RequestId, "SUCCEEDED", 0));
        runner.EnqueueSuccess(call => ExportResult(call.RequestId));
        Dictionary<string, object?> first = Members()[0];
        runner.EnqueueSuccess(_ => MemberBytes(first)[..^1]);
        WslIfcHostAdapter adapter = CreateAdapter(
            runner,
            artifactStagingRoot: artifacts.Path);

        await Assert.ThrowsAsync<EndOfStreamException>(
            () => adapter.ConvertAndExportAsync(
                BoundAttempt(),
                AcceptContainerProofAsync,
                CancellationToken.None));

        string attemptRoot = Path.Combine(
            artifacts.Path,
            AttemptHandle,
            MarkerDigest);
        Assert.False(File.Exists(Path.Combine(attemptRoot, "model.frag")));
        Assert.False(File.Exists(Path.Combine(attemptRoot, "model.frag.part")));
    }

    [Fact]
    public async Task StagingRejectsAReparseParentBeforeCreatingAnythingOutsideTheBoundRoot()
    {
        using var artifacts = new TemporaryDirectory();
        using var outside = new TemporaryDirectory();
        string attemptLink = Path.Combine(artifacts.Path, AttemptHandle);
        Directory.CreateSymbolicLink(attemptLink, outside.Path);
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueSuccess(call => ContainerProofPendingResult(call.RequestId));
        runner.EnqueueSuccess(call => RunResult(call.RequestId));
        runner.EnqueueSuccess(call => StatusResult(call.RequestId, "SUCCEEDED", 0));
        runner.EnqueueSuccess(call => ExportResult(call.RequestId));
        WslIfcHostAdapter adapter = CreateAdapter(
            runner,
            artifactStagingRoot: artifacts.Path);

        await Assert.ThrowsAsync<InvalidDataException>(
            () => adapter.ConvertAndExportAsync(
                BoundAttempt(),
                AcceptContainerProofAsync,
                CancellationToken.None));

        Assert.False(Directory.Exists(Path.Combine(outside.Path, MarkerDigest)));
        Assert.Equal(4, runner.Calls.Count);
    }

    [Fact]
    public async Task ConversionTimeoutCancelsAndConfirmsTheDetachedWorkload()
    {
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueFailure(_ => new TimeoutException("simulated command timeout"));
        runner.EnqueueSuccess(call => CancelResult(call.RequestId));
        runner.EnqueueSuccess(call => StatusResult(call.RequestId, "CANCELED", null));
        WslIfcHostAdapter adapter = CreateAdapter(runner);

        await Assert.ThrowsAsync<TimeoutException>(
            () => adapter.ConvertAndExportAsync(
                BoundAttempt(),
                AcceptContainerProofAsync,
                CancellationToken.None));

        Assert.Equal(["run", "cancel", "status"], runner.Calls.Select(call => call.Verb));
    }

    [Fact]
    public async Task MalformedRunResponseStillCancelsAndConfirmsTheDetachedWorkload()
    {
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueSuccess(
            call => RunResult(call.RequestId)
                .Concat(Encoding.UTF8.GetBytes("\n{}"))
                .ToArray());
        runner.EnqueueSuccess(call => CancelResult(call.RequestId));
        runner.EnqueueSuccess(call => StatusResult(call.RequestId, "CANCELED", null));
        WslIfcHostAdapter adapter = CreateAdapter(runner);

        await Assert.ThrowsAsync<InvalidDataException>(
            () => adapter.ConvertAndExportAsync(
                BoundAttempt(),
                AcceptContainerProofAsync,
                CancellationToken.None));

        Assert.Equal(["run", "cancel", "status"], runner.Calls.Select(call => call.Verb));
    }

    [Fact]
    public async Task CancelIsNotCompleteUntilStatusConfirmsTheExactWorkloadStopped()
    {
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueSuccess(call => CancelResult(call.RequestId));
        runner.EnqueueSuccess(call => StatusResult(call.RequestId, "RUNNING", null));
        WslIfcHostAdapter adapter = CreateAdapter(runner);

        InvalidDataException error = await Assert.ThrowsAsync<InvalidDataException>(
            () => adapter.CancelAndConfirmStoppedAsync(
                BoundAttempt(),
                CancellationToken.None));

        Assert.Contains("not stopped", error.Message, StringComparison.OrdinalIgnoreCase);
        Assert.Equal(["cancel", "status"], runner.Calls.Select(call => call.Verb));
    }

    [Fact]
    public async Task ExplicitCancelUsesFreshBoundedContainmentAfterCallerCancellation()
    {
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueSuccess(call => CancelResult(call.RequestId));
        runner.EnqueueSuccess(call => StatusResult(call.RequestId, "CANCELED", null));
        WslIfcHostAdapter adapter = CreateAdapter(runner);
        using var caller = new CancellationTokenSource();
        caller.Cancel();

        await adapter.CancelAndConfirmStoppedAsync(
            BoundAttempt(),
            caller.Token);

        Assert.Equal(["cancel", "status"], runner.Calls.Select(call => call.Verb));
    }

    [Fact]
    public async Task CancelAndConfirmationCarryThePersistedContainerProof()
    {
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueSuccess(call => CancelResult(call.RequestId));
        runner.EnqueueSuccess(call => StatusResult(call.RequestId, "CANCELED", null));
        WslIfcHostAdapter adapter = CreateAdapter(runner);
        IfcHostAttempt persisted = BoundAttempt() with
        {
            ContainerSpecDigest = ContainerSpecDigest,
            ContainerIdDigest = ContainerIdDigest,
        };

        await adapter.CancelAndConfirmStoppedAsync(
            persisted,
            CancellationToken.None);

        Assert.All(
            runner.Calls,
            call =>
            {
                Assert.Equal(
                    ContainerSpecDigest,
                    call.Payload.GetProperty(
                        "expectedContainerSpecDigest").GetString());
                Assert.Equal(
                    ContainerIdDigest,
                    call.Payload.GetProperty(
                        "expectedContainerIdDigest").GetString());
            });
    }

    [Fact]
    public async Task RejectsExtraJsonOutputUnknownFieldsAndStderr()
    {
        var extraOutputRunner = new RecordingWslProcessRunner();
        extraOutputRunner.EnqueueSuccess(
            call => PrepareResult(call)
                .Concat(Encoding.UTF8.GetBytes("\n{}"))
                .ToArray());
        WslIfcHostAdapter extraOutputAdapter = CreateAdapter(extraOutputRunner);
        var source = new MemoryStream(Encoding.ASCII.GetBytes("ISO-10303-21;"));

        await Assert.ThrowsAsync<InvalidDataException>(
            () => extraOutputAdapter.PrepareAndImportAsync(
                Attempt(source),
                @"C:\BimWorker\source\model.ifc",
                source,
                CancellationToken.None));

        var unknownFieldRunner = new RecordingWslProcessRunner();
        unknownFieldRunner.EnqueueSuccess(
            call => Success(
                call.RequestId,
                new Dictionary<string, object?>
                {
                    ["state"] = "CANCELED",
                    ["attemptHandle"] = AttemptHandle,
                    ["containerName"] = ContainerName,
                    ["markerDigest"] = MarkerDigest,
                    ["pid"] = 42,
                }));
        WslIfcHostAdapter unknownFieldAdapter = CreateAdapter(unknownFieldRunner);

        await Assert.ThrowsAsync<InvalidDataException>(
            () => unknownFieldAdapter.CancelAndConfirmStoppedAsync(
                BoundAttempt(),
                CancellationToken.None));

        var stderrRunner = new RecordingWslProcessRunner();
        stderrRunner.EnqueueSuccess(
            call => PrepareResult(call),
            Encoding.UTF8.GetBytes("unexpected helper diagnostic"));
        WslIfcHostAdapter stderrAdapter = CreateAdapter(stderrRunner);
        source = new MemoryStream(Encoding.ASCII.GetBytes("ISO-10303-21;"));

        InvalidDataException stderrError = await Assert.ThrowsAsync<InvalidDataException>(
            () => stderrAdapter.PrepareAndImportAsync(
                Attempt(source),
                @"C:\BimWorker\source\model.ifc",
                source,
                CancellationToken.None));
        Assert.Equal(
            "IFC_HELPER_STDERR_NONEMPTY",
            stderrError.Data["BimWorkerSafeFailureCode"]);
    }

    [Fact]
    public async Task HelperControlledErrorTextIsNeverExposedToTheService()
    {
        const string Secret = "secret-project-path-and-token";
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueResult(call => new WslIfcHostProcessResult(
            2,
            Failure(call.RequestId, "REQUEST_REJECTED", Secret),
            []));
        WslIfcHostAdapter adapter = CreateAdapter(runner);

        IfcHostOperationException error = await Assert.ThrowsAsync<IfcHostOperationException>(
            () => adapter.CancelAndConfirmStoppedAsync(
                BoundAttempt(),
                CancellationToken.None));

        Assert.Equal("REQUEST_REJECTED", error.Code);
        Assert.DoesNotContain(Secret, error.ToString(), StringComparison.Ordinal);
        Assert.Contains(
            "rejected the fixed request",
            error.Message,
            StringComparison.OrdinalIgnoreCase);
    }

    [Fact]
    public async Task RejectsPackagePathOrAttemptIdentityDrift()
    {
        var pathRunner = new RecordingWslProcessRunner();
        pathRunner.EnqueueSuccess(call => ContainerProofPendingResult(call.RequestId));
        pathRunner.EnqueueSuccess(call => RunResult(call.RequestId));
        pathRunner.EnqueueSuccess(call => StatusResult(call.RequestId, "SUCCEEDED", 0));
        pathRunner.EnqueueSuccess(call => ExportResult(
            call.RequestId,
            mutate: members => members[0]["fileName"] = "../model.frag"));
        WslIfcHostAdapter pathAdapter = CreateAdapter(pathRunner);

        await Assert.ThrowsAsync<InvalidDataException>(
            () => pathAdapter.ConvertAndExportAsync(
                BoundAttempt(),
                AcceptContainerProofAsync,
                CancellationToken.None));

        var identityRunner = new RecordingWslProcessRunner();
        identityRunner.EnqueueSuccess(
            call => Success(
                call.RequestId,
                new Dictionary<string, object?>
                {
                    ["state"] = "CANCELED",
                    ["attemptHandle"] = "bimattempt_" + new string('9', 64),
                    ["containerName"] = ContainerName,
                    ["markerDigest"] = MarkerDigest,
                }));
        WslIfcHostAdapter identityAdapter = CreateAdapter(identityRunner);

        await Assert.ThrowsAsync<InvalidDataException>(
            () => identityAdapter.CancelAndConfirmStoppedAsync(
                BoundAttempt(),
                CancellationToken.None));
    }

    [Fact]
    public async Task QuarantineAndDeleteCarryOnlyTheBoundCleanupDigest()
    {
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueSuccess(call => DeletionReceiptResult(call, "MISSING"));
        runner.EnqueueSuccess(call => CleanupResult(
            call.RequestId,
            "QUARANTINED",
            call.Payload.GetProperty("cleanupAuthorizationDigest").GetString()!));
        runner.EnqueueSuccess(call => CleanupResult(
            call.RequestId,
            "DELETED",
            call.Payload.GetProperty("cleanupAuthorizationDigest").GetString()!,
            call.Payload.GetProperty("deletionTombstoneDigest").GetString()));
        WslIfcHostAdapter adapter = CreateAdapter(runner);
        IfcHostAttempt persisted = BoundAttempt() with
        {
            ContainerSpecDigest = ContainerSpecDigest,
            ContainerIdDigest = ContainerIdDigest,
        };

        await adapter.QuarantineAndDeleteAsync(
            persisted,
            SuccessCleanupAuthorization(),
            CancellationToken.None);

        Assert.Equal(
            ["deletion-receipt", "quarantine", "delete"],
            runner.Calls.Select(call => call.Verb));
        Assert.All(
            runner.Calls,
            call => Assert.Equal(
                64,
                call.Payload.GetProperty("cleanupAuthorizationDigest").GetString()!.Length));
        CapturedCall quarantine = Assert.Single(
            runner.Calls,
            call => call.Verb == "quarantine");
        Assert.Equal(
            ContainerSpecDigest,
            quarantine.Payload.GetProperty(
                "expectedContainerSpecDigest").GetString());
        Assert.Equal(
            ContainerIdDigest,
            quarantine.Payload.GetProperty(
                "expectedContainerIdDigest").GetString());
    }

    [Fact]
    public async Task CleanupRequiresAnUnexpiredExactServerAuthorization()
    {
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueSuccess(call => DeletionReceiptResult(call, "MISSING"));
        runner.EnqueueSuccess(call => CleanupResult(
            call.RequestId,
            "QUARANTINED",
            call.Payload.GetProperty("cleanupAuthorizationDigest").GetString()!));
        runner.EnqueueSuccess(call => CleanupResult(
            call.RequestId,
            "DELETED",
            call.Payload.GetProperty("cleanupAuthorizationDigest").GetString()!,
            call.Payload.GetProperty("deletionTombstoneDigest").GetString()));
        WslIfcHostAdapter adapter = CreateAdapter(runner);
        IfcHostCleanupAuthorization authorization = IfcHostCleanupAuthorization
            .FromServer(new CleanupAuthorization(
                "bimcleanupauth_" + new string('1', 64),
                "bimcleanup_" + new string('2', 64),
                new WorkerBinding(NodeId, AttemptHandle, 7, FenceDigest),
                "bimpublication_" + new string('3', 64),
                "bimbatch_" + new string('4', 64),
                new string('5', 64),
                DateTimeOffset.UtcNow.AddMinutes(-1),
                DateTimeOffset.UtcNow.AddMinutes(5)));

        await adapter.QuarantineAndDeleteAsync(
            BoundAttempt(),
            authorization,
            CancellationToken.None);

        Assert.Equal(
            ["deletion-receipt", "quarantine", "delete"],
            runner.Calls.Select(call => call.Verb));
        Assert.DoesNotContain(
            "bimcleanup_" + new string('2', 64),
            string.Join("", runner.Calls.Select(call => call.Payload.GetRawText())),
            StringComparison.Ordinal);

        IfcHostCleanupAuthorization wrongNode = IfcHostCleanupAuthorization
            .FromServer(new CleanupAuthorization(
                "bimcleanupauth_" + new string('6', 64),
                "bimcleanup_" + new string('7', 64),
                new WorkerBinding(
                    "bimnode_" + new string('8', 64),
                    AttemptHandle,
                    7,
                    FenceDigest),
                "bimpublication_" + new string('9', 64),
                "bimbatch_" + new string('a', 64),
                new string('b', 64),
                DateTimeOffset.UtcNow.AddMinutes(-1),
                DateTimeOffset.UtcNow.AddMinutes(5)));
        await Assert.ThrowsAsync<InvalidOperationException>(
            () => adapter.QuarantineAndDeleteAsync(
                BoundAttempt(),
                wrongNode,
                CancellationToken.None));
        Assert.Equal(3, runner.Calls.Count);
    }

    [Fact]
    public async Task DeleteResponseLossReplaysAgainstTheExactDeletionTombstone()
    {
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueSuccess(call => DeletionReceiptResult(call, "MISSING"));
        runner.EnqueueSuccess(call => CleanupResult(
            call.RequestId,
            "QUARANTINED",
            call.Payload.GetProperty("cleanupAuthorizationDigest").GetString()!));
        runner.EnqueueFailure(_ => new IOException("simulated response loss"));
        runner.EnqueueSuccess(call => CleanupResult(
            call.RequestId,
            "ALREADY_DELETED",
            call.Payload.GetProperty("cleanupAuthorizationDigest").GetString()!,
            call.Payload.GetProperty("deletionTombstoneDigest").GetString()));
        WslIfcHostAdapter adapter = CreateAdapter(runner);

        await adapter.QuarantineAndDeleteAsync(
            BoundAttempt(),
            SuccessCleanupAuthorization(),
            CancellationToken.None);

        Assert.Equal(
            ["deletion-receipt", "quarantine", "delete", "delete"],
            runner.Calls.Select(call => call.Verb));
        string expectedTombstone = runner.Calls[2].Payload
            .GetProperty("deletionTombstoneDigest").GetString()!;
        Assert.Equal(64, expectedTombstone.Length);
        Assert.Equal(
            expectedTombstone,
            runner.Calls[3].Payload.GetProperty("deletionTombstoneDigest").GetString());
    }

    [Fact]
    public async Task RestartedServiceQueriesAndAcknowledgesExactDeletionWithoutRawCredential()
    {
        var runner = new RecordingWslProcessRunner();
        runner.EnqueueSuccess(call => DeletionReceiptResult(call, "MISSING"));
        runner.EnqueueSuccess(call => CleanupResult(
            call.RequestId,
            "QUARANTINED",
            call.Payload.GetProperty("cleanupAuthorizationDigest").GetString()!));
        runner.EnqueueSuccess(call => CleanupResult(
            call.RequestId,
            "DELETED",
            call.Payload.GetProperty("cleanupAuthorizationDigest").GetString()!,
            call.Payload.GetProperty("deletionTombstoneDigest").GetString()));
        WslIfcHostAdapter adapter = CreateAdapter(runner);
        var structured = new IfcHostCleanupAuthorizationDigest(
            new WorkerBinding(NodeId, AttemptHandle, 7, FenceDigest),
            JobHandle,
            new string('6', 64),
            ServerAttemptStatus.SUCCEEDED,
            "bimpublication_" + new string('3', 64),
            "bimbatch_" + new string('4', 64),
            new string('5', 64),
            DateTimeOffset.UtcNow.AddMinutes(-1),
            DateTimeOffset.UtcNow.AddMinutes(5));

        IfcHostDeletionReceiptIdentity identity = await adapter.QuarantineAndDeleteAsync(
            BoundAttempt(),
            structured,
            CancellationToken.None);
        runner.EnqueueSuccess(call => DeletionReceiptResult(
            call.RequestId,
            "DELETED",
            identity));
        IfcHostDeletionReceipt queried = await adapter.QueryDeletionReceiptAsync(
            identity,
            CancellationToken.None);
        Assert.Equal(IfcHostDeletionReceiptState.DELETED, queried.State);

        string acknowledgement = new string('7', 64);
        runner.EnqueueSuccess(call => DeletionReceiptResult(
            call.RequestId,
            "ACKNOWLEDGED",
            identity,
            acknowledgement));
        IfcHostDeletionReceipt acknowledged = await adapter
            .AcknowledgeDeletionReceiptAsync(
                identity,
                acknowledgement,
                CancellationToken.None);
        Assert.Equal(IfcHostDeletionReceiptState.ACKNOWLEDGED, acknowledged.State);
        runner.EnqueueSuccess(call => DeletionReceiptResult(
            call.RequestId,
            "ACKNOWLEDGED",
            identity,
            acknowledgement));
        IfcHostDeletionReceiptIdentity replayedAfterAcknowledgement = await adapter
            .QuarantineAndDeleteAsync(
                BoundAttempt(),
                structured with
                {
                    IssuedAt = DateTimeOffset.UtcNow.AddMinutes(-10),
                    ExpiresAt = DateTimeOffset.UtcNow.AddMinutes(-5),
                },
                CancellationToken.None);
        Assert.Equal(identity, replayedAfterAcknowledgement);
        Assert.Equal(
            [
                "deletion-receipt",
                "quarantine",
                "delete",
                "deletion-receipt",
                "acknowledge-deletion",
                "deletion-receipt",
            ],
            runner.Calls.Select(call => call.Verb));
        string wire = string.Join("", runner.Calls.Select(call => call.Payload.GetRawText()));
        Assert.DoesNotContain("bimcleanup_", wire, StringComparison.Ordinal);
        Assert.All(runner.Calls.Where(call => call.Verb != "quarantine"), call =>
        {
            Assert.Equal(NodeId, call.Payload.GetProperty("nodeId").GetString());
            Assert.Equal(JobHandle, call.Payload.GetProperty("jobHandle").GetString());
        });
    }

    [Fact]
    public async Task ExpiredOrLeaseDriftedCleanupAuthorizationNeverStartsWsl()
    {
        var runner = new RecordingWslProcessRunner();
        WslIfcHostAdapter adapter = CreateAdapter(runner);
        DateTimeOffset now = DateTimeOffset.UtcNow;
        IfcHostCleanupAuthorization expired = IfcHostCleanupAuthorization.FromServer(
            new CleanupAuthorization(
                "bimcleanupauth_" + new string('1', 64),
                "bimcleanup_" + new string('2', 64),
                new WorkerBinding(NodeId, AttemptHandle, 7, FenceDigest),
                "bimpublication_" + new string('3', 64),
                "bimbatch_" + new string('4', 64),
                new string('5', 64),
                now.AddMinutes(-5),
                now.AddMinutes(-1)));
        IfcHostCleanupAuthorization wrongLease = IfcHostCleanupAuthorization.FromServer(
            new CleanupAuthorization(
                "bimcleanupauth_" + new string('6', 64),
                "bimcleanup_" + new string('7', 64),
                new WorkerBinding(NodeId, AttemptHandle, 8, FenceDigest),
                "bimpublication_" + new string('8', 64),
                "bimbatch_" + new string('9', 64),
                new string('a', 64),
                now.AddMinutes(-1),
                now.AddMinutes(5)));

        await Assert.ThrowsAsync<InvalidOperationException>(
            () => adapter.QuarantineAndDeleteAsync(
                BoundAttempt(),
                expired,
                CancellationToken.None));
        await Assert.ThrowsAsync<InvalidOperationException>(
            () => adapter.QuarantineAndDeleteAsync(
                BoundAttempt(),
                wrongLease,
                CancellationToken.None));
        Assert.Empty(runner.Calls);
    }

    private static WslIfcHostAdapter CreateAdapter(
        IWslIfcHostProcessRunner runner,
        IIfcCanonicalConfigRegistry? registry = null,
        string? artifactStagingRoot = null) =>
        new(
            new WslIfcHostAdapterOptions
            {
                WslExecutablePath = @"C:\Windows\System32\wsl.exe",
                DedicatedDistribution = "ZhuoyuBimWorker",
                PythonExecutablePath = "/usr/bin/python3",
                HelperPath = "/opt/zhuoyu/ifc_helper.py",
                WorkspaceRoot = "/var/lib/zhuoyu-bim-worker",
                ContainerImage =
                    "registry.invalid/zhuoyu/ifc@sha256:" + ImageDigest,
                WorkerBuildId = WorkerBuildId,
                ArtifactStagingRoot = artifactStagingRoot
                    ?? Path.Combine(Path.GetTempPath(), "zhuoyu-wsl-adapter-tests"),
                HelperTimeout = TimeSpan.FromSeconds(10),
                ConversionTimeout = TimeSpan.FromMinutes(5),
                StatusPollInterval = TimeSpan.Zero,
                MaximumStandardOutputBytes = 64 * 1024,
                MaximumStandardErrorBytes = 4 * 1024,
            },
            registry ?? new ReleasePinnedIfcCanonicalConfigRegistry(
                "windows-worker-release-1",
                new Dictionary<string, string>
                {
                    [ConfigDigest] = CanonicalConfig,
                }),
            runner,
            TimeProvider.System);

    private static IfcHostAttempt Attempt(Stream source, string? configDigest = null)
    {
        using var digest = SHA256.Create();
        long original = source.Position;
        byte[] hash = digest.ComputeHash(source);
        source.Position = original;
        return new IfcHostAttempt(
            AttemptHandle,
            ModelHandle,
            7,
            FenceDigest,
            Convert.ToHexString(hash).ToLowerInvariant(),
            source.Length,
            configDigest ?? ConfigDigest,
            null,
            null,
            NodeId,
            JobHandle);
    }

    private static IfcHostAttempt Attempt(byte[] source) =>
        new(
            AttemptHandle,
            ModelHandle,
            7,
            FenceDigest,
            Convert.ToHexString(SHA256.HashData(source)).ToLowerInvariant(),
            source.LongLength,
            ConfigDigest,
            null,
            null,
            NodeId,
            JobHandle);

    private static IfcHostAttempt BoundAttempt() =>
        new(
            AttemptHandle,
            ModelHandle,
            7,
            FenceDigest,
            SourceDigest,
            4096,
            ConfigDigest,
            MarkerDigest,
            ContainerName,
            NodeId,
            JobHandle);

    private static Task AcceptContainerProofAsync(
        IfcHostContainerProof proof,
        CancellationToken cancellationToken)
    {
        cancellationToken.ThrowIfCancellationRequested();
        Assert.Equal(ContainerSpecDigest, proof.ContainerSpecDigest);
        Assert.Equal(ContainerIdDigest, proof.ContainerIdDigest);
        return Task.CompletedTask;
    }

    private static IfcHostCleanupAuthorization SuccessCleanupAuthorization() =>
        IfcHostCleanupAuthorization.FromServer(new CleanupAuthorization(
            "bimcleanupauth_" + new string('1', 64),
            "bimcleanup_" + new string('2', 64),
            new WorkerBinding(NodeId, AttemptHandle, 7, FenceDigest),
            "bimpublication_" + new string('3', 64),
            "bimbatch_" + new string('4', 64),
            new string('5', 64),
            DateTimeOffset.UtcNow.AddMinutes(-1),
            DateTimeOffset.UtcNow.AddMinutes(5)));

    private static byte[] PrepareResult(CapturedCall call) =>
        PrepareResult(call, MarkerDigestForPrepare(call.Payload));

    private static byte[] PrepareResult(
        CapturedCall call,
        string markerDigest) =>
        Success(
            call.RequestId,
            new Dictionary<string, object?>
            {
                ["state"] = "PREPARED",
                ["attemptHandle"] = AttemptHandle,
                ["containerName"] = ContainerName,
                ["markerDigest"] = markerDigest,
            });

    private static byte[] ImportResult(CapturedCall call, long sourceSize) =>
        Success(
            call.RequestId,
            new Dictionary<string, object?>
            {
                ["state"] = "SOURCE_IMPORTED",
                ["attemptHandle"] = AttemptHandle,
                ["markerDigest"] = call.Payload.GetProperty(
                    "markerDigest").GetString(),
                ["sourceSha256"] = call.Payload.GetProperty(
                    "sourceSha256").GetString(),
                ["sourceSizeBytes"] = sourceSize,
            });

    private static string MarkerDigestForPrepare(
        JsonElement payload,
        string? modelHandle = null)
    {
        byte[] canonical = JsonSerializer.SerializeToUtf8Bytes(
            new SortedDictionary<string, object?>(StringComparer.Ordinal)
            {
                ["attemptHandle"] = payload.GetProperty(
                    "attemptHandle").GetString(),
                ["containerName"] = ContainerName,
                ["fencingTokenDigest"] = payload.GetProperty(
                    "fencingTokenDigest").GetString(),
                ["imageDigest"] = payload.GetProperty("imageDigest").GetString(),
                ["inputVolumeName"] =
                    "zhuoyu-bim-ifc-input-" + new string('a', 32),
                ["leaseEpoch"] = payload.GetProperty("leaseEpoch").GetInt64(),
                ["modelHandle"] = modelHandle
                    ?? payload.GetProperty("modelHandle").GetString(),
                ["outputVolumeName"] =
                    "zhuoyu-bim-ifc-output-" + new string('a', 32),
                ["protocolVersion"] = "bim-wsl-ifc-helper/3",
                ["sourceSha256"] = payload.GetProperty("sourceSha256").GetString(),
                ["sourceSizeBytes"] = payload.GetProperty(
                    "sourceSizeBytes").GetInt64(),
                ["stagingContainerName"] =
                    "zhuoyu-bim-ifc-stage-" + new string('a', 32),
            });
        return Convert.ToHexString(SHA256.HashData(canonical)).ToLowerInvariant();
    }

    private static byte[] RunResult(
        string requestId,
        string state = "RUNNING") =>
        Success(
            requestId,
            new Dictionary<string, object?>
            {
                ["state"] = state,
                ["attemptHandle"] = AttemptHandle,
                ["containerName"] = ContainerName,
                ["markerDigest"] = MarkerDigest,
                ["containerSpecDigest"] = ContainerSpecDigest,
                ["containerIdDigest"] = ContainerIdDigest,
            });

    private static byte[] ContainerProofPendingResult(string requestId) =>
        Success(
            requestId,
            new Dictionary<string, object?>
            {
                ["state"] = "CONTAINER_PROOF_PENDING",
                ["attemptHandle"] = AttemptHandle,
                ["containerName"] = ContainerName,
                ["markerDigest"] = MarkerDigest,
                ["containerSpecDigest"] = ContainerSpecDigest,
                ["containerIdDigest"] = ContainerIdDigest,
            });

    private static byte[] StatusResult(
        string requestId,
        string state,
        int? exitCode) =>
        Success(
            requestId,
            new Dictionary<string, object?>
            {
                ["state"] = state,
                ["attemptHandle"] = AttemptHandle,
                ["containerName"] = ContainerName,
                ["markerDigest"] = MarkerDigest,
                ["exitCode"] = exitCode,
            });

    private static byte[] CancelResult(string requestId) =>
        Success(
            requestId,
            new Dictionary<string, object?>
            {
                ["state"] = "CANCELED",
                ["attemptHandle"] = AttemptHandle,
                ["containerName"] = ContainerName,
                ["markerDigest"] = MarkerDigest,
            });

    private static byte[] CleanupResult(
        string requestId,
        string state,
        string cleanupAuthorizationDigest,
        string? deletionTombstoneDigest = null)
    {
        var result = new Dictionary<string, object?>
        {
            ["state"] = state,
            ["attemptHandle"] = AttemptHandle,
            ["markerDigest"] = MarkerDigest,
            ["cleanupAuthorizationDigest"] = cleanupAuthorizationDigest,
        };
        if (deletionTombstoneDigest is not null)
        {
            result["deletionTombstoneDigest"] = deletionTombstoneDigest;
        }

        return Success(
            requestId,
            result);
    }

    private static byte[] DeletionReceiptResult(
        string requestId,
        string state,
        IfcHostDeletionReceiptIdentity identity,
        string? acknowledgementDigest = null)
    {
        var result = new Dictionary<string, object?>
        {
            ["state"] = state,
            ["nodeId"] = identity.NodeId,
            ["jobHandle"] = identity.JobHandle,
            ["attemptHandle"] = identity.AttemptHandle,
            ["leaseEpoch"] = identity.LeaseEpoch,
            ["fencingTokenDigest"] = identity.FencingTokenDigest,
            ["markerDigest"] = identity.MarkerDigest,
            ["cleanupAuthorizationDigest"] = identity.CleanupAuthorizationDigest,
            ["deletionTombstoneDigest"] = identity.DeletionTombstoneDigest,
        };
        if (state == "MISSING")
        {
            result["protocolVersion"] = "bim-wsl-ifc-helper/3";
        }
        if (acknowledgementDigest is not null)
        {
            result["dataHubAcknowledgementDigest"] = acknowledgementDigest;
        }
        return Success(requestId, result);
    }

    private static byte[] DeletionReceiptResult(
        CapturedCall call,
        string state,
        string? acknowledgementDigest = null) =>
        DeletionReceiptResult(
            call.RequestId,
            state,
            new IfcHostDeletionReceiptIdentity(
                call.Payload.GetProperty("nodeId").GetString()!,
                call.Payload.GetProperty("jobHandle").GetString()!,
                call.Payload.GetProperty("attemptHandle").GetString()!,
                call.Payload.GetProperty("leaseEpoch").GetInt64(),
                call.Payload.GetProperty("fencingTokenDigest").GetString()!,
                call.Payload.GetProperty("markerDigest").GetString()!,
                call.Payload.GetProperty("cleanupAuthorizationDigest").GetString()!,
                call.Payload.GetProperty("deletionTombstoneDigest").GetString()!),
            acknowledgementDigest);

    private static IfcHostDeletionReceiptIdentity DeletionIdentity(
        IfcHostAttempt attempt,
        string cleanupAuthorizationDigest)
    {
        string canonical = string.Join(
            "\n",
            "bim-wsl-deletion-tombstone/1",
            attempt.NodeId,
            attempt.JobHandle,
            attempt.AttemptHandle,
            attempt.LeaseEpoch.ToString(
                System.Globalization.CultureInfo.InvariantCulture),
            attempt.FencingTokenDigest,
            attempt.MarkerDigest,
            cleanupAuthorizationDigest);
        string tombstoneDigest = Convert.ToHexString(
                SHA256.HashData(Encoding.UTF8.GetBytes(canonical)))
            .ToLowerInvariant();
        return new IfcHostDeletionReceiptIdentity(
            attempt.NodeId!,
            attempt.JobHandle!,
            attempt.AttemptHandle,
            attempt.LeaseEpoch,
            attempt.FencingTokenDigest,
            attempt.MarkerDigest!,
            cleanupAuthorizationDigest,
            tombstoneDigest);
    }

    private static byte[] ExportResult(
        string requestId,
        Action<List<Dictionary<string, object?>>>? mutate = null)
    {
        List<Dictionary<string, object?>> members = Members();
        mutate?.Invoke(members);
        return Success(
            requestId,
            new Dictionary<string, object?>
            {
                ["state"] = "EXPORTED",
                ["attemptHandle"] = AttemptHandle,
                ["markerDigest"] = MarkerDigest,
                ["inventoryDigest"] = InventoryDigest(members),
                ["members"] = members,
            });
    }

    private static List<Dictionary<string, object?>> Members() =>
    [
        Member("FRAGMENTS_MODEL", "model.frag", 1001, '1', "application/octet-stream"),
        Member("PROPERTIES", "properties.json", 1002, '2', "application/json"),
        Member("RELATIONS", "relations.json", 1003, '3', "application/json"),
        Member("COMPONENT_INDEX", "component-index.json", 1004, '4', "application/json"),
        Member("MODEL_METADATA", "model-metadata.json", 1005, '5', "application/json"),
        Member("QUALITY_REPORT", "quality-report.json", 1006, '6', "application/json"),
        Member("THUMBNAIL_IMAGE", "thumbnail.png", 1007, '7', "image/png"),
        Member("PREVIEW_IMAGE", "preview.png", 1008, '8', "image/png"),
        Member("CANDIDATE_MANIFEST", "manifest.json", 1009, '9', "application/json"),
    ];

    private static Dictionary<string, object?> Member(
        string slot,
        string fileName,
        long size,
        char hashCharacter,
        string mimeType)
    {
        byte[] content = Enumerable.Repeat(
            checked((byte)hashCharacter),
            checked((int)size)).ToArray();
        return new Dictionary<string, object?>
        {
            ["slot"] = slot,
            ["fileName"] = fileName,
            ["sizeBytes"] = size,
            ["contentSha256"] = Convert.ToHexString(SHA256.HashData(content))
                .ToLowerInvariant(),
            ["mimeType"] = mimeType,
        };
    }

    private static byte[] MemberBytes(Dictionary<string, object?> member)
    {
        int size = checked((int)(long)member["sizeBytes"]!);
        string slot = (string)member["slot"]!;
        int index = Array.IndexOf(
            Members().Select(candidate => (string)candidate["slot"]!).ToArray(),
            slot);
        return Enumerable.Repeat(checked((byte)('1' + index)), size).ToArray();
    }

    private static string InventoryDigest(
        IEnumerable<Dictionary<string, object?>> members)
    {
        string input = string.Concat(
            members
                .OrderBy(member => (string)member["slot"]!, StringComparer.Ordinal)
                .Select(member =>
                    "|" + member["slot"] + ":" + member["contentSha256"]));
        return Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(input)))
            .ToLowerInvariant();
    }

    private static byte[] Success(
        string requestId,
        Dictionary<string, object?> result) =>
        JsonSerializer.SerializeToUtf8Bytes(
            new Dictionary<string, object?>
            {
                ["protocolVersion"] = "bim-wsl-ifc-helper/3",
                ["requestId"] = requestId,
                ["ok"] = true,
                ["result"] = result,
            });

    private static byte[] Failure(
        string requestId,
        string code,
        string message) =>
        JsonSerializer.SerializeToUtf8Bytes(
            new Dictionary<string, object?>
            {
                ["protocolVersion"] = "bim-wsl-ifc-helper/3",
                ["requestId"] = requestId,
                ["ok"] = false,
                ["error"] = new Dictionary<string, object?>
                {
                    ["code"] = code,
                    ["message"] = message,
                },
            });

    private static void AssertMember(
        IfcArtifactPackageMember member,
        string slot,
        string path,
        string mimeType)
    {
        Assert.Equal(slot, member.UploadSlot);
        Assert.Equal(path, member.RelativePath);
        Assert.Equal(mimeType, member.MimeType);
        Assert.True(member.SizeBytes > 0);
        Assert.Equal(64, member.Sha256.Length);
    }

    private sealed class RecordingWslProcessRunner : IWslIfcHostProcessRunner
    {
        private readonly Queue<Func<CapturedCall, WslIfcHostProcessResult>> results = [];

        internal List<CapturedCall> Calls { get; } = [];

        internal void EnqueueSuccess(
            Func<CapturedCall, byte[]> response,
            byte[]? standardError = null) =>
            results.Enqueue(call => new WslIfcHostProcessResult(
                0,
                response(call),
                standardError ?? []));

        internal void EnqueueFailure(Func<CapturedCall, Exception> error) =>
            results.Enqueue(call => throw error(call));

        internal void EnqueueResult(
            Func<CapturedCall, WslIfcHostProcessResult> result) =>
            results.Enqueue(result);

        public async Task<WslIfcHostProcessResult> RunAsync(
            WslIfcHostProcessInvocation invocation,
            Func<Stream, CancellationToken, Task> writeStandardInput,
            CancellationToken cancellationToken)
        {
            using var input = new MemoryStream();
            await writeStandardInput(input, cancellationToken);
            var call = new CapturedCall(invocation, input.ToArray());
            Calls.Add(call);
            if (results.Count == 0)
            {
                throw new InvalidOperationException("No fake WSL response was queued.");
            }

            return results.Dequeue()(call);
        }

        public async Task<WslIfcHostStreamingResult> RunStreamingOutputAsync(
            WslIfcHostProcessInvocation invocation,
            Func<Stream, CancellationToken, Task> writeStandardInput,
            Func<Stream, CancellationToken, Task> readStandardOutput,
            CancellationToken cancellationToken)
        {
            using var input = new MemoryStream();
            await writeStandardInput(input, cancellationToken);
            var call = new CapturedCall(invocation, input.ToArray());
            Calls.Add(call);
            if (results.Count == 0)
            {
                throw new InvalidOperationException("No fake WSL response was queued.");
            }

            WslIfcHostProcessResult result = results.Dequeue()(call);
            using var output = new MemoryStream(result.StandardOutput, writable: false);
            await readStandardOutput(output, cancellationToken);
            return new WslIfcHostStreamingResult(
                result.ExitCode,
                result.StandardError);
        }
    }

    private sealed class DirectPythonHelperRunner(
        string helperPath,
        string workspaceRoot) : IWslIfcHostProcessRunner
    {
        private const string Wrapper =
            "import sys\n"
            + "from pathlib import Path\n"
            + "sys.path.insert(0, str(Path(sys.argv[1]).parent))\n"
            + "from ifc_helper import run_binary_once, IfcHelper\n"
            + "env={'ZHUOYU_BIM_WSL_ROOT':sys.argv[2],"
            + "'ZHUOYU_BIM_IFC_IMAGE':sys.argv[3]}\n"
            + "factory=lambda root,image: IfcHelper(root=root,image_ref=image,"
            + "filesystem_type=lambda _:'ext4')\n"
            + "raise SystemExit(run_binary_once(sys.stdin.buffer,sys.stdout.buffer,"
            + "environ=env,helper_factory=factory))\n";

        internal int Invocations { get; private set; }

        public async Task<WslIfcHostProcessResult> RunAsync(
            WslIfcHostProcessInvocation invocation,
            Func<Stream, CancellationToken, Task> writeStandardInput,
            CancellationToken cancellationToken)
        {
            string image = invocation.EnvironmentVariables["ZHUOYU_BIM_IFC_IMAGE"];
            var start = new ProcessStartInfo
            {
                FileName = "/usr/bin/python3",
                RedirectStandardInput = true,
                RedirectStandardOutput = true,
                RedirectStandardError = true,
                UseShellExecute = false,
            };
            start.ArgumentList.Add("-c");
            start.ArgumentList.Add(Wrapper);
            start.ArgumentList.Add(helperPath);
            start.ArgumentList.Add(workspaceRoot);
            start.ArgumentList.Add(image);
            using Process process = Process.Start(start)
                ?? throw new InvalidOperationException("Python helper did not start.");
            Invocations++;
            await writeStandardInput(process.StandardInput.BaseStream, cancellationToken);
            await process.StandardInput.BaseStream.FlushAsync(cancellationToken);
            process.StandardInput.Close();
            Task<byte[]> stdout = ReadAllAsync(process.StandardOutput.BaseStream);
            Task<byte[]> stderr = ReadAllAsync(process.StandardError.BaseStream);
            await process.WaitForExitAsync(cancellationToken);
            return new WslIfcHostProcessResult(
                process.ExitCode,
                await stdout,
                await stderr);
        }

        public Task<WslIfcHostStreamingResult> RunStreamingOutputAsync(
            WslIfcHostProcessInvocation invocation,
            Func<Stream, CancellationToken, Task> writeStandardInput,
            Func<Stream, CancellationToken, Task> readStandardOutput,
            CancellationToken cancellationToken) =>
            throw new NotSupportedException();

        private static async Task<byte[]> ReadAllAsync(Stream stream)
        {
            using var output = new MemoryStream();
            await stream.CopyToAsync(output);
            return output.ToArray();
        }
    }

    private sealed class CapturedCall
    {
        internal CapturedCall(
            WslIfcHostProcessInvocation invocation,
            byte[] standardInput)
        {
            Invocation = invocation;
            int newline = Array.IndexOf(standardInput, (byte)'\n');
            ReadOnlySpan<byte> header = newline < 0
                ? standardInput
                : standardInput.AsSpan(0, newline);
            using JsonDocument parsed = JsonDocument.Parse(header.ToArray());
            JsonElement root = parsed.RootElement;
            RequestId = root.GetProperty("requestId").GetString()!;
            ProtocolVersion = root.GetProperty("protocolVersion").GetString()!;
            Verb = root.GetProperty("verb").GetString()!;
            Payload = root.GetProperty("payload").Clone();
            BinaryBody = newline < 0
                ? []
                : standardInput[(newline + 1)..];
        }

        internal WslIfcHostProcessInvocation Invocation { get; }

        internal string RequestId { get; }

        internal string ProtocolVersion { get; }

        internal string Verb { get; }

        internal JsonElement Payload { get; }

        internal byte[] BinaryBody { get; }
    }

    private sealed class BoundedReadStream(byte[] content, int maximumReadSize)
        : MemoryStream(content, writable: false)
    {
        internal int MaximumRequestedBytes { get; private set; }

        public override int Read(byte[] buffer, int offset, int count)
        {
            Record(count);
            return base.Read(buffer, offset, count);
        }

        public override int Read(Span<byte> buffer)
        {
            Record(buffer.Length);
            return base.Read(buffer);
        }

        public override ValueTask<int> ReadAsync(
            Memory<byte> buffer,
            CancellationToken cancellationToken = default)
        {
            Record(buffer.Length);
            return base.ReadAsync(buffer, cancellationToken);
        }

        private void Record(int count)
        {
            if (count < 0 || count > maximumReadSize)
            {
                throw new InvalidOperationException(
                    "The source importer requested an unbounded read.");
            }

            MaximumRequestedBytes = Math.Max(MaximumRequestedBytes, count);
        }
    }

    private sealed class TemporaryDirectory : IDisposable
    {
        internal TemporaryDirectory()
        {
            Path = System.IO.Path.Combine(
                System.IO.Path.GetTempPath(),
                "zhuoyu-wsl-ifc-" + Guid.NewGuid().ToString("N"));
            Directory.CreateDirectory(Path);
        }

        internal string Path { get; }

        public void Dispose()
        {
            if (Directory.Exists(Path))
            {
                Directory.Delete(Path, recursive: true);
            }
        }
    }
}
