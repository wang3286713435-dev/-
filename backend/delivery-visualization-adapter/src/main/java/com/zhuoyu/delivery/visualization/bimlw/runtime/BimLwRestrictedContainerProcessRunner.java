package com.zhuoyu.delivery.visualization.bimlw.runtime;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2LocalAttemptLaunchFence;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.FileVisitResult;
import java.nio.file.NoSuchFileException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;

/** Runs only a prebuilt fixed-stage argv command with bounded IO and cleanup. */
public final class BimLwRestrictedContainerProcessRunner {

    static final int MAX_STDOUT_BYTES = 16 * 1024;
    static final long MAX_COMBINED_LOG_BYTES = 1024L * 1024;
    static final Duration MAX_WALL_CLOCK = Duration.ofHours(12);
    private static final int MAX_CONTROL_STDOUT_BYTES = 32 * 1024;
    private static final Pattern CONTAINER_ID = Pattern.compile(
        "^[a-f0-9]{64}$"
    );
    private static final long MAX_OWNERSHIP_POLL_NANOS =
        Duration.ofSeconds(1).toNanos();
    private static final long MIN_OWNERSHIP_POLL_NANOS =
        Duration.ofMillis(25).toNanos();

    private final ProcessFactory processFactory;
    private final ShutdownHookRegistry shutdownHookRegistry;
    private final Map<String, String> hostEnvironment;
    private final BimLwV2LocalAttemptLaunchFence launchFence;
    private final Duration timeout;

    public BimLwRestrictedContainerProcessRunner(
        BimFragmentsProbeHostRuntimeIdentity hostIdentity,
        Duration timeout
    ) {
        this(
            new JvmProcessFactory(),
            hostIdentity,
            timeout,
            new JvmShutdownHookRegistry()
        );
    }

    BimLwRestrictedContainerProcessRunner(
        ProcessFactory processFactory,
        BimFragmentsProbeHostRuntimeIdentity hostIdentity,
        Duration timeout
    ) {
        this(
            processFactory,
            hostIdentity,
            timeout,
            new JvmShutdownHookRegistry()
        );
    }

    BimLwRestrictedContainerProcessRunner(
        ProcessFactory processFactory,
        BimFragmentsProbeHostRuntimeIdentity hostIdentity,
        Duration timeout,
        ShutdownHookRegistry shutdownHookRegistry
    ) {
        this.processFactory = Objects.requireNonNull(
            processFactory,
            "processFactory"
        );
        this.shutdownHookRegistry = Objects.requireNonNull(
            shutdownHookRegistry,
            "shutdownHookRegistry"
        );
        BimFragmentsProbeHostRuntimeIdentity identity = Objects.requireNonNull(
            hostIdentity,
            "hostIdentity"
        );
        this.hostEnvironment = identity.environment();
        if (
            timeout == null
                || timeout.isZero()
                || timeout.isNegative()
                || timeout.compareTo(MAX_WALL_CLOCK) > 0
        ) {
            throw new BimLwRestrictedContainerRuntimeException(
                "BIM_LW_CONTAINER_RUNTIME_INVALID"
            );
        }
        this.timeout = timeout;
        this.launchFence = new BimLwV2LocalAttemptLaunchFence(
            identity.effectiveUserId(),
            Duration.ofSeconds(5)
        );
    }

