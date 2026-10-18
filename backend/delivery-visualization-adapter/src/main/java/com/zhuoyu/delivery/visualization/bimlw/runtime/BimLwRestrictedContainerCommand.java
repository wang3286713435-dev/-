package com.zhuoyu.delivery.visualization.bimlw.runtime;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** One fixed-stage invocation which can only be constructed inside this package. */
public final class BimLwRestrictedContainerCommand {

    private static final Pattern CONTAINER_USER = Pattern.compile(
        "^--user=[1-9][0-9]*:[1-9][0-9]*$"
    );
    private static final Pattern IFC_BUILD = Pattern.compile(
        "^git-[a-f0-9]{40}$"
    );
    private static final Pattern SHA_256 = Pattern.compile(
        "^sha256:[a-f0-9]{64}$"
    );
    private static final Pattern MODEL_ID = Pattern.compile(
        "^[A-Za-z0-9][A-Za-z0-9._:-]{0,127}$"
    );

    private final BimLwRestrictedContainerStage stage;
    private final List<String> arguments;
    private final BimLwRestrictedContainerLifecycle lifecycle;
    private final Path outputRoot;
    private final Path outputDirectory;
    private final Path manifestPath;
    private final long maxOutputBytes;
    private final Set<String> expectedOutputFiles;
    private final String expectedStdoutManifest;
    private final BimLwRestrictedWorkerIdentity workerIdentity;
    private final String probeExpectedSha256;
    private final long probeExpectedSizeBytes;

    BimLwRestrictedContainerCommand(
        BimLwRestrictedContainerStage stage,
        List<String> arguments,
        BimLwRestrictedContainerLifecycle lifecycle,
        Path outputRoot,
        Path outputDirectory,
        Path manifestPath,
        long maxOutputBytes,
        Set<String> expectedOutputFiles,
        String expectedStdoutManifest,
        BimLwRestrictedWorkerIdentity workerIdentity
    ) {
        this(
            stage,
            arguments,
            lifecycle,
            outputRoot,
            outputDirectory,
            manifestPath,
            maxOutputBytes,
            expectedOutputFiles,
            expectedStdoutManifest,
            workerIdentity,
            null,
            -1L
        );
    }

    BimLwRestrictedContainerCommand(
        BimLwRestrictedContainerStage stage,
        List<String> arguments,
        BimLwRestrictedContainerLifecycle lifecycle,
        Path outputRoot,
        Path outputDirectory,
        Path manifestPath,
        long maxOutputBytes,
        Set<String> expectedOutputFiles,
        String expectedStdoutManifest,
        BimLwRestrictedWorkerIdentity workerIdentity,
        String probeExpectedSha256,
        long probeExpectedSizeBytes
    ) {
        this.stage = Objects.requireNonNull(stage, "stage");
        this.arguments = List.copyOf(
            Objects.requireNonNull(arguments, "arguments")
        );
        this.lifecycle = Objects.requireNonNull(lifecycle, "lifecycle");
        this.outputRoot = Objects.requireNonNull(outputRoot, "outputRoot");
        this.outputDirectory = Objects.requireNonNull(
            outputDirectory,
            "outputDirectory"
        );
        this.manifestPath = Objects.requireNonNull(
            manifestPath,
            "manifestPath"
        );
        this.maxOutputBytes = maxOutputBytes;
        this.expectedOutputFiles = Set.copyOf(
            Objects.requireNonNull(
                expectedOutputFiles,
                "expectedOutputFiles"
            )
        );
        this.expectedStdoutManifest = Objects.requireNonNull(
            expectedStdoutManifest,
            "expectedStdoutManifest"
        );
        this.workerIdentity = Objects.requireNonNull(
            workerIdentity,
            "workerIdentity"
        );
        this.probeExpectedSha256 = probeExpectedSha256;
        this.probeExpectedSizeBytes = probeExpectedSizeBytes;
        if (
            this.arguments.isEmpty()
                || maxOutputBytes <= 0L
                || this.expectedOutputFiles.isEmpty()
                || expectedStdoutManifest.isBlank()
                || (
                    stage == BimLwRestrictedContainerStage.FRAGMENTS_PROBE
                        && (
                            probeExpectedSha256 == null
                                || !probeExpectedSha256.matches("[a-f0-9]{64}")
                                || probeExpectedSizeBytes <= 0L
                        )
                )
        ) {
            throw new IllegalArgumentException("container command is invalid");
        }
    }

    public BimLwRestrictedContainerStage stage() {
        return stage;
    }

    public List<String> arguments() {
        return arguments;
    }

    public BimLwRestrictedContainerLifecycle lifecycle() {
        return lifecycle;
    }

    public Path outputRoot() {
        return outputRoot;
    }

    public Path outputDirectory() {
        return outputDirectory;
    }

    public Path manifestPath() {
        return manifestPath;
    }

    public long maxOutputBytes() {
        return maxOutputBytes;
    }

    public Set<String> expectedOutputFiles() {
        return expectedOutputFiles;
    }

    public String expectedStdoutManifest() {
        return expectedStdoutManifest;
    }

