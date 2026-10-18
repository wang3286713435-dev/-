package com.zhuoyu.delivery.visualization.bimlw.runtime;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Builds only the fixed IfcOpenShell evidence stage; arbitrary argv is impossible. */
public final class IfcOpenShellEvidenceContainerCommandBuilder {

    private static final String CONVERTER_VERSION = "0.8.5";
    static final long MAX_OUTPUT_BYTES =
        BimLwRestrictedContainerPaths.MAX_EVIDENCE_TOTAL_BYTES;
    private static final Pattern WORKER_BUILD = Pattern.compile(
        "^git-[a-f0-9]{40}$"
    );
    private static final Set<String> OUTPUT_FILES = Set.of(
        "model-metadata.json",
        "component-index.json",
        "quality-report.json",
        "manifest.json"
    );

    private final Path podmanExecutable;
    private final BimLwContainerRuntimeKind runtimeKind;
    private final BimLwRestrictedWorkerIdentity workerIdentity;
    private final BimFragmentsProbeHostRuntimeIdentity hostIdentity;

    public IfcOpenShellEvidenceContainerCommandBuilder(
        Path podmanExecutable,
        BimLwContainerRuntimeKind runtimeKind,
        String imageReference,
        String bakedWorkerBuildId,
        BimFragmentsProbeHostRuntimeIdentity hostIdentity
    ) {
        this(
            podmanExecutable,
            runtimeKind,
            imageReference,
            bakedWorkerBuildId,
            hostIdentity,
            detectHostSystem()
        );
    }

    IfcOpenShellEvidenceContainerCommandBuilder(
        Path podmanExecutable,
        BimLwContainerRuntimeKind runtimeKind,
        String imageReference,
        String bakedWorkerBuildId,
        BimFragmentsProbeHostRuntimeIdentity hostIdentity,
        String hostSystem
    ) {
        try {
            if (
                podmanExecutable == null
                    || !podmanExecutable.isAbsolute()
                    || runtimeKind == null
                    || BimLwRestrictedContainerPaths.unsafeMount(
                        podmanExecutable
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
            this.podmanExecutable = podmanExecutable.normalize();
            this.runtimeKind = runtimeKind;
            String digest = imageReference == null
                ? ""
                : imageReference.substring(
                    imageReference.lastIndexOf("@") + 1
                );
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

    public String imageDigest() {
        return workerIdentity.imageDigest();
    }

    public BimLwRestrictedContainerCommand build(
        IfcOpenShellEvidenceInvocation invocation
    ) {
        try {
            if (invocation == null) throw failure();
            BimLwRestrictedContainerPaths.ValidatedOutput paths =
                BimLwRestrictedContainerPaths.validateNewOutput(
                    invocation.attemptRoot(),
                    invocation.sourcePath(),
                    invocation.outputRoot(),
                    invocation.evidenceDirectory(),
                    BimLwRestrictedContainerStage.IFC_EVIDENCE
                );
            if (
                !"evidence".equals(
                    paths.outputDirectory().getFileName().toString()
                )
            ) {
                throw failure();
            }
            BimLwRestrictedContainerPaths.requireAttemptBindPermissions(
                paths,
                hostIdentity,
                BimLwRestrictedContainerStage.IFC_EVIDENCE
            );
            BimLwRestrictedContainerLifecycle lifecycle =
                BimLwRestrictedContainerLifecycle.create(
                    podmanExecutable,
                    runtimeKind,
                    invocation.attemptRoot(),
                    "ifc-evidence",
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
                "--env=PYTHONDONTWRITEBYTECODE=1",
                "--env=PYTHONUNBUFFERED=1",
                "--mount=type=bind,src=" + paths.source()
                    + ",dst=/attempt/input/source.ifc,ro=true",
                "--mount=type=bind,src=" + paths.outputRoot()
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
            ));
            return new BimLwRestrictedContainerCommand(
                BimLwRestrictedContainerStage.IFC_EVIDENCE,
                arguments,
                lifecycle,
                paths.outputRoot(),
                paths.outputDirectory(),
                paths.outputDirectory().resolve("manifest.json"),
                MAX_OUTPUT_BYTES,
                OUTPUT_FILES,
                "output/evidence/manifest.json",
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
            BimLwRestrictedContainerStage.IFC_EVIDENCE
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
