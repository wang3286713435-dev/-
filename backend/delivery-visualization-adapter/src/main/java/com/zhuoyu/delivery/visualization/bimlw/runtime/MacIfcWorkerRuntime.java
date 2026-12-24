package com.zhuoyu.delivery.visualization.bimlw.runtime;

import com.sun.security.auth.module.UnixSystem;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ContainerExecutionScope;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2IfcWorkerRuntimeException;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2IfcWorkerRuntimePort;
import com.zhuoyu.delivery.visualization.bimlw.application.validation.BimArtifactSemanticValidator.FragmentsSnapshot;
import com.zhuoyu.delivery.visualization.bimlw.artifact.BimArtifactExpectedSource;
import com.zhuoyu.delivery.visualization.bimlw.artifact.BimArtifactPackageReader;
import com.zhuoyu.delivery.visualization.bimlw.artifact.VerifiedBimArtifactPackage.VerifiedArtifact;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2DesiredTarget;
import com.zhuoyu.delivery.visualization.bimlw.platform.fragments.BimFragmentsProbeResultParser;
import com.zhuoyu.delivery.visualization.bimlw.platform.fragments.RestrictedFragmentsProbeAdapter;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwLiveProgressTracker;
import com.zhuoyu.delivery.visualization.bimlw.source.BimSourceMaterializer;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Objects;
import static com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2IfcWorkerRuntimeException.Disposition.*;

/** Local execution of the Mac image pair. The owning attempt supplies its live slot and lease. */
public final class MacIfcWorkerRuntime implements BimLwV2IfcWorkerRuntimePort {
    static final String IFC_LEAF = "sha256:8817f4ca8ee30f47f99bdd02627c79581732302355f0cc0043eb6a0599d49b91";
    static final String IFC_BUILD = "git-c54f6574be04fa3c5bc37e444af1d77b5849b8cf";
    static final String FRAGMENTS_LEAF = "sha256:5e9490827eb520a85d0f9c5fd005d58dbd6ddf5944834ce80f73c3ac46c12032";

    /** Set these to the resources available to this one claimed source and host window. */
    public record Budget(long maxSourceBytes, int memoryMiB, int cpuCount, Duration stageTimeout) {
        public Budget {
            if (maxSourceBytes <= 0 || maxSourceBytes > BimSourceMaterializer.MAX_SOURCE_BYTES
                || memoryMiB < 512 || memoryMiB > 10240 || cpuCount < 1 || cpuCount > 8
                || stageTimeout.toSeconds() < 30 || stageTimeout.compareTo(Duration.ofHours(2)) > 0) {
                throw new IllegalArgumentException("Invalid Mac converter resource budget");
            }
        }
    }

    /** All paths and engine identities come from trusted deployment/host observations. */
    public record Site(Path node, Path stageScript, String runnerSha256, Path docker, Path socket,
                       String socketIdentity, String daemonId, long backendPid, Path attemptRoot, Budget budget) {
        public Site {
            for (Path path : new Path[]{node, stageScript, docker, socket, attemptRoot}) {
                if (!path.isAbsolute() || !path.normalize().equals(path)) throw new IllegalArgumentException("Mac site path");
            }
            if (!runnerSha256.matches("[a-f0-9]{64}") || !socketIdentity.matches("[a-f0-9]{64}")
                || !daemonId.matches("[A-Za-z0-9][A-Za-z0-9:._-]{7,127}") || backendPid <= 0) {
                throw new IllegalArgumentException("Invalid measured Mac site identity");
            }
            Objects.requireNonNull(budget);
        }
    }

    private final Site site;
    private final MacIfcTerminalEvidence.Attempt journal;

    private MacIfcWorkerRuntime(Site site, MacIfcTerminalEvidence.Attempt journal) {
        this.site = Objects.requireNonNull(site);
        this.journal = journal;
    }

    public static BimLwV2DesiredTarget supportedTarget() {
        return new BimLwV2DesiredTarget(FRAGMENTS_LEAF, "3.4.7",
            BimLwV2OpenIfcConfigIdentity.compactPropertiesConfigHash("0.8.5", IFC_BUILD, IFC_LEAF), IFC_LEAF);
    }