    public BimLwRestrictedWorkerIdentity workerIdentity() {
        return workerIdentity;
    }

    public String containerName() {
        return lifecycle.containerName();
    }

    public Path cidFile() {
        return lifecycle.cidFile();
    }

    /** Runner-side independent argv/lifecycle authenticity boundary. */
    boolean hasAuthenticLaunchArguments() {
        try {
            if (
                !workerIdentity.imageReference().equals(
                    lifecycle.expectedImageReference()
                )
                    || !workerIdentity.imageDigest().equals(
                        lifecycle.expectedImageDigest()
                    )
                    || !stageRole().equals(lifecycle.role())
                    || !"conversion".equals(lifecycle.purpose())
            ) {
                return false;
            }
            Path attemptRoot = lifecycle.cidFile().getParent();
            if (
                !safeAbsolute(attemptRoot)
                    || !safeAbsolute(outputRoot)
                    || !outputRoot.startsWith(attemptRoot)
                    || !lifecycle.cidFile().equals(
                        attemptRoot.resolve(
                            "." + lifecycle.containerName() + ".cid"
                        )
                    )
            ) {
                return false;
            }
            ArgumentCursor cursor = new ArgumentCursor(arguments);
            if (!cursor.consume(List.of(
                lifecycle.runtimeExecutable().toString(),
                "run",
                "--rm",
                "--name=" + lifecycle.containerName(),
                "--cidfile=" + lifecycle.cidFile()
            ))) {
                return false;
            }
            if (!cursor.consume(lifecycle.labelArguments())) return false;
            if (!cursor.consume(List.of(
                "--pull=never",
                "--network=none"
            ))) {
                return false;
            }
            if (
                lifecycle.runtimeKind()
                    == BimLwContainerRuntimeKind.PODMAN_ROOTLESS
            ) {
                if (!cursor.consume("--http-proxy=false")) return false;
            }
            if (!cursor.consume(List.of(
                "--read-only",
                "--ipc=none",
                "--cap-drop=ALL",
                "--security-opt=no-new-privileges"
            ))) {
                return false;
            }
            if (
                lifecycle.runtimeKind()
                    == BimLwContainerRuntimeKind.PODMAN_ROOTLESS
            ) {
                if (
                    !cursor.consume("--userns=keep-id")
                        || !cursor.consumeMatching(CONTAINER_USER)
                ) {
                    return false;
                }
            } else if (
                !cursor.consume("--user=65532:65532")
            ) {
                return false;
            }
            if (!cursor.consume(List.of(
                "--pids-limit=256",
                "--cpus=4",
                "--memory=8192m",
                "--memory-swap=8192m",
                "--tmpfs=/tmp:rw,noexec,nosuid,nodev,size=2048m",
                "--ulimit=nofile=4096:4096",
                "--ulimit=fsize=4294967296:4294967296",
                "--env=HOME=/tmp",
                "--env=TMPDIR=/tmp"
            ))) {
                return false;
            }
            return switch (stage) {
                case IFC_EVIDENCE -> authenticIfc(
                    cursor,
                    attemptRoot
                );
                case FRAGMENTS_CANDIDATE -> authenticFragments(
                    cursor,
                    attemptRoot
                );
                case FRAGMENTS_PROBE -> authenticProbe(cursor, attemptRoot);
            };
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    @Override
    public String toString() {
        return "BimLwRestrictedContainerCommand[stage=" + stage
            + ", arguments=<redacted>, lifecycle=<redacted>"
            + ", outputRoot=<redacted>, outputDirectory=<redacted>"
            + ", manifestPath=<redacted>, maxOutputBytes=" + maxOutputBytes
            + ", expectedOutputFiles=<redacted>"
            + ", expectedStdoutManifest=<redacted>"
            + ", workerIdentity=<redacted>]";
    }

    private boolean authenticIfc(
        ArgumentCursor cursor,
        Path attemptRoot
    ) {
        Path expectedOutput = outputRoot.resolve("evidence");
        if (
            !outputDirectory.equals(expectedOutput)
                || !manifestPath.equals(expectedOutput.resolve("manifest.json"))
                || !IFC_BUILD.matcher(
                    workerIdentity.bakedWorkerBuildId()
                ).matches()
        ) {
            return false;
        }
        Path source = attemptRoot.resolve("input/source.ifc");
        return cursor.consume(List.of(
            "--env=PYTHONDONTWRITEBYTECODE=1",
            "--env=PYTHONUNBUFFERED=1",
            "--mount=type=bind,src=" + source
                + ",dst=/attempt/input/source.ifc,ro=true",
            "--mount=type=bind,src=" + outputRoot
                + ",dst=/attempt/output",
            "--entrypoint=zhuoyu-ifc-evidence",
            workerIdentity.imageReference(),
            "--attempt-root",
            "/attempt",
            "--source",
            "input/source.ifc",
            "--output",
            "output/evidence",
            "--worker-build-id",
            workerIdentity.bakedWorkerBuildId()
        )) && cursor.exhausted();
    }

    private boolean authenticFragments(
        ArgumentCursor cursor,
        Path attemptRoot
    ) {
        Path expectedOutput = outputRoot.resolve("candidate-package");
        if (
            !outputDirectory.equals(expectedOutput)
                || !manifestPath.equals(expectedOutput.resolve("manifest.json"))
                || !workerIdentity.bakedWorkerBuildId().equals(
                    workerIdentity.imageDigest()
                )
        ) {
            return false;
        }
        Path source = attemptRoot.resolve("input/source.ifc");
        if (!cursor.consume(List.of(
            "--env=NODE_OPTIONS=--max-old-space-size=6144",
            "--mount=type=bind,src=" + source
                + ",dst=/input/source.ifc,ro=true"
        ))) {
            return false;
        }
        String evidenceMount = cursor.next();
        if (!safeEvidenceMount(evidenceMount, attemptRoot)) return false;
        if (!cursor.consume(List.of(
            "--mount=type=bind,src=" + outputRoot + ",dst=/output",
            workerIdentity.imageReference(),
            "/app/dist/src/candidate-bootstrap.js",
            "--input",
            "/input/source.ifc",
            "--evidence",
            "/evidence",
            "--output",
            "/output/candidate-package",
            "--worker-build-id",
            workerIdentity.imageDigest(),
            "--ifc-image-digest"
        ))) {
            return false;
        }
        if (!cursor.consumeMatching(SHA_256)) return false;
        if (!cursor.consume("--model-id")) return false;
        return cursor.consumeMatching(MODEL_ID) && cursor.exhausted();
    }

    private boolean authenticProbe(
        ArgumentCursor cursor,
        Path attemptRoot
    ) {
        if (
            !outputDirectory.equals(outputRoot.resolve("probe-result"))
                || !manifestPath.equals(outputDirectory.resolve("result.json"))
                || !expectedOutputFiles.equals(Set.of("result.json"))
                || !workerIdentity.bakedWorkerBuildId().equals(
                    workerIdentity.imageDigest()
                )
                || !outputRoot.equals(
                    attemptRoot.resolve("output/fragments-probe-stage")
                )
        ) {
            return false;
        }
        if (!cursor.consume("--env=NODE_OPTIONS=--max-old-space-size=6144")) {
            return false;
        }
        String snapshotMount = cursor.next();
        String mountPrefix = "--mount=type=bind,src=";
        String mountSuffix = ",dst=/input/model.frag,ro=true";
        if (
            snapshotMount == null
                || !snapshotMount.startsWith(mountPrefix)
                || !snapshotMount.endsWith(mountSuffix)
        ) {
            return false;
        }
        Path snapshot = Path.of(snapshotMount.substring(
            mountPrefix.length(),
            snapshotMount.length() - mountSuffix.length()
        ));
        if (
            !safeAbsolute(snapshot)
                || !snapshot.startsWith(attemptRoot)
                || !snapshot.getFileName().toString().equals("model.frag")
        ) {
            return false;
        }
        return cursor.consume(List.of(
            "--mount=type=bind,src=" + outputRoot + ",dst=/output,rw=true",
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
            probeExpectedSha256,
            "--expected-size",
            Long.toString(probeExpectedSizeBytes),
            "--worker-build-id",
            workerIdentity.bakedWorkerBuildId()
        )) && cursor.exhausted();
    }

    private String stageRole() {
        return switch (stage) {
            case IFC_EVIDENCE -> "ifc-evidence";
            case FRAGMENTS_CANDIDATE -> "fragments-candidate";
            case FRAGMENTS_PROBE -> "fragments-probe";
        };
    }

    private static boolean safeEvidenceMount(
        String argument,
        Path attemptRoot
    ) {
        String prefix = "--mount=type=bind,src=";
        String suffix = ",dst=/evidence,ro=true";
        if (
            argument == null
                || !argument.startsWith(prefix)
                || !argument.endsWith(suffix)
        ) {
            return false;
        }
        String value = argument.substring(
            prefix.length(),
            argument.length() - suffix.length()
        );
        Path evidence = Path.of(value);
        return safeAbsolute(evidence)
            && evidence.startsWith(attemptRoot)
            && !evidence.equals(attemptRoot);
    }

    private static boolean safeAbsolute(Path path) {
        return path != null
            && path.isAbsolute()
            && path.equals(path.normalize())
            && !BimLwRestrictedContainerPaths.unsafeMount(path);
    }

    private static final class ArgumentCursor {

        private final List<String> arguments;
        private int index;

        private ArgumentCursor(List<String> arguments) {
            this.arguments = arguments;
        }

        private boolean consume(String expected) {
            return expected.equals(next());
        }

        private boolean consume(List<String> expected) {
            for (String value : expected) {
                if (!consume(value)) return false;
            }
            return true;
        }

        private boolean consumeMatching(Pattern pattern) {
            String value = next();
            return value != null && pattern.matcher(value).matches();
        }

        private String next() {
            return index < arguments.size() ? arguments.get(index++) : null;
        }

        private boolean exhausted() {
            return index == arguments.size();
        }
    }
}
