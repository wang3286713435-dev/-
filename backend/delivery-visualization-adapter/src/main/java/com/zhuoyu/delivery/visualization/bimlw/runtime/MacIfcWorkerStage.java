package com.zhuoyu.delivery.visualization.bimlw.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2IfcWorkerRuntimePort.Command;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2LocalAttemptLaunchFence;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import static com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2IfcWorkerRuntimeException.Disposition.*;
import static com.zhuoyu.delivery.visualization.bimlw.runtime.MacIfcWorkerRuntime.fail;

/** Keeps the original launch fence held until the measured helper has removed its exact container. */
final class MacIfcWorkerStage {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final MacIfcWorkerRuntime.Site site;
    private final Command command;
    private final String marker;
    private final BimLwV2LocalAttemptLaunchFence fence;
    private final MacIfcTerminalEvidence.Attempt journal;

    MacIfcWorkerStage(MacIfcWorkerRuntime.Site site, Command command, String marker, long uid, MacIfcTerminalEvidence.Attempt journal) {
        this.journal = journal;
        this.site = site;
        this.command = command;
        this.marker = marker;
        this.fence = new BimLwV2LocalAttemptLaunchFence(uid, Duration.ofSeconds(2));
    }

    void run(String stage, Path source, String sha, long size, Path evidence, Path output) throws IOException {
        command.ownershipProbe().assertOwned();
        var params = new LinkedHashMap<String,Object>();
        params.put("stage", stage);
        params.put("attemptRoot", site.attemptRoot().toString());
        params.put("source", source.toString());
        params.put("sourceSha256", sha);
        params.put("sourceSize", size);
        params.put("output", output.toString());
        if (evidence != null) params.put("evidence", evidence.toString());
        params.put("modelId", "model-" + command.modelIdentity().modelId() + "-revision-" + command.modelIdentity().revisionId());
        params.put("memoryMiB", site.budget().memoryMiB());
        params.put("cpuCount", site.budget().cpuCount());
        params.put("timeoutSeconds", site.budget().stageTimeout().toSeconds());
        params.put("scopeHash", command.executionScope().executionHash().substring("sha256:".length()));
        params.put("markerHash", marker);
        params.put("daemonId", site.daemonId());
        params.put("socketIdentity", site.socketIdentity());
        byte[] plan = JSON.writeValueAsBytes(params);
        var builder = new ProcessBuilder(site.node().toString(), site.stageScript().toString(),
            site.docker().toString(), site.socket().toString());
        builder.environment().clear();
        builder.environment().put("LANG", "C");
        builder.environment().put("PATH", "/usr/bin:/bin");
        builder.directory(site.attemptRoot().toFile());
        try (var lease = fence.acquireForLaunch(site.attemptRoot(), marker)) {
            validateRunner();
            command.ownershipProbe().assertOwned();
            lease.markLaunching();
            Process child;
            try {
                child = builder.start();
            } catch (IOException didNotLaunch) {
                lease.markQuiescent();
                throw didNotLaunch;
            }
            try {
                try (OutputStream pipe = child.getOutputStream()) {
                    // No Docker action is permitted until this claimed parent submits the plan.
                    if (journal != null) journal.started(stage, child.toHandle());
                    command.ownershipProbe().assertOwned();
                    pipe.write(plan);
                    pipe.write('\n');
                    pipe.flush();
                    long deadline = System.nanoTime() + site.budget().stageTimeout().plusSeconds(6).toNanos();
                    while (!child.waitFor(500, TimeUnit.MILLISECONDS)) {
                        command.ownershipProbe().assertOwned();
                        if (System.nanoTime() > deadline) throw fail("BIM_LW_MAC_STAGE_TIMEOUT", RETRYABLE);
                        try {
                            pipe.write('1');
                            pipe.write('\n');
                            pipe.flush();
                        } catch (IOException closed) {
                            // The helper may close its read side between waitFor and the next heartbeat.
                            if (!child.waitFor(1, TimeUnit.SECONDS)) throw closed;
                        }
                    }
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw fail("BIM_LW_MAC_STAGE_INTERRUPTED", RETRYABLE);
            } finally {
                try { child.getOutputStream().close(); } catch (IOException ignored) { }
                // EOF revokes the helper. It has a bounded window to account for CREATE and remove by exact CID.
                // On uncertain provenance an uncleared LAUNCHING fence blocks further stages.
                boolean interrupted = Thread.interrupted();
                try {
                    if (!child.waitFor(24, TimeUnit.SECONDS)) {
                        child.destroy();
                        throw fail("BIM_LW_MAC_CLEANUP_UNCONFIRMED", RETRYABLE);
                    }
                    try (var stdout = child.getInputStream()) {
                        if (!java.util.Arrays.equals(stdout.readNBytes(7), "CLEAN\n".getBytes(StandardCharsets.US_ASCII))) {
                            throw fail("BIM_LW_MAC_CLEANUP_UNCONFIRMED", RETRYABLE);
                        }
                    }
                    if (journal != null) journal.closed(stage, site.attemptRoot(), child.exitValue());
                    lease.markQuiescent();
                } catch (InterruptedException anotherInterrupt) {
                    interrupted = true;
                    throw fail("BIM_LW_MAC_CLEANUP_UNCONFIRMED", RETRYABLE);
                } finally {
                    if (interrupted) Thread.currentThread().interrupt();
                }
            }
            command.ownershipProbe().assertOwned();
            if (child.exitValue() != 0) {
                String reason;
                try (var errors = child.getErrorStream()) {
                    reason = new String(errors.readNBytes(80), StandardCharsets.US_ASCII).trim();
                }
                if (!reason.matches("MAC_IFC_[A-Z0-9_]{1,60}")) reason = "MAC_IFC_STAGE_FAILED";
                var disposition = switch (child.exitValue()) {
                    case 66 -> FINAL;
                    case 77 -> OWNERSHIP_LOST;
                    default -> RETRYABLE;
                };
                throw fail("BIM_LW_" + reason, disposition);
            }
        }
    }

    private void validateRunner() throws IOException {
        Path runner = site.stageScript();
        Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(runner, LinkOption.NOFOLLOW_LINKS);
        if (!runner.equals(runner.toRealPath()) || !Files.isRegularFile(runner, LinkOption.NOFOLLOW_LINKS)
            || Files.size(runner) > 256L * 1024 || permissions.contains(PosixFilePermission.GROUP_WRITE)
            || permissions.contains(PosixFilePermission.OTHERS_WRITE) || !site.node().equals(site.node().toRealPath())
            || !Files.isExecutable(site.node()) || !site.docker().equals(site.docker().toRealPath()) || !Files.isExecutable(site.docker())) {
            throw fail("BIM_LW_MAC_RUNNER_IDENTITY_CHANGED", RETRYABLE);
        }
        try {
            var digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(runner)));
            if (!digest.equals(site.runnerSha256())) throw fail("BIM_LW_MAC_RUNNER_IDENTITY_CHANGED", RETRYABLE);
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
