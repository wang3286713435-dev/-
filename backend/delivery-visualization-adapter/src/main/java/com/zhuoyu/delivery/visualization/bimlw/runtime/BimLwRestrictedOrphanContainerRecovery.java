package com.zhuoyu.delivery.visualization.bimlw.runtime;

import com.zhuoyu.delivery.visualization.bimlw.application.recovery.BimLwV2OrphanContainerRecoveryPort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2LocalAttemptLaunchFence;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2LocalAttemptRecoveryContract;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** Reaps only containers proven by the durable pre-launch descriptor chain. */
public final class BimLwRestrictedOrphanContainerRecovery
    implements BimLwV2OrphanContainerRecoveryPort {

    private static final Pattern CONTAINER_ID = Pattern.compile(
        "[a-f0-9]{64}"
    );
    private static final int MAX_CONTROL_OUTPUT_BYTES = 32 * 1024;
    private static final int MAX_DESCRIPTOR_BYTES = 4096;
    private static final Set<String> SUPPORTED_ROLES = Set.of(
        "ifc-evidence",
        "fragments-candidate",
        "fragments-probe"
    );
    private static final Set<PosixFilePermission> PRIVATE_DIRECTORY = Set.of(
        PosixFilePermission.OWNER_READ,
        PosixFilePermission.OWNER_WRITE,
        PosixFilePermission.OWNER_EXECUTE
    );
    private static final Set<PosixFilePermission> PRIVATE_READ_ONLY = Set.of(
        PosixFilePermission.OWNER_READ
    );

    private final BimLwRestrictedContainerProcessRunner.ProcessFactory
        processFactory;
    private final Path runtimeExecutable;
    private final BimLwContainerRuntimeKind runtimeKind;
    private final Map<String, String> hostEnvironment;
    private final long expectedOwnerUid;
    private final Duration timeout;
    private final BimLwV2LocalAttemptLaunchFence launchFence;

    public BimLwRestrictedOrphanContainerRecovery(
        Path runtimeExecutable,
        BimLwContainerRuntimeKind runtimeKind,
        BimFragmentsProbeHostRuntimeIdentity hostIdentity,
        Duration timeout
    ) {
        this(
            new JvmProcessFactory(),
            runtimeExecutable,
            runtimeKind,
            hostIdentity,
            timeout
        );
    }

    BimLwRestrictedOrphanContainerRecovery(
        BimLwRestrictedContainerProcessRunner.ProcessFactory processFactory,
        Path runtimeExecutable,
        BimLwContainerRuntimeKind runtimeKind,
        BimFragmentsProbeHostRuntimeIdentity hostIdentity,
        Duration timeout
    ) {
        this.processFactory = Objects.requireNonNull(
            processFactory,
            "processFactory"
        );
        this.runtimeExecutable = Objects.requireNonNull(
            runtimeExecutable,
            "runtimeExecutable"
        ).toAbsolutePath().normalize();
        this.runtimeKind = Objects.requireNonNull(runtimeKind, "runtimeKind");
        BimFragmentsProbeHostRuntimeIdentity identity = Objects.requireNonNull(
            hostIdentity,
            "hostIdentity"
        );
        this.hostEnvironment = identity.environment();
        this.expectedOwnerUid = identity.effectiveUserId();
        if (
            !this.runtimeExecutable.isAbsolute()
                || unsafe(this.runtimeExecutable.toString())
                || timeout == null
                || timeout.isZero()
                || timeout.isNegative()
                || timeout.compareTo(Duration.ofMinutes(5)) > 0
        ) {
            throw new IllegalArgumentException(
                "orphan container recovery runtime is invalid"
            );
        }
        this.timeout = timeout;
        this.launchFence = new BimLwV2LocalAttemptLaunchFence(
            expectedOwnerUid,
            timeout.compareTo(Duration.ofSeconds(5)) > 0
                ? Duration.ofSeconds(5)
                : timeout
        );
    }

    @Override
    public RecoveryDecision recoverAndDelete(
        RecoveryRequest request,
        SafeDeletion deletion
    ) throws IOException {
        RecoveryRequest safe = Objects.requireNonNull(request, "request");
        SafeDeletion safeDeletion = Objects.requireNonNull(
            deletion,
            "deletion"
        );
        BimLwV2LocalAttemptLaunchFence.Lease lease;
        try {
            lease = launchFence.acquireForRecovery(
                safe.attemptRoot(),
                "sha256:" + safe.markerNonceHash()
            );
        } catch (IOException fenceFailure) {
            return RecoveryDecision.retry(
                "BIM_LW_CONTAINER_RECOVERY_FENCE_FAILED"
            );
        }
        try (lease) {
            RecoveryDecision decision;
            if (
                lease.state()
                    == BimLwV2LocalAttemptLaunchFence.State.DELETING
            ) {
                decision = RecoveryDecision.safe();
            } else {
                decision = recoverUnderFence(safe, lease);
                if (!decision.safeToDelete()) return decision;
                try {
                    lease.markDeleting();
                } catch (IOException fenceFailure) {
                    return RecoveryDecision.retry(
                        "BIM_LW_CONTAINER_RECOVERY_FENCE_FAILED"
                    );
                }
            }
            safeDeletion.delete();
            return decision;
        }
    }

    private RecoveryDecision recoverUnderFence(
        RecoveryRequest request,
        BimLwV2LocalAttemptLaunchFence.Lease fenceLease
    ) {
        RecoveryRequest safe = Objects.requireNonNull(request, "request");
        String markerHash = "sha256:" + safe.markerNonceHash();
        long deadline = saturatedAdd(
            System.nanoTime(),
            timeout.toNanos()
        );
        try {
            Path root = safe.attemptRoot();
            BimLwV2LocalAttemptLaunchFence.State launchState =
                fenceLease.state();
            if (!fenceLease.rootPresent()) {
                if (
                    launchState
                        != BimLwV2LocalAttemptLaunchFence.State.PRELAUNCH
                        && launchState
                            != BimLwV2LocalAttemptLaunchFence.State.QUIESCENT
                ) {
                    return RecoveryDecision.retry(
                        "BIM_LW_CONTAINER_RECOVERY_LAUNCH_UNRESOLVED"
                    );
                }
                List<DaemonCandidate> initial = queryMarker(
                    markerHash,
                    deadline
                );
                if (!initial.isEmpty()) {
                    return block("BIM_LW_CONTAINER_RECOVERY_ROOT_MISSING");
                }
                List<DaemonCandidate> confirmed = queryMarker(
                    markerHash,
                    deadline
                );
                return confirmed.isEmpty()
                    ? RecoveryDecision.safe()
                    : block("BIM_LW_CONTAINER_RECOVERY_ROOT_MISSING");
            }
            fenceLease.revalidateRoot();
            requireAttemptRoot(root);
            if (!markerHash.equals(
                BimLwRestrictedContainerLifecycle.readCleanupMarkerHash(root)
            )) {
                return block("BIM_LW_CONTAINER_RECOVERY_MARKER_MISMATCH");
            }
            Object rootIdentity = rootIdentity(root);
            Path armed = root.resolve(
                BimLwRestrictedContainerRecoveryDescriptor.ARMED_FILE_NAME
            );
            if (!Files.exists(armed, LinkOption.NOFOLLOW_LINKS)) {
                if (
                    launchState
                        != BimLwV2LocalAttemptLaunchFence.State.PRELAUNCH
                ) {
                    return block(
                        "BIM_LW_CONTAINER_RECOVERY_PRELAUNCH_STATE_INVALID"
                    );
                }
                boolean quiescent = hasExactQuiescentContract(
                    root,
                    markerHash
                );
                List<BimLwRestrictedContainerLifecycle> descriptors =
                    readDescriptors(root, markerHash);
                if (quiescent) {
                    return block(
                        "BIM_LW_CONTAINER_RECOVERY_CONTRACT_INVALID"
                    );
                }
                if (!hasExactPrelaunchContract(root, markerHash)) {
                    return block(
                        "BIM_LW_CONTAINER_RECOVERY_PRELAUNCH_MISSING"
                    );
                }
                if (!descriptors.isEmpty() || hasCidEvidence(root)) {
                    return block(
                        "BIM_LW_CONTAINER_RECOVERY_PRELAUNCH_CONFLICT"
                    );
                }
                List<DaemonCandidate> initial = queryMarker(
                    markerHash,
                    deadline
                );
                if (!initial.isEmpty()) {
                    return block(
                        "BIM_LW_CONTAINER_RECOVERY_UNARMED_CONTAINER"
                    );
                }
                revalidatePrelaunch(
                    root,
                    rootIdentity,
                    markerHash
                );
                List<DaemonCandidate> confirmed = queryMarker(
                    markerHash,
                    deadline
                );
                if (!confirmed.isEmpty()) {
                    return block(
                        "BIM_LW_CONTAINER_RECOVERY_UNARMED_CONTAINER"
                    );
                }
                revalidatePrelaunch(
                    root,
                    rootIdentity,
                    markerHash
                );
                return RecoveryDecision.safe();
            }
            requireArmedContract(root, markerHash);
            if (!hasExactPrelaunchContract(root, markerHash)) {
                return block(
                    "BIM_LW_CONTAINER_RECOVERY_PRELAUNCH_MISSING"
                );
            }
            boolean quiescent = hasExactQuiescentContract(
                root,
                markerHash
            );
            List<BimLwRestrictedContainerLifecycle> descriptors =
                readDescriptors(root, markerHash);
            if (quiescent && !descriptors.isEmpty()) {
                return block("BIM_LW_CONTAINER_RECOVERY_STATE_CONFLICT");
            }
            List<DaemonCandidate> initial = queryMarker(
                markerHash,
                deadline
            );
            if (
                launchState
                    == BimLwV2LocalAttemptLaunchFence.State.LAUNCHING
                    && initial.isEmpty()
            ) {
                return RecoveryDecision.retry(
                    "BIM_LW_CONTAINER_RECOVERY_LAUNCH_UNRESOLVED"
                );
            }
            if (descriptors.isEmpty()) {
                return quiescent && initial.isEmpty()
                    ? RecoveryDecision.safe()
                    : block(
                        initial.isEmpty()
                            ? "BIM_LW_CONTAINER_RECOVERY_QUIESCENT_MISSING"
                            : "BIM_LW_CONTAINER_RECOVERY_DESCRIPTOR_MISSING"
                    );
            }
            Map<String, DaemonCandidate> candidatesByName =
                uniqueCandidates(initial);
            Set<String> descriptorNames = new HashSet<>();
            for (var descriptor : descriptors) {
                if (!descriptorNames.add(descriptor.containerName())) {
                    return block("BIM_LW_CONTAINER_RECOVERY_DUPLICATE_ROLE");
                }
            }
            if (!descriptorNames.containsAll(candidatesByName.keySet())) {
                return block("BIM_LW_CONTAINER_RECOVERY_EXTRA_CONTAINER");
            }
            for (var descriptor : descriptors) {
                recoverOne(
                    descriptor,
                    candidatesByName.get(descriptor.containerName()),
                    deadline
                );
            }
            if (!queryMarker(markerHash, deadline).isEmpty()) {
                return block("BIM_LW_CONTAINER_RECOVERY_MARKER_REMAINS");
            }
            fenceLease.revalidateRoot();
            return RecoveryDecision.safe();
        } catch (RetryFailure retryable) {
            return RecoveryDecision.retry(retryable.code);
        } catch (IdentityFailure identity) {
            return RecoveryDecision.block(identity.code);
        } catch (Exception identity) {
            return RecoveryDecision.block(
                "BIM_LW_CONTAINER_RECOVERY_EVIDENCE_INVALID"
            );
        }
    }

    private void recoverOne(
        BimLwRestrictedContainerLifecycle lifecycle,
        DaemonCandidate markerCandidate,
        long deadline
    ) throws Exception {
        Optional<String> cid = readCid(lifecycle);
        if (
            markerCandidate != null
                && cid.isPresent()
                && !cid.orElseThrow().equals(markerCandidate.id())
        ) {
            throw identity("BIM_LW_CONTAINER_RECOVERY_ID_MISMATCH");
        }
        String target = cid.orElse(lifecycle.containerName());
        Optional<AttestedContainer> inspected = inspectIfPresent(
            lifecycle,
            target,
            deadline
        );
        if (markerCandidate == null) {
            if (inspected.isPresent()) {
                throw identity(
                    "BIM_LW_CONTAINER_RECOVERY_MARKER_QUERY_MISMATCH"
                );
            }
            if (cid.isPresent()) proveIdAbsent(cid.orElseThrow(), deadline);
            proveNameAbsent(lifecycle.containerName(), deadline);
            return;
        }
        if (inspected.isEmpty()) {
            if (proveCandidateDisappeared(
                lifecycle,
                markerCandidate,
                deadline
            )) return;
            throw retry("BIM_LW_CONTAINER_RECOVERY_INSPECT_FAILED");
        }
        AttestedContainer attested = inspected.orElseThrow();
        if (
            !attested.id().equals(markerCandidate.id())
                || !attested.name().equals(markerCandidate.name())
        ) {
            throw identity("BIM_LW_CONTAINER_RECOVERY_IDENTITY_MISMATCH");
        }
        Optional<AttestedContainer> reinspection = inspectIfPresent(
            lifecycle,
            attested.id(),
            deadline
        );
        if (reinspection.isEmpty()) {
            if (proveCandidateDisappeared(
                lifecycle,
                markerCandidate,
                deadline
            )) return;
            throw retry("BIM_LW_CONTAINER_RECOVERY_INSPECT_FAILED");
        }
        AttestedContainer revalidated = reinspection.orElseThrow();
        if (!revalidated.equals(attested)) {
            throw identity("BIM_LW_CONTAINER_RECOVERY_IDENTITY_CHANGED");
        }
        ControlResult removed = runControl(
            List.of(
                runtimeExecutable.toString(),
                "rm",
                "--force",
                attested.id()
            ),
            deadline
        );
        if (removed.exitCode() != 0) {
            throw retry("BIM_LW_CONTAINER_RECOVERY_REMOVE_FAILED");
        }
        proveIdAbsent(attested.id(), deadline);
        proveNameAbsent(attested.name(), deadline);
    }

    private boolean proveCandidateDisappeared(
        BimLwRestrictedContainerLifecycle lifecycle,
        DaemonCandidate expected,
        long deadline
    ) {
        List<DaemonCandidate> current = queryMarker(
            lifecycle.cleanupMarkerHash(),
            deadline
        );
        if (current.isEmpty()) {
            proveIdAbsent(expected.id(), deadline);
            proveNameAbsent(expected.name(), deadline);
            return true;
        }
        if (current.size() == 1 && current.getFirst().equals(expected)) {
            return false;
        }
        throw identity("BIM_LW_CONTAINER_RECOVERY_IDENTITY_CHANGED");
    }

    private List<DaemonCandidate> queryMarker(
        String markerHash,
        long deadline
    ) {
        ControlResult result = runControl(
            List.of(
                runtimeExecutable.toString(),
                "ps",
                "--all",
                "--no-trunc",
                "--filter=label="
                    + BimLwRestrictedContainerLifecycle
                        .CLEANUP_MARKER_HASH_LABEL
                    + "=" + markerHash,
                "--format=" + BimLwRestrictedContainerLifecycle.ABSENCE_FORMAT
            ),
            deadline
        );
        if (result.exitCode() != 0) {
            throw retry("BIM_LW_CONTAINER_RECOVERY_MARKER_QUERY_FAILED");
        }
        return parseCandidates(result.stdout());
    }

    private Optional<AttestedContainer> inspectIfPresent(
        BimLwRestrictedContainerLifecycle lifecycle,
        String exactIdOrName,
        long deadline
    ) {
        ControlResult result = runControl(
            lifecycle.inspectArguments(exactIdOrName),
            deadline
        );
        if (result.exitCode() != 0) return Optional.empty();
        return Optional.of(parseAttestation(
            lifecycle,
            exactIdOrName,
            result.stdout()
        ));
    }

    private void proveIdAbsent(String exactId, long deadline) {
        ControlResult result = runControl(
            List.of(
                runtimeExecutable.toString(),
                "ps",
                "--all",
                "--no-trunc",
                "--filter=id=" + exactId,
                "--format=" + BimLwRestrictedContainerLifecycle.ABSENCE_FORMAT
            ),
            deadline
        );
        if (result.exitCode() != 0) {
            throw retry("BIM_LW_CONTAINER_RECOVERY_ABSENCE_QUERY_FAILED");
        }
        for (DaemonCandidate candidate : parseCandidates(result.stdout())) {
            if (candidate.id().equals(exactId)) {
                throw identity("BIM_LW_CONTAINER_RECOVERY_ID_REMAINS");
            }
        }
    }

    private void proveNameAbsent(String exactName, long deadline) {
        ControlResult result = runControl(
            List.of(
                runtimeExecutable.toString(),
                "ps",
                "--all",
                "--no-trunc",
                "--filter=name=" + exactName,
                "--format=" + BimLwRestrictedContainerLifecycle.ABSENCE_FORMAT
            ),
            deadline
        );
        if (result.exitCode() != 0) {
            throw retry("BIM_LW_CONTAINER_RECOVERY_ABSENCE_QUERY_FAILED");
        }
        for (DaemonCandidate candidate : parseCandidates(result.stdout())) {
            if (candidate.name().equals(exactName)) {
                throw identity("BIM_LW_CONTAINER_RECOVERY_NAME_REMAINS");
            }
        }
    }

    private void requireAttemptRoot(Path root) throws IOException {
        Path canonical = root.toRealPath(LinkOption.NOFOLLOW_LINKS);
        if (
            !canonical.equals(root)
                || Files.isSymbolicLink(root)
                || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)
                || ownerUid(root) != expectedOwnerUid
                || !Files.getPosixFilePermissions(
                    root,
                    LinkOption.NOFOLLOW_LINKS
                ).equals(PRIVATE_DIRECTORY)
        ) {
            throw identity("BIM_LW_CONTAINER_RECOVERY_ROOT_INVALID");
        }
    }

    private void requireArmedContract(Path root, String markerHash)
        throws IOException {
        Path armed = root.resolve(
            BimLwRestrictedContainerRecoveryDescriptor.ARMED_FILE_NAME
        );
        byte[] expected = ("bim-lw-container-recovery-armed-v1\n"
            + "cleanup-marker-hash=" + markerHash + "\n")
            .getBytes(StandardCharsets.US_ASCII);
        byte[] actual = readStrictEvidence(root, armed);
        if (!Arrays.equals(expected, actual)) {
            throw identity("BIM_LW_CONTAINER_RECOVERY_CONTRACT_INVALID");
        }
    }

    private boolean hasExactQuiescentContract(
        Path root,
        String markerHash
    ) throws IOException {
        Path quiescent = root.resolve(
            BimLwRestrictedContainerRecoveryDescriptor.QUIESCENT_FILE_NAME
        );
        if (!Files.exists(quiescent, LinkOption.NOFOLLOW_LINKS)) return false;
        byte[] expected = ("bim-lw-container-recovery-quiescent-v1\n"
            + "cleanup-marker-hash=" + markerHash + "\n")
            .getBytes(StandardCharsets.US_ASCII);
        byte[] actual = readStrictEvidence(root, quiescent);
        if (!Arrays.equals(expected, actual)) {
            throw identity("BIM_LW_CONTAINER_RECOVERY_QUIESCENT_INVALID");
        }
        return true;
    }

    private List<BimLwRestrictedContainerLifecycle> readDescriptors(
        Path root,
        String markerHash
    ) throws IOException {
        List<BimLwRestrictedContainerLifecycle> descriptors =
            new ArrayList<>();
        Set<String> roles = new HashSet<>();
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(root)) {
            for (Path entry : entries) {
                String name = entry.getFileName().toString();
                if (
                    name.equals(
                        BimLwRestrictedContainerRecoveryDescriptor
                            .ARMED_FILE_NAME
                    )
                        || name.equals(
                            BimLwRestrictedContainerRecoveryDescriptor
                                .QUIESCENT_FILE_NAME
                        )
                        || name.equals(
                            BimLwV2LocalAttemptRecoveryContract
                                .PRELAUNCH_FILE_NAME
                        )
                        || !name.startsWith(
                            BimLwRestrictedContainerRecoveryDescriptor
                                .DESCRIPTOR_PREFIX
                        )
                ) {
                    continue;
                }
                if (!name.endsWith(
                            BimLwRestrictedContainerRecoveryDescriptor
                                .DESCRIPTOR_SUFFIX
                        )) {
                    throw identity(
                        "BIM_LW_CONTAINER_RECOVERY_EVIDENCE_INVALID"
                    );
                }
                String role = name.substring(
                    BimLwRestrictedContainerRecoveryDescriptor
                        .DESCRIPTOR_PREFIX.length(),
                    name.length()
                        - BimLwRestrictedContainerRecoveryDescriptor
                            .DESCRIPTOR_SUFFIX.length()
                );
                if (!SUPPORTED_ROLES.contains(role) || !roles.add(role)) {
                    throw identity(
                        "BIM_LW_CONTAINER_RECOVERY_ROLE_INVALID"
                    );
                }
                descriptors.add(readDescriptor(
                    root,
                    entry,
                    role,
                    markerHash
                ));
            }
        }
        return List.copyOf(descriptors);
    }

    private boolean hasExactPrelaunchContract(
        Path root,
        String markerHash
    ) throws IOException {
        Path prelaunch = root.resolve(
            BimLwV2LocalAttemptRecoveryContract.PRELAUNCH_FILE_NAME
        );
        if (!Files.exists(prelaunch, LinkOption.NOFOLLOW_LINKS)) return false;
        byte[] actual = readStrictEvidence(root, prelaunch);
        byte[] expected = BimLwV2LocalAttemptRecoveryContract.prelaunchBytes(
            markerHash
        );
        if (!Arrays.equals(expected, actual)) {
            throw identity("BIM_LW_CONTAINER_RECOVERY_PRELAUNCH_INVALID");
        }
        return true;
    }

    private boolean hasCidEvidence(Path root) throws IOException {
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(root)) {
            for (Path entry : entries) {
                String name = entry.getFileName().toString();
                if (name.startsWith(".") && name.endsWith(".cid")) {
                    return true;
                }
            }
        }
        return false;
    }

    private Object rootIdentity(Path root) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(
            root,
            BasicFileAttributes.class,
            LinkOption.NOFOLLOW_LINKS
        );
        if (attributes.fileKey() == null) {
            throw identity("BIM_LW_CONTAINER_RECOVERY_ROOT_INVALID");
        }
        return attributes.fileKey();
    }

    private void revalidatePrelaunch(
        Path root,
        Object expectedRootIdentity,
        String markerHash
    ) throws Exception {
        requireAttemptRoot(root);
        if (!Objects.equals(expectedRootIdentity, rootIdentity(root))) {
            throw identity("BIM_LW_CONTAINER_RECOVERY_ROOT_CHANGED");
        }
        if (!markerHash.equals(
            BimLwRestrictedContainerLifecycle.readCleanupMarkerHash(root)
        )) {
            throw identity("BIM_LW_CONTAINER_RECOVERY_MARKER_MISMATCH");
        }
        if (
            !hasExactPrelaunchContract(root, markerHash)
                || Files.exists(
                    root.resolve(
                        BimLwRestrictedContainerRecoveryDescriptor
                            .ARMED_FILE_NAME
                    ),
                    LinkOption.NOFOLLOW_LINKS
                )
                || hasExactQuiescentContract(root, markerHash)
                || !readDescriptors(root, markerHash).isEmpty()
                || hasCidEvidence(root)
        ) {
            throw identity("BIM_LW_CONTAINER_RECOVERY_PRELAUNCH_CONFLICT");
        }
    }

    private BimLwRestrictedContainerLifecycle readDescriptor(
        Path root,
        Path descriptor,
        String fileRole,
        String markerHash
    ) throws IOException {
        byte[] bytes = readStrictEvidence(root, descriptor);
        String value = ascii(bytes);
        String[] lines = value.split("\n", -1);
        if (
            lines.length != 14
                || !lines[0].equals(
                    "bim-lw-container-recovery-descriptor-v1"
                )
                || !lines[13].isEmpty()
        ) {
            throw identity("BIM_LW_CONTAINER_RECOVERY_DESCRIPTOR_INVALID");
        }
        String runtime = field(lines[1], "runtime-executable");
        String kind = field(lines[2], "runtime-kind");
        String name = field(lines[3], "container-name");
        String cid = field(lines[4], "cid-file");
        String execution = field(lines[5], "execution-hash");
        String launch = field(lines[6], "launch-nonce");
        String source = field(lines[7], "source-binding-digest");
        String cleanup = field(lines[8], "cleanup-marker-hash");
        String purpose = field(lines[9], "purpose");
        String role = field(lines[10], "role");
        String image = field(lines[11], "expected-image-reference");
        String imageDigest = field(lines[12], "expected-image-digest");
        if (!runtime.equals(runtimeExecutable.toString())) {
            throw identity("BIM_LW_CONTAINER_RECOVERY_RUNTIME_MISMATCH");
        }
        if (!kind.equals(runtimeKind.name())) {
            throw identity("BIM_LW_CONTAINER_RECOVERY_RUNTIME_KIND_MISMATCH");
        }
        if (!role.equals(fileRole)) {
            throw identity("BIM_LW_CONTAINER_RECOVERY_ROLE_MISMATCH");
        }
        if (!cleanup.equals(markerHash)) {
            throw identity("BIM_LW_CONTAINER_RECOVERY_MARKER_MISMATCH");
        }
        if (!Path.of(cid).normalize().getParent().equals(root)) {
            throw identity("BIM_LW_CONTAINER_RECOVERY_CID_PARENT_MISMATCH");
        }
        if (!Path.of(cid).normalize().equals(
            root.resolve("." + name + ".cid")
        )) {
            throw identity("BIM_LW_CONTAINER_RECOVERY_CID_NAME_MISMATCH");
        }
        BimLwRestrictedContainerLifecycle lifecycle;
        try {
            lifecycle = new BimLwRestrictedContainerLifecycle(
                runtimeExecutable,
                runtimeKind,
                name,
                Path.of(cid),
                execution,
                launch,
                source,
                cleanup,
                purpose,
                role,
                image,
                imageDigest
            );
        } catch (RuntimeException invalid) {
            throw identity("BIM_LW_CONTAINER_RECOVERY_DESCRIPTOR_INVALID");
        }
        if (
            !lifecycle.cidFile().getParent().equals(root)
                || !lifecycle.cidFile().equals(
                    root.resolve("." + lifecycle.containerName() + ".cid")
                )
        ) {
            throw identity("BIM_LW_CONTAINER_RECOVERY_CID_PATH_MISMATCH");
        }
        if (!Arrays.equals(
            bytes,
            BimLwRestrictedContainerRecoveryDescriptor
                .descriptorBytes(lifecycle)
        )) {
            throw identity(
                "BIM_LW_CONTAINER_RECOVERY_DESCRIPTOR_NONCANONICAL"
            );
        }
        return lifecycle;
    }

    private byte[] readStrictEvidence(Path root, Path path)
        throws IOException {
        if (!path.normalize().getParent().equals(root)) {
            throw identity("BIM_LW_CONTAINER_RECOVERY_EVIDENCE_INVALID");
        }
        BasicFileAttributes before = Files.readAttributes(
            path,
            BasicFileAttributes.class,
            LinkOption.NOFOLLOW_LINKS
        );
        if (
            before.isSymbolicLink()
                || !before.isRegularFile()
                || before.fileKey() == null
                || before.size() <= 0L
                || before.size() > MAX_DESCRIPTOR_BYTES
                || ownerUid(path) != expectedOwnerUid
                || hardLinkCount(path) != 1L
                || !Files.getPosixFilePermissions(
                    path,
                    LinkOption.NOFOLLOW_LINKS
                ).equals(PRIVATE_READ_ONLY)
        ) {
            throw identity("BIM_LW_CONTAINER_RECOVERY_EVIDENCE_INVALID");
        }
        byte[] bytes = Files.readAllBytes(path);
        BasicFileAttributes after = Files.readAttributes(
            path,
            BasicFileAttributes.class,
            LinkOption.NOFOLLOW_LINKS
        );
        if (
            bytes.length != before.size()
                || !Objects.equals(before.fileKey(), after.fileKey())
                || before.size() != after.size()
        ) {
            throw identity("BIM_LW_CONTAINER_RECOVERY_EVIDENCE_CHANGED");
        }
        return bytes;
    }

    private Optional<String> readCid(
        BimLwRestrictedContainerLifecycle lifecycle
    ) throws IOException {
        Path cid = lifecycle.cidFile();
        if (!Files.exists(cid, LinkOption.NOFOLLOW_LINKS)) {
            return Optional.empty();
        }
        BasicFileAttributes before = Files.readAttributes(
            cid,
            BasicFileAttributes.class,
            LinkOption.NOFOLLOW_LINKS
        );
        if (
            before.isSymbolicLink()
                || !before.isRegularFile()
                || before.fileKey() == null
                || before.size() <= 0L
                || before.size() > 128L
                || ownerUid(cid) != expectedOwnerUid
                || hardLinkCount(cid) != 1L
        ) {
            throw identity("BIM_LW_CONTAINER_RECOVERY_CID_INVALID");
        }
        String id = Files.readString(cid, StandardCharsets.US_ASCII).strip();
        BasicFileAttributes after = Files.readAttributes(
            cid,
            BasicFileAttributes.class,
            LinkOption.NOFOLLOW_LINKS
        );
        if (
            !CONTAINER_ID.matcher(id).matches()
                || !Objects.equals(before.fileKey(), after.fileKey())
                || before.size() != after.size()
        ) {
            throw identity("BIM_LW_CONTAINER_RECOVERY_CID_INVALID");
        }
        return Optional.of(id);
    }

    private static AttestedContainer parseAttestation(
        BimLwRestrictedContainerLifecycle lifecycle,
        String requested,
        byte[] stdout
    ) {
        String value = utf8(stdout).strip();
        if (value.isEmpty() || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) {
            throw identity("BIM_LW_CONTAINER_RECOVERY_INSPECT_AMBIGUOUS");
        }
        String[] fields = value.split("\t", -1);
        if (fields.length != 10) {
            throw identity("BIM_LW_CONTAINER_RECOVERY_INSPECT_AMBIGUOUS");
        }
        String id = fields[0];
        String name = normalizeName(fields[1]);
        boolean requestedMatches = CONTAINER_ID.matcher(requested).matches()
            ? id.equals(requested)
            : name.equals(requested);
        if (
            !requestedMatches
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
            throw identity("BIM_LW_CONTAINER_RECOVERY_IDENTITY_MISMATCH");
        }
        return new AttestedContainer(id, name);
    }

    private static List<DaemonCandidate> parseCandidates(byte[] stdout) {
        String value = utf8(stdout).strip();
        if (value.isEmpty()) return List.of();
        List<DaemonCandidate> candidates = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        Set<String> names = new HashSet<>();
        for (String line : value.lines().toList()) {
            String[] fields = line.split("\t", -1);
            if (fields.length != 2 || fields[1].contains(",")) {
                throw identity("BIM_LW_CONTAINER_RECOVERY_QUERY_AMBIGUOUS");
            }
            String id = fields[0];
            String name = normalizeName(fields[1]);
            if (
                !CONTAINER_ID.matcher(id).matches()
                    || name.isBlank()
                    || !ids.add(id)
                    || !names.add(name)
            ) {
                throw identity("BIM_LW_CONTAINER_RECOVERY_QUERY_AMBIGUOUS");
            }
            candidates.add(new DaemonCandidate(id, name));
        }
        return List.copyOf(candidates);
    }

    private static Map<String, DaemonCandidate> uniqueCandidates(
        List<DaemonCandidate> candidates
    ) {
        Map<String, DaemonCandidate> indexed = new HashMap<>();
        for (DaemonCandidate candidate : candidates) {
            if (indexed.put(candidate.name(), candidate) != null) {
                throw identity("BIM_LW_CONTAINER_RECOVERY_QUERY_AMBIGUOUS");
            }
        }
        return Map.copyOf(indexed);
    }

    private ControlResult runControl(List<String> arguments, long deadline) {
        BimLwRestrictedContainerProcessRunner.ManagedProcess process = null;
        ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        CompletableFuture<byte[]> stdout = null;
        CompletableFuture<byte[]> stderr = null;
        try {
            if (remaining(deadline) <= 0L) {
                throw retry("BIM_LW_CONTAINER_RECOVERY_TIMEOUT");
            }
            process = processFactory.start(
                new BimLwRestrictedContainerProcessRunner.ProcessLaunchRequest(
                    arguments,
                    hostEnvironment,
                    false
                )
            );
            process.closeStdin();
            InputStream stdoutStream = process.stdout();
            InputStream stderrStream = process.stderr();
            stdout = CompletableFuture.supplyAsync(
                () -> readBounded(stdoutStream),
                executor
            );
            stderr = CompletableFuture.supplyAsync(
                () -> readBounded(stderrStream),
                executor
            );
            int exit = process.exitCode().get(
                remaining(deadline),
                TimeUnit.NANOSECONDS
            );
            byte[] output = stdout.get(
                remaining(deadline),
                TimeUnit.NANOSECONDS
            );
            stderr.get(remaining(deadline), TimeUnit.NANOSECONDS);
            return new ControlResult(exit, output);
        } catch (RetryFailure known) {
            throw known;
        } catch (Exception unavailable) {
            throw retry("BIM_LW_CONTAINER_RECOVERY_CONTROL_FAILED");
        } finally {
            if (stdout != null) stdout.cancel(true);
            if (stderr != null) stderr.cancel(true);
            if (process != null && !process.exitCode().isDone()) {
                try {
                    process.killTree();
                } catch (RuntimeException ignored) {
                }
            }
            close(process == null ? null : process.stdout());
            close(process == null ? null : process.stderr());
            executor.shutdownNow();
        }
    }

    private static byte[] readBounded(InputStream input) {
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int read;
            while ((read = input.read(buffer)) != -1) {
                if (output.size() + read > MAX_CONTROL_OUTPUT_BYTES) {
                    throw retry("BIM_LW_CONTAINER_RECOVERY_CONTROL_FAILED");
                }
                output.write(buffer, 0, read);
            }
            return output.toByteArray();
        } catch (IOException failure) {
            throw retry("BIM_LW_CONTAINER_RECOVERY_CONTROL_FAILED");
        }
    }

    private static long remaining(long deadline) {
        return Math.max(1L, deadline - System.nanoTime());
    }

    private static long saturatedAdd(long left, long right) {
        long result = left + right;
        if (((left ^ result) & (right ^ result)) < 0L) return Long.MAX_VALUE;
        return result;
    }

    private static long ownerUid(Path path) throws IOException {
        return ((Number) Files.getAttribute(
            path,
            "unix:uid",
            LinkOption.NOFOLLOW_LINKS
        )).longValue();
    }

    private static long hardLinkCount(Path path) throws IOException {
        return ((Number) Files.getAttribute(
            path,
            "unix:nlink",
            LinkOption.NOFOLLOW_LINKS
        )).longValue();
    }

    private static String field(String line, String key) {
        String prefix = key + "=";
        if (!line.startsWith(prefix) || line.length() == prefix.length()) {
            throw identity("BIM_LW_CONTAINER_RECOVERY_DESCRIPTOR_INVALID");
        }
        return line.substring(prefix.length());
    }

    private static String ascii(byte[] value) {
        for (byte candidate : value) {
            int unsigned = candidate & 0xff;
            if (unsigned != '\n' && (unsigned < 0x20 || unsigned > 0x7e)) {
                throw identity("BIM_LW_CONTAINER_RECOVERY_DESCRIPTOR_INVALID");
            }
        }
        return new String(value, StandardCharsets.US_ASCII);
    }

    private static String utf8(byte[] value) {
        return new String(value, StandardCharsets.UTF_8);
    }

    private static String normalizeName(String value) {
        return value.startsWith("/") ? value.substring(1) : value;
    }

    private static boolean unsafe(String value) {
        return value.isBlank()
            || value.indexOf('\0') >= 0
            || value.indexOf('\n') >= 0
            || value.indexOf('\r') >= 0
            || value.indexOf('\t') >= 0;
    }

    private static RecoveryDecision block(String code) {
        return RecoveryDecision.block(code);
    }

    private static RetryFailure retry(String code) {
        return new RetryFailure(code);
    }

    private static IdentityFailure identity(String code) {
        return new IdentityFailure(code);
    }

    private static void close(InputStream input) {
        if (input == null) return;
        try {
            input.close();
        } catch (IOException ignored) {
        }
    }

    private record ControlResult(int exitCode, byte[] stdout) {
        private ControlResult {
            stdout = stdout.clone();
        }

        @Override
        public byte[] stdout() {
            return stdout.clone();
        }
    }

    private record DaemonCandidate(String id, String name) {}

    private record AttestedContainer(String id, String name) {}

    private static final class RetryFailure extends RuntimeException {
        private final String code;

        private RetryFailure(String code) {
            this.code = code;
        }
    }

    private static final class IdentityFailure extends RuntimeException {
        private final String code;

        private IdentityFailure(String code) {
            this.code = code;
        }
    }

    private static final class JvmProcessFactory
        implements BimLwRestrictedContainerProcessRunner.ProcessFactory {

        @Override
        public BimLwRestrictedContainerProcessRunner.ManagedProcess start(
            BimLwRestrictedContainerProcessRunner.ProcessLaunchRequest request
        ) throws IOException {
            ProcessBuilder builder = new ProcessBuilder(request.arguments());
            builder.environment().clear();
            builder.environment().putAll(request.environment());
            return new JvmManagedProcess(builder.start());
        }
    }

    private static final class JvmManagedProcess
        implements BimLwRestrictedContainerProcessRunner.ManagedProcess {

        private final Process process;
        private final CompletableFuture<Integer> exit;

        private JvmManagedProcess(Process process) {
            this.process = process;
            this.exit = process.onExit().thenApply(Process::exitValue);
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
            return exit;
        }

        @Override
        public void closeStdin() throws IOException {
            process.getOutputStream().close();
        }

        @Override
        public void killTree() {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
        }
    }
}
