package com.zhuoyu.delivery.visualization.bimlw.runtime;

import com.zhuoyu.delivery.visualization.bimlw.platform.fragments.BimFragmentsProbeResultParser;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Builds the attempt-bound restricted Fragments semantic probe command. */
public final class BimFragmentsProbeContainerCommandBuilder
    implements BimFragmentsProbeCommandFactory {

    static final long MAX_FRAGMENTS_BYTES = 768L * 1024 * 1024;
    private static final String CONVERTER_VERSION = "3.4.7-probe-v1";
    private static final Pattern SHA256 = Pattern.compile("^[a-f0-9]{64}$");
    private static final Pattern IMAGE = Pattern.compile(
        "^[a-z0-9][a-z0-9./:_-]*@sha256:([a-f0-9]{64})$"
    );
    private static final Set<PosixFilePermission> OWNER_RWX = Set.of(
        PosixFilePermission.OWNER_READ,
        PosixFilePermission.OWNER_WRITE,
        PosixFilePermission.OWNER_EXECUTE
    );

    private final Path podmanExecutable;
    private final BimLwRestrictedWorkerIdentity workerIdentity;
    private final BimFragmentsProbeHostRuntimeIdentity hostIdentity;

    public BimFragmentsProbeContainerCommandBuilder(
        Path podmanExecutable,
        String imageReference,
        BimFragmentsProbeHostRuntimeIdentity hostIdentity
    ) {
        if (
            podmanExecutable == null
                || !podmanExecutable.isAbsolute()
                || unsafeToken(podmanExecutable.toString())
        ) {
            throw failure();
        }
        Matcher image = IMAGE.matcher(imageReference == null ? "" : imageReference);
        if (!image.matches()) throw failure();
        String digest = "sha256:" + image.group(1);
        this.podmanExecutable = podmanExecutable.normalize();
        this.workerIdentity = new BimLwRestrictedWorkerIdentity(
            imageReference,
            digest,
            digest
        );
        this.hostIdentity = java.util.Objects.requireNonNull(
            hostIdentity,
            "hostIdentity"
        );
    }

    @Override
    public BimFragmentsProbeCommand build(BimFragmentsProbeInvocation invocation) {
        try {
            if (
                invocation == null
                    || !SHA256.matcher(invocation.expectedSha256()).matches()
                    || invocation.expectedSizeBytes() <= 0L
                    || invocation.expectedSizeBytes() > MAX_FRAGMENTS_BYTES
            ) throw failure();

            Path attemptRoot = exactDirectory(invocation.attemptRoot());
            Path inputRoot = exactDirectory(invocation.inputRoot());
            Path snapshot = exactFile(invocation.snapshotPath());
            Path outputRoot = exactDirectory(invocation.outputRoot());
            BasicFileAttributes snapshotAttributes = Files.readAttributes(
                invocation.snapshotPath(),
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            if (
                !inputRoot.startsWith(attemptRoot)
                    || !snapshot.getParent().equals(inputRoot)
                    || !snapshot.getFileName().toString().equals("model.frag")
                    || snapshotAttributes.size() != invocation.expectedSizeBytes()
                    || !outputRoot.equals(
                        attemptRoot.resolve("output/fragments-probe-stage")
                    )
                    || !isEmptyDirectory(outputRoot)
                    || unsafeMountPath(snapshot)
                    || unsafeMountPath(outputRoot)
            ) throw failure();
            requireOwned(attemptRoot);
            requireOwned(inputRoot);
            requireOwned(snapshot);
            requireOwned(outputRoot);
            if (!Files.getPosixFilePermissions(outputRoot).equals(OWNER_RWX)) {
                throw failure();
            }

            Path resultDirectory = outputRoot.resolve("probe-result");
            Path result = resultDirectory.resolve("result.json");
            BimLwRestrictedContainerLifecycle lifecycle =
                BimLwRestrictedContainerLifecycle.create(
                    podmanExecutable,
                    BimLwContainerRuntimeKind.PODMAN_ROOTLESS,
                    attemptRoot,
                    "fragments-probe",
                    CONVERTER_VERSION,
                    invocation.executionScope(),
                    workerIdentity
                );
            List<String> arguments = new ArrayList<>();
            arguments.add(podmanExecutable.toString());
            arguments.addAll(List.of(
                "run",
                "--rm",
                "--name=" + lifecycle.containerName(),
                "--cidfile=" + lifecycle.cidFile()
            ));
            arguments.addAll(lifecycle.labelArguments());
            arguments.addAll(List.of(
                "--pull=never",
                "--network=none",
                "--http-proxy=false",
                "--read-only",
                "--ipc=none",
                "--cap-drop=ALL",
                "--security-opt=no-new-privileges",
                "--userns=keep-id",
                "--user=" + hostIdentity.containerUser(),
                "--pids-limit=256",
                "--cpus=4",
                "--memory=8192m",
                "--memory-swap=8192m",
                "--tmpfs=/tmp:rw,noexec,nosuid,nodev,size=2048m",
                "--ulimit=nofile=4096:4096",
                "--ulimit=fsize=4294967296:4294967296",
                "--env=HOME=/tmp",
                "--env=TMPDIR=/tmp",
                "--env=NODE_OPTIONS=--max-old-space-size=6144",
                "--mount=type=bind,src=" + snapshot
                    + ",dst=/input/model.frag,ro=true",
                "--mount=type=bind,src=" + outputRoot
                    + ",dst=/output,rw=true",
                workerIdentity.imageReference(),
                "/app/dist/src/fragments-probe-cli.js",
                "--input-root",
                "/input",
                "--input",
                "/input/model.frag",
                "--output-root",
                "/output",
                "--output",
                "/output/probe-result/result.json",
                "--expected-sha256",
                invocation.expectedSha256(),
                "--expected-size",
                Long.toString(invocation.expectedSizeBytes()),
                "--worker-build-id",
                workerIdentity.bakedWorkerBuildId()
            ));
            BimLwRestrictedContainerCommand restricted =
                new BimLwRestrictedContainerCommand(
                    BimLwRestrictedContainerStage.FRAGMENTS_PROBE,
                    arguments,
                    lifecycle,
                    outputRoot,
                    resultDirectory,
                    result,
                    BimFragmentsProbeResultParser.MAX_RESULT_BYTES,
                    Set.of("result.json"),
                    "/output/probe-result/result.json",
                    workerIdentity,
                    invocation.expectedSha256(),
                    invocation.expectedSizeBytes()
                );
            if (!restricted.hasAuthenticLaunchArguments()) throw failure();
            return new BimFragmentsProbeCommand(
                arguments,
                lifecycle.nameAbsenceArguments(),
                result,
                invocation.expectedSha256(),
                invocation.expectedSizeBytes(),
                workerIdentity.bakedWorkerBuildId(),
                restricted,
                invocation.ownershipProbe()
            );
        } catch (BimFragmentsProbeRuntimeException known) {
            throw known;
        } catch (Exception ignored) {
            throw failure();
        }
    }

    private void requireOwned(Path path) throws Exception {
        long uid = ((Number) Files.getAttribute(
            path,
            "unix:uid",
            LinkOption.NOFOLLOW_LINKS
        )).longValue();
        long gid = ((Number) Files.getAttribute(
            path,
            "unix:gid",
            LinkOption.NOFOLLOW_LINKS
        )).longValue();
        if (
            uid != hostIdentity.effectiveUserId()
                || gid != hostIdentity.effectiveGroupId()
        ) throw failure();
    }

    private static Path exactDirectory(Path value) throws Exception {
        BasicFileAttributes attributes = Files.readAttributes(
            value,
            BasicFileAttributes.class,
            LinkOption.NOFOLLOW_LINKS
        );
        if (!attributes.isDirectory() || attributes.isSymbolicLink()) {
            throw failure();
        }
        return value.toRealPath();
    }

    private static Path exactFile(Path value) throws Exception {
        BasicFileAttributes attributes = Files.readAttributes(
            value,
            BasicFileAttributes.class,
            LinkOption.NOFOLLOW_LINKS
        );
        if (!attributes.isRegularFile() || attributes.isSymbolicLink()) {
            throw failure();
        }
        return value.toRealPath();
    }

    private static boolean isEmptyDirectory(Path directory) throws Exception {
        try (var entries = Files.newDirectoryStream(directory)) {
            return !entries.iterator().hasNext();
        }
    }

    private static boolean unsafeMountPath(Path path) {
        return unsafeToken(path.toString()) || path.toString().contains(",");
    }

    private static boolean unsafeToken(String value) {
        return value.indexOf('\0') >= 0
            || value.indexOf('\n') >= 0
            || value.indexOf('\r') >= 0;
    }

    private static BimFragmentsProbeRuntimeException failure() {
        return new BimFragmentsProbeRuntimeException(
            "BIM_LW_FRAGMENTS_PROBE_RUNTIME_INVALID"
        );
    }
}
