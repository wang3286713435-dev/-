package com.zhuoyu.delivery.visualization.bimlw.runtime;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Builds only the fixed full Fragments CLI stage; arbitrary argv is impossible. */
public final class BimFragmentsCandidateContainerCommandBuilder {

    private static final String CONVERTER_VERSION = "3.4.7";
    static final long MAX_OUTPUT_BYTES = 4L * 1024 * 1024 * 1024;
    private static final Pattern WORKER_BUILD = Pattern.compile(
        "^sha256:[a-f0-9]{64}$"
    );
    private static final Pattern MODEL_ID = Pattern.compile(
        "^[A-Za-z0-9][A-Za-z0-9._:-]{0,127}$"
    );
    private static final Set<String> OUTPUT_FILES = Set.of(
        "model.frag",
        "properties.json",
        "relations.json",
        "component-index.json",
        "model-metadata.json",
        "quality-report.json",
        "thumbnail.png",
        "preview.png",
        "manifest.json"
    );

    private final Path runtimeExecutable;
    private final BimLwContainerRuntimeKind runtimeKind;
    private final BimLwRestrictedWorkerIdentity workerIdentity;
    private final BimFragmentsProbeHostRuntimeIdentity hostIdentity;

    public BimFragmentsCandidateContainerCommandBuilder(
        Path runtimeExecutable,
        BimLwContainerRuntimeKind runtimeKind,
        String imageReference,
        String bakedWorkerBuildId,
        BimFragmentsProbeHostRuntimeIdentity hostIdentity
    ) {
        this(
            runtimeExecutable,
            runtimeKind,
            imageReference,
            bakedWorkerBuildId,
            hostIdentity,
            detectHostSystem()
        );
    }

    BimFragmentsCandidateContainerCommandBuilder(
        Path runtimeExecutable,
        BimLwContainerRuntimeKind runtimeKind,
        String imageReference,
        String bakedWorkerBuildId,
        BimFragmentsProbeHostRuntimeIdentity hostIdentity,
        String hostSystem
    ) {
        try {
            if (
                runtimeExecutable == null
                    || !runtimeExecutable.isAbsolute()
                    || runtimeKind == null
                    || BimLwRestrictedContainerPaths.unsafeMount(
                        runtimeExecutable
                    )
                    || !WORKER_BUILD.matcher(
                        bakedWorkerBuildId == null ? "" : bakedWorkerBuildId
                    ).matches()
                    || (
                        runtimeKind
                            == BimLwContainerRuntimeKind.DOCKER_DESKTOP_CANDIDATE
                            && !"Darwin".equals(hostSystem)
                    )
            ) {
                throw failure();
            }
            this.runtimeExecutable = runtimeExecutable.normalize();
            this.runtimeKind = runtimeKind;
            String digest = imageReference == null
                ? ""
                : imageReference.substring(
                    imageReference.lastIndexOf("@") + 1
                );
            if (!java.util.Objects.equals(digest, bakedWorkerBuildId)) {
                throw failure();
            }
            this.workerIdentity = new BimLwRestrictedWorkerIdentity(
                imageReference,
                digest,
                bakedWorkerBuildId
            );
            this.hostIdentity = java.util.Objects.requireNonNull(
                hostIdentity,
                "hostIdentity"
            );
        } catch (BimLwRestrictedContainerRuntimeException known) {
            throw known;
        } catch (Exception ignored) {
            throw failure();
        }
    }

    public String converterVersion() {
        return CONVERTER_VERSION;
    }

    public String workerBuildId() {
        return workerIdentity.bakedWorkerBuildId();
    }