    public BimLwRestrictedContainerProcessOutput run(
        BimLwRestrictedContainerCommand command,
        BimLwRestrictedContainerOwnershipProbe ownershipProbe
    ) {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(ownershipProbe, "ownershipProbe");
        if (!command.hasAuthenticLaunchArguments()) {
            throw failure(command, "COMMAND_INVALID");
        }
        if (!stillOwned(ownershipProbe)) {
            throw failure(command, "LEASE_LOST");
        }
        long startedAt = System.nanoTime();
        long totalNanos = timeout.toNanos();
        long cleanupBudget = Math.max(
            1L,
            Math.min(Duration.ofSeconds(5).toNanos(), totalNanos / 4L)
        );
        long runDeadline = startedAt + Math.max(0L, totalNanos - cleanupBudget);
        long totalDeadline = startedAt + totalNanos;
        long ownershipPollNanos = ownershipPollNanos(
            Math.max(1L, runDeadline - startedAt)
        );
        long nextOwnershipPoll = saturatedAdd(
            startedAt,
            ownershipPollNanos
        );
        ManagedProcess process = null;
        ContainerCleanupCoordinator cleanupCoordinator =
            new ContainerCleanupCoordinator(command);
        Thread shutdownHook = Thread.ofPlatform()
            .name("bim-lw-container-cleanup-" + command.lifecycle().role())
            .unstarted(() -> cleanupAfterShutdownSignal(cleanupCoordinator));
        ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        boolean shutdownHookRegistered = false;
        AtomicLong logBytes = new AtomicLong();
        ByteArrayOutputStream stdoutBytes = new ByteArrayOutputStream();
        CompletableFuture<Void> stdout = null;
        CompletableFuture<Void> stderr = null;
        AttestedContainer attested = null;
        BimLwRestrictedContainerProcessOutput output = null;
        BimLwRestrictedContainerRuntimeException primaryFailure = null;
        BimLwRestrictedContainerRuntimeException lifecycleFailure = null;
        boolean recoveryEvidencePersisted = false;
        BimLwV2LocalAttemptLaunchFence.Lease launchLease = null;
        try {
            try {
                launchLease = launchFence.acquireForLaunch(
                    command.cidFile().getParent(),
                    command.lifecycle().cleanupMarkerHash()
                );
            } catch (IOException fenceFailure) {
                throw failure(command, "CONTAINER_LAUNCH_FENCE_FAILED");
            }
            BimLwRestrictedContainerRecoveryDescriptor.persistBeforeLaunch(
                command.lifecycle()
            );
            recoveryEvidencePersisted = true;
            if (!stillOwned(ownershipProbe)) {
                throw failure(command, "LEASE_LOST");
            }
            BimLwRestrictedContainerRecoveryDescriptor
                .requireExactBeforeLaunch(command.lifecycle());
            try {
                shutdownHookRegistry.add(shutdownHook);
                shutdownHookRegistered = true;
            } catch (RuntimeException unavailable) {
                throw failure(command, "CONTAINER_SIGNAL_GUARD_FAILED");
            }
            try {
                launchLease.revalidateRoot();
                launchLease.markLaunching();
            } catch (IOException fenceFailure) {
                throw failure(command, "CONTAINER_LAUNCH_FENCE_FAILED");
            }
            if (!stillOwned(ownershipProbe)) {
                throw failure(command, "LEASE_LOST");
            }
            BimLwRestrictedContainerRecoveryDescriptor
                .requireExactBeforeLaunch(command.lifecycle());
            try {
                process = cleanupCoordinator.start(
                    processFactory,
                    new ProcessLaunchRequest(
                        command.arguments(),
                        hostEnvironment,
                        false
                    )
                );
            } catch (Exception ignored) {
                if (
                    ignored instanceof BimLwRestrictedContainerRuntimeException
                        known
                ) throw known;
                throw failure(command, "PROCESS_FAILED");
            }
            process.closeStdin();
            ManagedProcess started = process;
            stdout = CompletableFuture.runAsync(
                () -> drainStdout(started.stdout(), stdoutBytes, logBytes),
                executor
            );
            stderr = CompletableFuture.runAsync(
                () -> drainStderr(started.stderr(), logBytes),
                executor
            );
            try {
                attested = attestSpawnedContainer(
                    command,
                    process,
                    runDeadline,
                    executor
                );
            } catch (
                BimLwRestrictedContainerRuntimeException attestationFailure
            ) {
                preserveCompletedConversionFailure(
                    command,
                    process,
                    stdout,
                    stderr,
                    stdoutBytes,
                    runDeadline,
                    attestationFailure
                );
                throw attestationFailure;
            }
            cleanupCoordinator.attested(attested);
            try {
                launchLease.markVisible();
            } catch (IOException fenceFailure) {
                throw failure(command, "CONTAINER_LAUNCH_FENCE_FAILED");
            }
            while (!process.exitCode().isDone()) {
                long now = System.nanoTime();
                if (now >= nextOwnershipPoll) {
                    if (!stillOwned(ownershipProbe)) {
                        throw failure(command, "LEASE_LOST");
                    }
                    nextOwnershipPoll = saturatedAdd(
                        now,
                        ownershipPollNanos
                    );
                }
                verifyLiveOutput(command);
                if (failed(stdout) || failed(stderr)) {
                    awaitLog(
                        failed(stdout) ? stdout : stderr,
                        runDeadline,
                        command
                    );
                }
                long remaining = remainingNanos(runDeadline);
                if (remaining <= 0L) {
                    throw failure(command, "TIMEOUT");
                }
                LockSupport.parkNanos(
                    Math.min(Duration.ofMillis(5).toNanos(), remaining)
                );
                if (Thread.interrupted()) {
                    Thread.currentThread().interrupt();
                    throw failure(command, "INTERRUPTED");
                }
            }
            if (!stillOwned(ownershipProbe)) {
                throw failure(command, "LEASE_LOST");
            }
            int exitCode = completedExitCode(process.exitCode(), command);
            awaitLog(stdout, runDeadline, command);
            awaitLog(stderr, runDeadline, command);
            if (exitCode != 0) {
                throw BimLwRestrictedContainerResultVerifier.classifyFailure(
                    command,
                    exitCode,
                    stdoutBytes.toByteArray()
                );
            }
            verifyOutput(command);
            BimLwRestrictedContainerResultVerifier.verify(
                command,
                stdoutBytes.toByteArray()
            );
            output = new BimLwRestrictedContainerProcessOutput(
                command.stage(),
                stdoutBytes.toByteArray(),
                command.containerName(),
                command.workerIdentity()
            );
        } catch (BimLwRestrictedContainerRuntimeException known) {
            primaryFailure = known;
        } catch (Exception ignored) {
            primaryFailure = failure(command, "PROCESS_FAILED");
        } finally {
            boolean interrupted = Thread.interrupted();
            safeClose(process);
            cancel(stdout);
            cancel(stderr);
            if (output == null) {
                safeKill(process);
            }
            if (
                recoveryEvidencePersisted
                    && cleanupCoordinator.cleanupAuthorized()
            ) {
                try {
                    cleanupCoordinator.cleanup(
                        totalDeadline,
                        executor,
                        output == null
                    );
                } catch (BimLwRestrictedContainerRuntimeException cleanup) {
                    lifecycleFailure = cleanup;
                }
            }
            if (
                recoveryEvidencePersisted
                    && !cleanupCoordinator.cleanupAuthorized()
                    && launchLease != null
            ) {
                try {
                    BimLwRestrictedContainerRecoveryDescriptor
                        .completeAfterAbsence(command.lifecycle());
                    launchLease.markQuiescent();
                } catch (Exception cleanup) {
                    lifecycleFailure = failure(
                        command,
                        "CONTAINER_CLEANUP_FAILED"
                    );
                }
            } else if (
                launchLease != null
                    && cleanupCoordinator.completed()
            ) {
                try {
                    launchLease.markQuiescent();
                } catch (IOException fenceFailure) {
                    lifecycleFailure = failure(
                        command,
                        "CONTAINER_LAUNCH_FENCE_FAILED"
                    );
                }
            }
            if (shutdownHookRegistered) {
                removeShutdownHook(shutdownHookRegistry, shutdownHook);
            }
            executor.shutdownNow();
            awaitExecutor(executor, totalDeadline);
            if (launchLease != null) {
                try {
                    launchLease.close();
                } catch (IOException fenceFailure) {
                    lifecycleFailure = failure(
                        command,
                        "CONTAINER_LAUNCH_FENCE_FAILED"
                    );
                }
            }
            if (interrupted) Thread.currentThread().interrupt();
        }
        if (lifecycleFailure != null) throw lifecycleFailure;
        if (primaryFailure != null) throw primaryFailure;
        if (output == null) throw failure(command, "PROCESS_FAILED");
        return output;
    }