    public static BimLwV2IfcWorkerRuntimePort forClaim(ModelIdentity source, BimLwV2DesiredTarget target,
            BimLwV2ContainerExecutionScope scope, Site site, MacPinnedIfcRuntimeAdapter.HostAuthority host, Clock clock) {
        return guarded(source, target, scope, site, host, clock, null);
    }

    static BimLwV2IfcWorkerRuntimePort guarded(ModelIdentity source, BimLwV2DesiredTarget target,
            BimLwV2ContainerExecutionScope scope, Site site, MacPinnedIfcRuntimeAdapter.HostAuthority host,
            Clock clock, MacIfcTerminalEvidence.Attempt journal) {
        if (!supportedTarget().equals(target)) throw fail("BIM_LW_MAC_RUNTIME_TARGET_MISMATCH", FINAL);
        return new MacPinnedIfcRuntimeAdapter(source, target, scope, site.runnerSha256(), site.backendPid(),
            clock, host, new MacIfcWorkerRuntime(site, journal));
    }

    @Override
    public CandidateResult execute(Command command) {
        var identity = command.modelIdentity();
        if (identity.sourceSizeBytes() > site.budget().maxSourceBytes()) throw fail("BIM_LW_MAC_HOST_BUDGET", RETRYABLE);
        try {
            var root = site.attemptRoot();
            Path source = command.sourcePath();
            Path output = command.outputRoot();
            if (!root.toRealPath().equals(root) || !source.equals(root.resolve("input/source.ifc"))
                || !source.toRealPath().equals(source) || !output.equals(root.resolve("output"))) {
                throw fail("BIM_LW_MAC_RUNTIME_SCOPE_INVALID", FINAL);
            }
            var local = command.localSourceIdentity();
            command.ownershipProbe().assertOwned();
            checkFile(source, local.sizeBytes(), local.checksum(), local.fileKey(), null, command);
            String marker = BimLwRestrictedContainerLifecycle.readCleanupMarkerHash(root);
            if (journal != null) journal.materialized(root, marker);
            var stage = new MacIfcWorkerStage(site, command, marker, new UnixSystem().getUid(), journal);
            createDirectory(output);
            Path evidenceRoot = createDirectory(output.resolve("ifc-evidence-stage"));
            long expectedEvidenceSeconds = Math.max(15L, local.sizeBytes() / (512L * 1024L));
            BimLwLiveProgressTracker.reportCurrentJobTimedStage(
                "EVIDENCE", 15, 44, expectedEvidenceSeconds, "正在解析模型构件与属性"
            );
            stage.run("evidence", source, local.checksum(), local.sizeBytes(), null, evidenceRoot);
            Path candidateRoot = createDirectory(output.resolve("fragments-candidate-stage"));
            long expectedCandidateSeconds = Math.max(10L, local.sizeBytes() / (2_500_000L));
            BimLwLiveProgressTracker.reportCurrentJobTimedStage(
                "CANDIDATE", 45, 58, expectedCandidateSeconds, "正在生成轻量化几何包"
            );
            stage.run("candidate", source, local.checksum(), local.sizeBytes(), evidenceRoot.resolve("ifcopenshell"), candidateRoot);
            checkFile(source, local.sizeBytes(), local.checksum(), local.fileKey(), null, command);
            Path result = candidateRoot.resolve("candidate-package");
            var verified = new BimArtifactPackageReader().readAndVerify(result, new BimArtifactExpectedSource(local.checksum(), local.sizeBytes()));
            if (!FRAGMENTS_LEAF.equals(verified.converter().workerBuildId())
                || !command.desiredTarget().converterVersion().equals(verified.converter().version())
                || !command.desiredTarget().configDigest().equals(verified.config().hash())) {
                throw fail("BIM_LW_MAC_PACKAGE_TARGET_MISMATCH", FINAL);
            }
            VerifiedArtifact fragments = verified.artifacts().stream().filter(a -> a.relativePath().equals("model.frag")).findFirst().orElseThrow();
            var nativeProbe = new RestrictedFragmentsProbeAdapter(invocation -> {
                try {
                    BimLwLiveProgressTracker.reportCurrentJobFixed("PROBE", 64, "正在校验轻量化几何包…");
                    createDirectory(invocation.outputRoot().resolve("probe-result"));
                    stage.run("probe", invocation.snapshotPath(), invocation.expectedSha256(),
                        invocation.expectedSizeBytes(), null, invocation.outputRoot());
                    Path json = invocation.outputRoot().resolve("probe-result/result.json");
                    if (!json.toRealPath().equals(json) || !Files.isRegularFile(json, LinkOption.NOFOLLOW_LINKS)
                        || Files.size(json) > BimFragmentsProbeResultParser.MAX_RESULT_BYTES) {
                        throw fail("BIM_LW_MAC_PROBE_RESULT_INVALID", FINAL);
                    }
                    return new BimFragmentsProbeResultParser().parse(Files.readAllBytes(json),
                        invocation.expectedSha256(), invocation.expectedSizeBytes(), FRAGMENTS_LEAF);
                } catch (IOException failure) {
                    throw fail("BIM_LW_MAC_PROBE_IO", RETRYABLE);
                }
            }, root).bind(root, command.executionScope(), () -> { command.ownershipProbe().assertOwned(); return true; });
            return new CandidateResult(result, snapshot -> {
                if (!fragments.checksum().equals(snapshot.checksum()) || fragments.sizeBytes() != snapshot.sizeBytes()) {
                    throw fail("BIM_LW_MAC_SEALED_IDENTITY_MISMATCH", FINAL);
                }
                // The semantic validator owns its temporary file outside the attempt. Only its verified bytes enter the sandbox.
                Path sealed = createDirectory(root.resolve("input/sealed-probe")).resolve("model.frag");
                try (var out = Files.newOutputStream(sealed, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                    checkFile(snapshot.path(), snapshot.sizeBytes(), snapshot.checksum(), null, out, command);
                }
                Files.setPosixFilePermissions(sealed, PosixFilePermissions.fromString("r--------"));
                try {
                    return nativeProbe.inspect(new FragmentsSnapshot(sealed, snapshot.checksum(), snapshot.sizeBytes()));
                } finally {
                    command.ownershipProbe().assertOwned();
                }
            });
        } catch (BimLwV2IfcWorkerRuntimeException known) {
            throw known;
        } catch (IOException failure) {
            throw fail("BIM_LW_MAC_LOCAL_IO", RETRYABLE);
        } catch (Exception failure) {
            throw fail("BIM_LW_MAC_RUNTIME_EVIDENCE_INVALID", FINAL);
        }
    }

    private static Path createDirectory(Path path) throws IOException {
        return Files.createDirectory(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
    }

    private static void checkFile(Path path, long size, String checksum, String fileKey, OutputStream copy, Command command)
            throws Exception {
        command.ownershipProbe().assertOwned();
        BasicFileAttributes before = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!before.isRegularFile() || before.size() != size || before.fileKey() == null
            || (fileKey != null && !fileKey.equals(before.fileKey().toString()))) {
            throw fail("BIM_LW_MAC_SOURCE_IDENTITY_CHANGED", FINAL);
        }
        var digest = MessageDigest.getInstance("SHA-256");
        long count = 0, nextCheck = 8L << 20;
        byte[] block = new byte[128 * 1024];
        try (var stream = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            int n;
            while ((n = stream.read(block)) != -1) {
                count += n;
                if (count > size) throw fail("BIM_LW_MAC_SOURCE_IDENTITY_CHANGED", FINAL);
                digest.update(block, 0, n);
                if (copy != null) copy.write(block, 0, n);
                if (count >= nextCheck) {
                    command.ownershipProbe().assertOwned();
                    nextCheck = count + (8L << 20);
                }
            }
        }
        BasicFileAttributes after = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (count != size || !before.fileKey().equals(after.fileKey()) || !before.lastModifiedTime().equals(after.lastModifiedTime())
            || !checksum.equals(HexFormat.of().formatHex(digest.digest()))) {
            throw fail("BIM_LW_MAC_SOURCE_IDENTITY_CHANGED", FINAL);
        }
        command.ownershipProbe().assertOwned();
    }

    static BimLwV2IfcWorkerRuntimeException fail(String code, BimLwV2IfcWorkerRuntimeException.Disposition disposition) {
        return new BimLwV2IfcWorkerRuntimeException(code, "Mac IFC conversion could not complete", disposition, null);
    }
}