    public BimLwRestrictedContainerCommand build(
        BimFragmentsCandidateInvocation invocation
    ) {
        try {
            if (
                invocation == null
                    || !MODEL_ID.matcher(invocation.modelId()).matches()
            ) {
                throw failure();
            }
            BimLwRestrictedContainerPaths.ValidatedOutput paths =
                BimLwRestrictedContainerPaths.validateNewOutput(
                    invocation.attemptRoot(),
                    invocation.sourcePath(),
                    invocation.outputRoot(),
                    invocation.candidateDirectory(),
                    BimLwRestrictedContainerStage.FRAGMENTS_CANDIDATE
                );
            if (
                !"candidate-package".equals(
                    paths.outputDirectory().getFileName().toString()
                )
            ) {
                throw failure();
            }
            BimLwRestrictedContainerPaths.requireAttemptBindPermissions(
                paths,
                hostIdentity,
                BimLwRestrictedContainerStage.FRAGMENTS_CANDIDATE
            );
            Path evidence =
                BimLwRestrictedContainerPaths.validateEvidenceDirectory(
                    invocation.attemptRoot(),
                    invocation.evidenceDirectory(),
                    BimLwRestrictedContainerStage.FRAGMENTS_CANDIDATE
                );
            BimLwRestrictedContainerPaths.requireEvidencePermissions(
                evidence,
                hostIdentity,
                BimLwRestrictedContainerStage.FRAGMENTS_CANDIDATE
            );
            BimLwRestrictedContainerLifecycle lifecycle =
                BimLwRestrictedContainerLifecycle.create(
                    runtimeExecutable,
                    runtimeKind,
                    invocation.attemptRoot(),
                    "fragments-candidate",
                    CONVERTER_VERSION,
                    invocation.executionScope(),
                    workerIdentity
                );
            List<String> arguments = new ArrayList<>();
            arguments.add(runtimeExecutable.toString());
            arguments.addAll(List.of(
                "run",
                "--rm",
                "--name=" + lifecycle.containerName(),
                "--cidfile=" + lifecycle.cidFile()
            ));
            arguments.addAll(lifecycle.labelArguments());
            arguments.addAll(List.of(
                "--pull=never",
                "--network=none"
            ));
            if (runtimeKind == BimLwContainerRuntimeKind.PODMAN_ROOTLESS) {
                arguments.add("--http-proxy=false");
            }
            arguments.addAll(List.of(
                "--read-only",
                "--ipc=none",
                "--cap-drop=ALL",
                "--security-opt=no-new-privileges"
            ));
            if (runtimeKind == BimLwContainerRuntimeKind.PODMAN_ROOTLESS) {
                arguments.add("--userns=keep-id");
                arguments.add("--user=" + hostIdentity.containerUser());
            } else {
                arguments.add("--user=65532:65532");
            }
            arguments.addAll(List.of(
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
                "--mount=type=bind,src=" + paths.source()
                    + ",dst=/input/source.ifc,ro=true",
                "--mount=type=bind,src=" + evidence
                    + ",dst=/evidence,ro=true",
                "--mount=type=bind,src=" + paths.outputRoot()
                    + ",dst=/output",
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
                "--ifc-image-digest",
                invocation.ifcImageDigest(),
                "--model-id",
                invocation.modelId()
            ));
            return new BimLwRestrictedContainerCommand(
                BimLwRestrictedContainerStage.FRAGMENTS_CANDIDATE,
                arguments,
                lifecycle,
                paths.outputRoot(),
                paths.outputDirectory(),
                paths.outputDirectory().resolve("manifest.json"),
                MAX_OUTPUT_BYTES,
                OUTPUT_FILES,
                "/output/candidate-package/manifest.json",
                workerIdentity
            );
        } catch (BimLwRestrictedContainerRuntimeException known) {
            throw known;
        } catch (Exception ignored) {
            throw failure();
        }
    }

    private static BimLwRestrictedContainerRuntimeException failure() {
        return BimLwRestrictedContainerPaths.failure(
            BimLwRestrictedContainerStage.FRAGMENTS_CANDIDATE
        );
    }

    private static String detectHostSystem() {
        String name = System.getProperty("os.name", "").toLowerCase(
            java.util.Locale.ROOT
        );
        if (name.contains("mac") || name.contains("darwin")) return "Darwin";
        if (name.contains("linux")) return "Linux";
        return "Unsupported";
    }
}