    private static boolean stillOwned(
        BimLwRestrictedContainerOwnershipProbe probe
    ) {
        try {
            return probe.stillOwned();
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private static void drainStdout(
        InputStream input,
        ByteArrayOutputStream output,
        AtomicLong combinedBytes
    ) {
        drain(input, output, combinedBytes, MAX_STDOUT_BYTES);
    }

    private static void drainStderr(
        InputStream input,
        AtomicLong combinedBytes
    ) {
        drain(input, null, combinedBytes, Integer.MAX_VALUE);
    }

    private static void drain(
        InputStream input,
        ByteArrayOutputStream output,
        AtomicLong combinedBytes,
        int captureLimit
    ) {
        try (input) {
            byte[] buffer = new byte[4096];
            int captured = 0;
            int read;
            while ((read = input.read(buffer)) != -1) {
                if (
                    combinedBytes.addAndGet(read) > MAX_COMBINED_LOG_BYTES
                ) {
                    throw new LogLimitExceeded();
                }
                if (output != null) {
                    captured += read;
                    if (captured > captureLimit) {
                        throw new StdoutLimitExceeded();
                    }
                    output.write(buffer, 0, read);
                }
            }
        } catch (LogLimitExceeded | StdoutLimitExceeded known) {
            throw known;
        } catch (IOException ignored) {
            throw new ProcessStreamFailed();
        }
    }

    private static boolean failed(CompletableFuture<Void> future) {
        return future.isCompletedExceptionally();
    }

    private static int completedExitCode(
        CompletableFuture<Integer> exit,
        BimLwRestrictedContainerCommand command
    ) {
        try {
            return exit.get();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw failure(command, "INTERRUPTED");
        } catch (ExecutionException ignored) {
            throw failure(command, "PROCESS_FAILED");
        }
    }

    private static void awaitLog(
        CompletableFuture<Void> log,
        long deadline,
        BimLwRestrictedContainerCommand command
    ) {
        try {
            if (log.isDone()) {
                log.get();
                return;
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0L) throw failure(command, "TIMEOUT");
            log.get(remaining, TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw failure(command, "INTERRUPTED");
        } catch (TimeoutException ignored) {
            throw failure(command, "TIMEOUT");
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof StdoutLimitExceeded) {
                throw failure(command, "STDOUT_LIMIT_EXCEEDED");
            }
            if (failed.getCause() instanceof LogLimitExceeded) {
                throw failure(command, "LOG_LIMIT_EXCEEDED");
            }
            throw failure(command, "PROCESS_FAILED");
        }
    }

    private AttestedContainer attestSpawnedContainer(
        BimLwRestrictedContainerCommand command,
        ManagedProcess conversion,
        long runDeadline,
        ExecutorService executor
    ) {
        long now = System.nanoTime();
        long available = Math.max(1L, runDeadline - now);
        long identityBudget = Math.min(
            Duration.ofSeconds(5).toNanos(),
            Math.max(Duration.ofMillis(100).toNanos(), available / 2L)
        );
        long identityDeadline = Math.min(
            runDeadline,
            saturatedAdd(now, identityBudget)
        );
        do {
            Optional<String> cid = readCidFile(command);
            if (cid.isPresent()) {
                Optional<AttestedContainer> byId = inspectIfPresent(
                    command,
                    cid.orElseThrow(),
                    identityDeadline,
                    executor
                );
                if (byId.isPresent()) return byId.orElseThrow();
            } else {
                Optional<AttestedContainer> byName = inspectIfPresent(
                    command,
                    command.containerName(),
                    identityDeadline,
                    executor
                );
                if (byName.isPresent()) return byName.orElseThrow();
            }
            if (conversion.exitCode().isDone()) break;
            long remaining = remainingNanos(identityDeadline);
            if (remaining <= 0L) break;
            LockSupport.parkNanos(
                Math.min(Duration.ofMillis(25).toNanos(), remaining)
            );
            if (Thread.interrupted()) {
                Thread.currentThread().interrupt();
                throw failure(command, "INTERRUPTED");
            }
        } while (remainingNanos(identityDeadline) > 0L);
        throw failure(command, "CONTAINER_IDENTITY_UNVERIFIED");
    }

    private void preserveCompletedConversionFailure(
        BimLwRestrictedContainerCommand command,
        ManagedProcess conversion,
        CompletableFuture<Void> stdout,
        CompletableFuture<Void> stderr,
        ByteArrayOutputStream stdoutBytes,
        long deadline,
        BimLwRestrictedContainerRuntimeException attestationFailure
    ) {
        if (
            !command.stage().errorCode("CONTAINER_CONTROL_FAILED").equals(
                attestationFailure.getMessage()
            )
                || !conversion.exitCode().isDone()
        ) return;
        int exitCode = completedExitCode(conversion.exitCode(), command);
        if (exitCode == 0) return;
        awaitLog(stdout, deadline, command);
        awaitLog(stderr, deadline, command);
        throw BimLwRestrictedContainerResultVerifier.classifyFailure(
            command,
            exitCode,
            stdoutBytes.toByteArray()
        );
    }

    private CleanupRecovery recoverContainerForCleanup(
        BimLwRestrictedContainerCommand command,
        long deadline,
        ExecutorService executor
    ) {
        String cidValue = null;
        boolean cidInspectProvedMissing = false;
        boolean cidIdentityWasUnsafe = false;
        try {
            Optional<String> cid = readCidFile(command);
            if (cid.isPresent()) {
                cidValue = cid.orElseThrow();
                try {
                    Optional<AttestedContainer> byId = inspectIfPresent(
                        command,
                        cidValue,
                        deadline,
                        executor
                    );
                    if (byId.isPresent()) {
                        return CleanupRecovery.found(byId.orElseThrow());
                    }
                    cidInspectProvedMissing = true;
                } catch (BimLwRestrictedContainerRuntimeException unsafeId) {
                    // A foreign cidfile target is never removed. The exact
                    // deterministic name gets one independent recovery check.
                    cidIdentityWasUnsafe = true;
                }
            }
            Optional<AttestedContainer> byName = inspectIfPresent(
                command,
                command.containerName(),
                deadline,
                executor
            );
            if (byName.isPresent()) {
                return CleanupRecovery.found(byName.orElseThrow());
            }
            if (cidValue != null) {
                if (cidIdentityWasUnsafe || !cidInspectProvedMissing) {
                    throw failure(command, "CONTAINER_IDENTITY_UNVERIFIED");
                }
                proveIdAbsent(command, cidValue, deadline, executor);
                proveNameAbsent(command, deadline, executor);
                return CleanupRecovery.absentAfterStaleCidProof();
            }
            if (cidIdentityWasUnsafe) {
                throw failure(command, "CONTAINER_IDENTITY_UNVERIFIED");
            }
            return CleanupRecovery.notFound();
        } catch (BimLwRestrictedContainerRuntimeException known) {
            throw known;
        } catch (Exception ignored) {
            if (Thread.currentThread().isInterrupted()) {
                throw failure(command, "INTERRUPTED");
            }
            throw failure(command, "CONTAINER_IDENTITY_UNVERIFIED");
        }
    }

    private Optional<AttestedContainer> inspectIfPresent(
        BimLwRestrictedContainerCommand command,
        String exactIdOrName,
        long deadline,
        ExecutorService executor
    ) {
        ControlResult result = runControl(
            command,
            command.lifecycle().inspectArguments(exactIdOrName),
            deadline,
            executor
        );
        if (result.exitCode() != 0) return Optional.empty();
        return Optional.of(parseAndVerifyAttestation(
            command,
            exactIdOrName,
            result.stdout()
        ));
    }

    private static AttestedContainer parseAndVerifyAttestation(
        BimLwRestrictedContainerCommand command,
        String requestedIdOrName,
        byte[] stdout
    ) {
        String value = new String(stdout, StandardCharsets.UTF_8).strip();
        if (value.isEmpty() || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) {
            throw failure(command, "CONTAINER_IDENTITY_UNVERIFIED");
        }
        String[] fields = value.split("\\t", -1);
        if (fields.length != 10) {
            throw failure(command, "CONTAINER_IDENTITY_UNVERIFIED");
        }
        String id = fields[0];
        String name = fields[1].startsWith("/")
            ? fields[1].substring(1)
            : fields[1];
        BimLwRestrictedContainerLifecycle lifecycle = command.lifecycle();
        boolean exactRequestedTarget = CONTAINER_ID
            .matcher(requestedIdOrName)
            .matches()
            ? id.equals(requestedIdOrName)
            : name.equals(requestedIdOrName);
        if (
            !exactRequestedTarget
                || !CONTAINER_ID.matcher(id).matches()
                || !name.equals(lifecycle.containerName())
                || !fields[2].equals(lifecycle.expectedImageReference())
                || !fields[3].equals(lifecycle.executionHash())
                || !fields[4].equals(lifecycle.launchNonce())
                || !fields[5].equals(lifecycle.role())
                || !fields[6].equals(lifecycle.purpose())
                || !fields[7].equals(lifecycle.sourceBindingDigest())
                || !fields[8].equals(lifecycle.cleanupMarkerHash())
                || !fields[9].equals(lifecycle.expectedImageDigest())
        ) {
            throw failure(command, "CONTAINER_IDENTITY_UNVERIFIED");
        }
        return new AttestedContainer(id);
    }

    private void removeAndProveAbsent(
        BimLwRestrictedContainerCommand command,
        AttestedContainer attested,
        long deadline,
        ExecutorService executor
    ) {
        Optional<AttestedContainer> revalidated;
        try {
            revalidated = inspectIfPresent(
                command,
                attested.id(),
                deadline,
                executor
            );
        } catch (BimLwRestrictedContainerRuntimeException changed) {
            throw failure(command, "CONTAINER_IDENTITY_CHANGED");
        }
        if (revalidated.isEmpty()) {
            proveIdAbsent(command, attested.id(), deadline, executor);
            proveNameAbsent(command, deadline, executor);
            return;
        }
        if (!revalidated.orElseThrow().equals(attested)) {
            throw failure(command, "CONTAINER_IDENTITY_CHANGED");
        }
        ControlResult removed = runControl(
            command,
            command.lifecycle().removalArguments(attested.id()),
            deadline,
            executor
        );
        if (removed.exitCode() != 0) {
            throw failure(command, "CONTAINER_CLEANUP_FAILED");
        }
        proveIdAbsent(command, attested.id(), deadline, executor);
        proveNameAbsent(command, deadline, executor);
    }

    private void proveIdAbsent(
        BimLwRestrictedContainerCommand command,
        String exactId,
        long deadline,
        ExecutorService executor
    ) {
        ControlResult result = runControl(
            command,
            command.lifecycle().idAbsenceArguments(exactId),
            deadline,
            executor
        );
        if (
            result.exitCode() != 0
                || containsExactContainerId(result.stdout(), exactId)
        ) {
            throw failure(command, "CONTAINER_ABSENCE_UNPROVEN");
        }
    }

    private void proveNameAbsent(
        BimLwRestrictedContainerCommand command,
        long deadline,
        ExecutorService executor
    ) {
        ControlResult result = runControl(
            command,
            command.lifecycle().nameAbsenceArguments(),
            deadline,
            executor
        );
        if (
            result.exitCode() != 0
                || containsExactContainerName(
                    result.stdout(),
                    command.containerName()
                )
        ) {
            throw failure(command, "CONTAINER_ABSENCE_UNPROVEN");
        }
    }

    private void proveMarkerAbsent(
        BimLwRestrictedContainerCommand command,
        long deadline,
        ExecutorService executor
    ) {
        ControlResult result = runControl(
            command,
            command.lifecycle().markerAbsenceArguments(),
            deadline,
            executor
        );
        if (result.exitCode() != 0 || !controlLines(result.stdout()).isEmpty()) {
            throw failure(command, "CONTAINER_ABSENCE_UNPROVEN");
        }
    }

    private static boolean containsExactContainerId(
        byte[] stdout,
        String expectedId
    ) {
        for (String line : controlLines(stdout)) {
            String[] fields = line.split("\\t", -1);
            if (fields.length != 2) return true;
            if (fields[0].equals(expectedId)) return true;
        }
        return false;
    }

    private static boolean containsExactContainerName(
        byte[] stdout,
        String expectedName
    ) {
        for (String line : controlLines(stdout)) {
            String[] fields = line.split("\\t", -1);
            if (fields.length != 2) return true;
            for (String name : fields[1].split(",", -1)) {
                String normalized = name.startsWith("/")
                    ? name.substring(1)
                    : name;
                if (normalized.equals(expectedName)) return true;
            }
        }
        return false;
    }

    private static List<String> controlLines(byte[] stdout) {
        String value = new String(stdout, StandardCharsets.UTF_8).strip();
        if (value.isEmpty()) return List.of();
        return value.lines().toList();
    }

    private ControlResult runControl(
        BimLwRestrictedContainerCommand command,
        List<String> arguments,
        long deadline,
        ExecutorService executor
    ) {
        ManagedProcess control = null;
        CompletableFuture<Void> stdout = null;
        CompletableFuture<Void> stderr = null;
        ByteArrayOutputStream stdoutBytes = new ByteArrayOutputStream();
        AtomicLong combinedBytes = new AtomicLong();
        try {
            if (remainingNanos(deadline) <= 0L) {
                throw failure(command, "CONTAINER_CONTROL_FAILED");
            }
            control = processFactory.start(
                new ProcessLaunchRequest(arguments, hostEnvironment, false)
            );
            control.closeStdin();
            ManagedProcess started = control;
            stdout = CompletableFuture.runAsync(
                () -> drain(
                    started.stdout(),
                    stdoutBytes,
                    combinedBytes,
                    MAX_CONTROL_STDOUT_BYTES
                ),
                executor
            );
            stderr = CompletableFuture.runAsync(
                () -> drain(
                    started.stderr(),
                    null,
                    combinedBytes,
                    Integer.MAX_VALUE
                ),
                executor
            );
            int exitCode = awaitControlExit(
                started.exitCode(),
                deadline,
                command
            );
            awaitControlLog(stdout, deadline, command);
            awaitControlLog(stderr, deadline, command);
            return new ControlResult(exitCode, stdoutBytes.toByteArray());
        } catch (BimLwRestrictedContainerRuntimeException known) {
            throw known;
        } catch (Exception ignored) {
            throw failure(command, "CONTAINER_CONTROL_FAILED");
        } finally {
            cancel(stdout);
            cancel(stderr);
            safeClose(control);
            if (control != null && !control.exitCode().isDone()) {
                safeKill(control);
            }
        }
    }

    private static int awaitControlExit(
        CompletableFuture<Integer> exit,
        long deadline,
        BimLwRestrictedContainerCommand command
    ) {
        try {
            long remaining = remainingNanos(deadline);
            if (remaining <= 0L) {
                throw failure(command, "CONTAINER_CONTROL_FAILED");
            }
            return exit.get(remaining, TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw failure(command, "CONTAINER_CONTROL_FAILED");
        } catch (Exception ignored) {
            throw failure(command, "CONTAINER_CONTROL_FAILED");
        }
    }

    private static void awaitControlLog(
        CompletableFuture<Void> log,
        long deadline,
        BimLwRestrictedContainerCommand command
    ) {
        try {
            long remaining = remainingNanos(deadline);
            if (remaining <= 0L) {
                throw failure(command, "CONTAINER_CONTROL_FAILED");
            }
            log.get(remaining, TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw failure(command, "CONTAINER_CONTROL_FAILED");
        } catch (Exception ignored) {
            throw failure(command, "CONTAINER_CONTROL_FAILED");
        }
    }

    private static Optional<String> readCidFile(
        BimLwRestrictedContainerCommand command
    ) {
        Path cidFile = command.cidFile();
        try {
            if (!Files.exists(cidFile, LinkOption.NOFOLLOW_LINKS)) {
                return Optional.empty();
            }
            BasicFileAttributes before = Files.readAttributes(
                cidFile,
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            if (
                !before.isRegularFile()
                    || before.isSymbolicLink()
                    || before.size() <= 0L
                    || before.size() > 128L
            ) {
                throw failure(command, "CONTAINER_IDENTITY_UNVERIFIED");
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (var channel = Files.newByteChannel(
                cidFile,
                Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)
            )) {
                java.nio.ByteBuffer buffer = java.nio.ByteBuffer.allocate(128);
                while (channel.read(buffer) > 0) {
                    buffer.flip();
                    bytes.write(buffer.array(), 0, buffer.remaining());
                    buffer.clear();
                }
            }
            BasicFileAttributes after = Files.readAttributes(
                cidFile,
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            if (
                after.isSymbolicLink()
                    || !after.isRegularFile()
                    || !Objects.equals(before.fileKey(), after.fileKey())
                    || before.size() != after.size()
            ) {
                throw failure(command, "CONTAINER_IDENTITY_UNVERIFIED");
            }
            String id = bytes.toString(StandardCharsets.UTF_8).strip();
            if (!CONTAINER_ID.matcher(id).matches()) {
                throw failure(command, "CONTAINER_IDENTITY_UNVERIFIED");
            }
            return Optional.of(id);
        } catch (BimLwRestrictedContainerRuntimeException known) {
            throw known;
        } catch (Exception ignored) {
            if (Thread.currentThread().isInterrupted()) {
                throw failure(command, "INTERRUPTED");
            }
            throw failure(command, "CONTAINER_IDENTITY_UNVERIFIED");
        }
    }

    private static void deleteCidFile(
        BimLwRestrictedContainerCommand command
    ) {
        Path cidFile = command.cidFile();
        try {
            if (!Files.exists(cidFile, LinkOption.NOFOLLOW_LINKS)) return;
            BasicFileAttributes attributes = Files.readAttributes(
                cidFile,
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            if (!attributes.isRegularFile() || attributes.isSymbolicLink()) {
                throw failure(command, "CONTAINER_CLEANUP_FAILED");
            }
            Files.delete(cidFile);
            if (Files.exists(cidFile, LinkOption.NOFOLLOW_LINKS)) {
                throw failure(command, "CONTAINER_CLEANUP_FAILED");
            }
        } catch (BimLwRestrictedContainerRuntimeException known) {
            throw known;
        } catch (Exception ignored) {
            throw failure(command, "CONTAINER_CLEANUP_FAILED");
        }
    }

    private void cleanupAfterShutdownSignal(
        ContainerCleanupCoordinator coordinator
    ) {
        if (!coordinator.beginShutdownCleanup()) return;
        safeKill(coordinator.process());
        ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        long deadline = saturatedAdd(
            System.nanoTime(),
            Duration.ofSeconds(10).toNanos()
        );
        try {
            coordinator.cleanup(deadline, executor, true);
        } catch (RuntimeException ignored) {
            // The launcher performs the outer fail-closed absence gate. The
            // shutdown hook must not print paths, labels, or daemon output.
        } finally {
            executor.shutdownNow();
            awaitExecutor(executor, deadline);
        }
    }

    private static void removeShutdownHook(
        ShutdownHookRegistry registry,
        Thread hook
    ) {
        try {
            registry.remove(hook);
        } catch (RuntimeException unavailable) {
            // During shutdown the registered hook owns the same idempotent
            // coordinator. Otherwise leaving a completed hook registered must
            // not replace the stable conversion or cleanup result.
        }
    }

    private static void verifyOutput(BimLwRestrictedContainerCommand command) {
        try {
            BasicFileAttributes root = Files.readAttributes(
                command.outputRoot(),
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            BasicFileAttributes directory = Files.readAttributes(
                command.outputDirectory(),
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            if (
                !root.isDirectory()
                    || root.isSymbolicLink()
                    || !directory.isDirectory()
                    || directory.isSymbolicLink()
                    || !command.outputDirectory().getParent().equals(
                        command.outputRoot()
                    )
            ) {
                throw failure(command, "OUTPUT_INVALID");
            }
            Set<String> rootNames = names(command.outputRoot());
            if (
                !rootNames.equals(
                    Set.of(command.outputDirectory().getFileName().toString())
                )
            ) {
                throw failure(command, "OUTPUT_INVALID");
            }
            Set<String> names = new HashSet<>();
            long total = 0L;
            try (DirectoryStream<Path> entries = Files.newDirectoryStream(
                command.outputDirectory()
            )) {
                for (Path entry : entries) {
                    BasicFileAttributes attributes = Files.readAttributes(
                        entry,
                        BasicFileAttributes.class,
                        LinkOption.NOFOLLOW_LINKS
                    );
                    if (
                        !attributes.isRegularFile()
                            || attributes.isSymbolicLink()
                            || attributes.size() <= 0L
                    ) {
                        throw failure(command, "OUTPUT_INVALID");
                    }
                    names.add(entry.getFileName().toString());
                    total = Math.addExact(total, attributes.size());
                    if (total > command.maxOutputBytes()) {
                        throw failure(command, "OUTPUT_LIMIT_EXCEEDED");
                    }
                }
            }
            if (!names.equals(command.expectedOutputFiles())) {
                throw failure(command, "OUTPUT_INVALID");
            }
            BasicFileAttributes manifest = Files.readAttributes(
                command.manifestPath(),
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            if (!manifest.isRegularFile() || manifest.isSymbolicLink()) {
                throw failure(command, "OUTPUT_INVALID");
            }
        } catch (BimLwRestrictedContainerRuntimeException known) {
            throw known;
        } catch (ArithmeticException ignored) {
            throw failure(command, "OUTPUT_LIMIT_EXCEEDED");
        } catch (Exception ignored) {
            throw failure(command, "OUTPUT_INVALID");
        }
    }

    private static void verifyLiveOutput(
        BimLwRestrictedContainerCommand command
    ) {
        try {
            BasicFileAttributes root = Files.readAttributes(
                command.outputRoot(),
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            if (!root.isDirectory() || root.isSymbolicLink()) {
                throw failure(command, "OUTPUT_INVALID");
            }
            LiveOutputBudget budget = new LiveOutputBudget(
                command.maxOutputBytes()
            );
            Files.walkFileTree(
                command.outputRoot(),
                new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult preVisitDirectory(
                        Path directory,
                        BasicFileAttributes attributes
                    ) {
                        if (
                            attributes.isSymbolicLink()
                                || !attributes.isDirectory()
                        ) {
                            throw failure(command, "OUTPUT_INVALID");
                        }
                        if (
                            directory.getParent() != null
                                && directory.getParent().equals(
                                    command.outputRoot()
                                )
                                && !allowedRootEntry(
                                    command,
                                    directory.getFileName().toString()
                                )
                        ) {
                            throw failure(command, "OUTPUT_INVALID");
                        }
                        budget.addEntry(command);
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(
                        Path file,
                        BasicFileAttributes attributes
                    ) {
                        if (
                            attributes.isSymbolicLink()
                                || !attributes.isRegularFile()
                        ) {
                            throw failure(command, "OUTPUT_INVALID");
                        }
                        if (
                            file.getParent().equals(command.outputRoot())
                                && !allowedRootEntry(
                                    command,
                                    file.getFileName().toString()
                                )
                        ) {
                            throw failure(command, "OUTPUT_INVALID");
                        }
                        budget.addFile(attributes.size(), command);
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFileFailed(
                        Path file,
                        IOException failure
                    ) throws IOException {
                        if (failure instanceof NoSuchFileException) {
                            return FileVisitResult.CONTINUE;
                        }
                        throw failure;
                    }

                    @Override
                    public FileVisitResult postVisitDirectory(
                        Path directory,
                        IOException failure
                    ) throws IOException {
                        if (
                            failure == null
                                || failure instanceof NoSuchFileException
                        ) {
                            return FileVisitResult.CONTINUE;
                        }
                        throw failure;
                    }
                }
            );
        } catch (BimLwRestrictedContainerRuntimeException known) {
            throw known;
        } catch (ArithmeticException ignored) {
            throw failure(command, "OUTPUT_LIMIT_EXCEEDED");
        } catch (Exception ignored) {
            throw failure(command, "OUTPUT_INVALID");
        }
    }

    private static boolean allowedRootEntry(
        BimLwRestrictedContainerCommand command,
        String name
    ) {
        String outputName = command.outputDirectory()
            .getFileName()
            .toString();
        if (name.equals(outputName)) return true;
        if (command.stage() == BimLwRestrictedContainerStage.IFC_EVIDENCE) {
            return name.equals("." + outputName + ".lock")
                || name.startsWith("." + outputName + ".");
        }
        return name.equals("." + outputName + ".publish-lock")
            || name.startsWith("." + outputName + ".staging-");
    }

    private static Set<String> names(Path directory) throws IOException {
        Set<String> result = new HashSet<>();
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory)) {
            for (Path entry : entries) {
                result.add(entry.getFileName().toString());
            }
        }
        return result;
    }

    private static void safeDeleteNewOutput(
        BimLwRestrictedContainerCommand command
    ) {
        try {
            BasicFileAttributes root = Files.readAttributes(
                command.outputRoot(),
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            if (!root.isDirectory() || root.isSymbolicLink()) return;
            try (DirectoryStream<Path> entries = Files.newDirectoryStream(
                command.outputRoot()
            )) {
                for (Path entry : entries) {
                    if (
                        allowedRootEntry(
                            command,
                            entry.getFileName().toString()
                        )
                    ) {
                        deleteTreeNoFollow(entry, command.outputRoot());
                    }
                }
            }
        } catch (Exception ignored) {
            // Attempt cleanup cannot replace the stable primary failure.
        }
    }

    private static void deleteTreeNoFollow(Path entry, Path outputRoot)
        throws IOException {
        Path normalizedRoot = outputRoot.toAbsolutePath().normalize();
        Path normalizedEntry = entry.toAbsolutePath().normalize();
        if (
            !normalizedEntry.startsWith(normalizedRoot)
                || normalizedEntry.equals(normalizedRoot)
                || !normalizedEntry.getParent().equals(normalizedRoot)
        ) return;
        Files.walkFileTree(
            normalizedEntry,
            new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(
                    Path file,
                    BasicFileAttributes attributes
                ) throws IOException {
                    Files.deleteIfExists(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(
                    Path directory,
                    IOException failure
                ) throws IOException {
                    if (failure != null) throw failure;
                    Files.deleteIfExists(directory);
                    return FileVisitResult.CONTINUE;
                }
            }
        );
    }

    private static void cancel(CompletableFuture<Void> future) {
        if (future != null) future.cancel(true);
    }

    private static void awaitExecutor(
        ExecutorService executor,
        long totalDeadline
    ) {
        long remaining = remainingNanos(totalDeadline);
        if (remaining <= 0L) return;
        try {
            executor.awaitTermination(remaining, TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static long remainingNanos(long deadline) {
        return Math.max(0L, deadline - System.nanoTime());
    }

    private static long ownershipPollNanos(long runBudgetNanos) {
        return Math.min(
            MAX_OWNERSHIP_POLL_NANOS,
            Math.max(MIN_OWNERSHIP_POLL_NANOS, runBudgetNanos / 4L)
        );
    }

    private static long saturatedAdd(long left, long right) {
        if (right > 0L && left > Long.MAX_VALUE - right) {
            return Long.MAX_VALUE;
        }
        return left + right;
    }

    private static void safeClose(ManagedProcess process) {
        if (process == null) return;
        safeClose(process.stdout());
        safeClose(process.stderr());
    }

    private static void safeClose(InputStream stream) {
        try {
            stream.close();
        } catch (IOException ignored) {
            // The stable primary runtime result survives pipe cleanup errors.
        }
    }

    private static void safeKill(ManagedProcess process) {
        if (process == null) return;
        try {
            process.killTree();
        } catch (RuntimeException ignored) {
            // Stable runtime errors must not be replaced by kill failures.
        }
    }

    private static BimLwRestrictedContainerRuntimeException failure(
        BimLwRestrictedContainerCommand command,
        String suffix
    ) {
        return new BimLwRestrictedContainerRuntimeException(
            command.stage().errorCode(suffix)
        );
    }

    record ProcessLaunchRequest(
        List<String> arguments,
        Map<String, String> environment,
        boolean discardOutput
    ) {
        ProcessLaunchRequest {
            arguments = List.copyOf(arguments);
            environment = Map.copyOf(environment);
        }
    }

    @FunctionalInterface
    interface ProcessFactory {
        ManagedProcess start(ProcessLaunchRequest request) throws Exception;
    }

    interface ManagedProcess {
        InputStream stdout();

        InputStream stderr();

        CompletableFuture<Integer> exitCode();

        void closeStdin() throws IOException;

        void killTree();
    }

    private static final class JvmProcessFactory implements ProcessFactory {
        @Override
        public ManagedProcess start(ProcessLaunchRequest request)
            throws IOException {
            ProcessBuilder builder = new ProcessBuilder(request.arguments());
            builder.environment().clear();
            builder.environment().putAll(request.environment());
            if (request.discardOutput()) {
                builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
                builder.redirectError(ProcessBuilder.Redirect.DISCARD);
            }
            return new JvmManagedProcess(builder.start());
        }
    }

    private static final class JvmManagedProcess implements ManagedProcess {
        private final Process process;
        private final CompletableFuture<Integer> exitCode;

        private JvmManagedProcess(Process process) {
            this.process = process;
            this.exitCode = process.onExit().thenApply(Process::exitValue);
        }

        @Override
        public InputStream stdout() {
            return process.getInputStream();
        }

        @Override
        public InputStream stderr() {
            return process.getErrorStream();
        }

        @Override
        public CompletableFuture<Integer> exitCode() {
            return exitCode;
        }

        @Override
        public void closeStdin() throws IOException {
            process.getOutputStream().close();
        }

        @Override
        public void killTree() {
            closePipes();
            List<ProcessHandle> descendants = new ArrayList<>(
                process.descendants().toList()
            );
            for (int index = descendants.size() - 1; index >= 0; index--) {
                descendants.get(index).destroyForcibly();
            }
            process.destroyForcibly();
        }

        private void closePipes() {
            try {
                process.getOutputStream().close();
            } catch (IOException ignored) {
                // Best-effort cleanup.
            }
            safeClose(process.getInputStream());
            safeClose(process.getErrorStream());
        }
    }

    private static final class StdoutLimitExceeded extends RuntimeException {
    }

    private static final class LogLimitExceeded extends RuntimeException {
    }

    private static final class ProcessStreamFailed extends RuntimeException {
    }

    private final class ContainerCleanupCoordinator {

        private final BimLwRestrictedContainerCommand command;
        private final AtomicReference<ManagedProcess> process =
            new AtomicReference<>();
        private final AtomicReference<AttestedContainer> attested =
            new AtomicReference<>();
        private final ReentrantLock lock = new ReentrantLock();
        private final ReentrantLock launchGate = new ReentrantLock();
        private boolean shutdownSignalled;
        private boolean cleanupAuthorized;
        private boolean completed;

        private ContainerCleanupCoordinator(
            BimLwRestrictedContainerCommand command
        ) {
            this.command = command;
        }

        private ManagedProcess start(
            ProcessFactory factory,
            ProcessLaunchRequest request
        ) throws Exception {
            launchGate.lock();
            try {
                if (shutdownSignalled) {
                    throw failure(command, "CONTAINER_SIGNAL_GUARD_FAILED");
                }
                cleanupAuthorized = true;
                ManagedProcess started = factory.start(request);
                process.set(started);
                return started;
            } finally {
                launchGate.unlock();
            }
        }

        private ManagedProcess process() {
            return process.get();
        }

        private boolean beginShutdownCleanup() {
            launchGate.lock();
            try {
                shutdownSignalled = true;
                return cleanupAuthorized;
            } finally {
                launchGate.unlock();
            }
        }

        private boolean cleanupAuthorized() {
            launchGate.lock();
            try {
                return cleanupAuthorized;
            } finally {
                launchGate.unlock();
            }
        }

        private boolean completed() {
            lock.lock();
            try {
                return completed;
            } finally {
                lock.unlock();
            }
        }

        private void attested(AttestedContainer value) {
            attested.set(value);
        }

        private void cleanup(
            long deadline,
            ExecutorService executor,
            boolean deleteOutput
        ) {
            lock.lock();
            try {
                if (completed) return;
                AttestedContainer target = attested.get();
                boolean absenceProven = false;
                if (target == null) {
                    CleanupRecovery recovery = recoverContainerForCleanup(
                        command,
                        deadline,
                        executor
                    );
                    target = recovery.container();
                    absenceProven = recovery.absenceProven();
                }
                if (target == null) {
                    if (!absenceProven) {
                        proveNameAbsent(command, deadline, executor);
                    }
                } else {
                    removeAndProveAbsent(
                        command,
                        target,
                        deadline,
                        executor
                    );
                }
                proveMarkerAbsent(command, deadline, executor);
                deleteCidFile(command);
                try {
                    BimLwRestrictedContainerRecoveryDescriptor
                        .completeAfterAbsence(command.lifecycle());
                } catch (Exception ignored) {
                    throw failure(command, "CONTAINER_CLEANUP_FAILED");
                }
                if (deleteOutput) safeDeleteNewOutput(command);
                completed = true;
            } finally {
                lock.unlock();
            }
        }
    }

    interface ShutdownHookRegistry {
        void add(Thread hook);

        void remove(Thread hook);
    }

    private static final class JvmShutdownHookRegistry
        implements ShutdownHookRegistry {

        @Override
        public void add(Thread hook) {
            Runtime.getRuntime().addShutdownHook(hook);
        }

        @Override
        public void remove(Thread hook) {
            Runtime.getRuntime().removeShutdownHook(hook);
        }
    }

    private record AttestedContainer(String id) {
        private AttestedContainer {
            if (!CONTAINER_ID.matcher(id).matches()) {
                throw new IllegalArgumentException("container id is invalid");
            }
        }
    }

    private record CleanupRecovery(
        AttestedContainer container,
        boolean absenceProven
    ) {
        private static CleanupRecovery found(AttestedContainer container) {
            return new CleanupRecovery(container, false);
        }

        private static CleanupRecovery notFound() {
            return new CleanupRecovery(null, false);
        }

        private static CleanupRecovery absentAfterStaleCidProof() {
            return new CleanupRecovery(null, true);
        }
    }

    private record ControlResult(int exitCode, byte[] stdout) {
        private ControlResult {
            stdout = stdout == null ? new byte[0] : stdout.clone();
        }

        @Override
        public byte[] stdout() {
            return stdout.clone();
        }
    }

    private static final class LiveOutputBudget {

        private static final long MAX_ENTRIES = 100_000L;
        private final long maxBytes;
        private long bytes;
        private long entries;

        private LiveOutputBudget(long maxBytes) {
            this.maxBytes = maxBytes;
        }

        private void addEntry(BimLwRestrictedContainerCommand command) {
            entries = Math.addExact(entries, 1L);
            if (entries > MAX_ENTRIES) {
                throw failure(command, "OUTPUT_LIMIT_EXCEEDED");
            }
        }

        private void addFile(
            long size,
            BimLwRestrictedContainerCommand command
        ) {
            addEntry(command);
            bytes = Math.addExact(bytes, size);
            if (bytes > maxBytes) {
                throw failure(command, "OUTPUT_LIMIT_EXCEEDED");
            }
        }
    }
}
