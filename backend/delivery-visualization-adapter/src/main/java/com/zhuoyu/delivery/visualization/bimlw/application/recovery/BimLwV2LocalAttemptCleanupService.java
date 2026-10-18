package com.zhuoyu.delivery.visualization.bimlw.application.recovery;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2LocalAttemptCleanupPort;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/** Safely reaps worker-local attempt roots backed by durable cleanup claims. */
public final class BimLwV2LocalAttemptCleanupService {

    private static final Set<PosixFilePermission> PRIVATE_DIRECTORY = Set.of(
        PosixFilePermission.OWNER_READ,
        PosixFilePermission.OWNER_WRITE,
        PosixFilePermission.OWNER_EXECUTE
    );
    private static final Set<PosixFilePermission> READ_ONLY_MARKER = Set.of(
        PosixFilePermission.OWNER_READ
    );

    private final BimLwV2LocalAttemptCleanupRecoveryPort recovery;
    private final BimLwV2OrphanContainerRecoveryPort containerRecovery;
    private final Path attemptsRoot;
    private final long expectedOwnerUid;

    public BimLwV2LocalAttemptCleanupService(
        BimLwV2LocalAttemptCleanupRecoveryPort recovery,
        Path attemptsRoot,
        long expectedOwnerUid
    ) {
        this(
            recovery,
            attemptsRoot,
            expectedOwnerUid,
            (request, deletion) -> BimLwV2OrphanContainerRecoveryPort
                .RecoveryDecision.retry(
                    "BIM_LW_CONTAINER_RECOVERY_UNWIRED"
                )
        );
    }

    public BimLwV2LocalAttemptCleanupService(
        BimLwV2LocalAttemptCleanupRecoveryPort recovery,
        Path attemptsRoot,
        long expectedOwnerUid,
        BimLwV2OrphanContainerRecoveryPort containerRecovery
    ) {
        this.recovery = Objects.requireNonNull(recovery, "recovery");
        this.containerRecovery = Objects.requireNonNull(
            containerRecovery,
            "containerRecovery"
        );
        this.attemptsRoot = requireAttemptsRoot(attemptsRoot, expectedOwnerUid);
        if (expectedOwnerUid <= 0L) {
            throw new IllegalArgumentException(
                "local cleanup owner uid must be non-root"
            );
        }
        this.expectedOwnerUid = expectedOwnerUid;
    }

    public CleanupResult reap(int limit, long cleanupLeaseSeconds) {
        List<BimLwV2LocalAttemptCleanupRecoveryPort.ClaimedCleanup> claimed =
            recovery.claimReady(limit, cleanupLeaseSeconds);
        int completed = 0;
        int retried = 0;
        int blocked = 0;
        for (var cleanup : claimed) {
            try {
                cleanupOne(cleanup);
                recovery.complete(cleanup);
                completed++;
            } catch (BlockedCleanupException blockedFailure) {
                recovery.block(cleanup, blockedFailure.code());
                blocked++;
            } catch (RetryableCleanupException retryableFailure) {
                recovery.retry(cleanup, retryableFailure.code());
                retried++;
            } catch (IOException retryableFailure) {
                recovery.retry(cleanup, "BIM_LW_LOCAL_CLEANUP_IO_FAILED");
                retried++;
            }
        }
        return new CleanupResult(claimed.size(), completed, retried, blocked);
    }

    private void cleanupOne(
        BimLwV2LocalAttemptCleanupRecoveryPort.ClaimedCleanup cleanup
    ) throws IOException {
        String expectedName = "attempt-" + cleanup.jobId()
            + "-" + cleanup.attemptId();
        Path root = attemptsRoot.resolve(expectedName).normalize();
        if (!attemptsRoot.equals(root.getParent())
            || !expectedName.equals(root.getFileName().toString())) {
            throw blocked("BIM_LW_LOCAL_CLEANUP_SCOPE_INVALID");
        }
        Path quarantine = attemptsRoot.resolve(
            ".bim-lw-delete-" + expectedName + "-" + cleanup.markerNonceHash()
        ).normalize();
        if (!attemptsRoot.equals(quarantine.getParent())) {
            throw blocked("BIM_LW_LOCAL_CLEANUP_SCOPE_INVALID");
        }
        DeletionIdentity identity = prepareExactAttemptRoot(
            root,
            quarantine,
            cleanup.markerNonceHash()
        );
        requireContainerRecovery(
            root,
            cleanup.markerNonceHash(),
            () -> deleteExactAttemptRoot(
                root,
                quarantine,
                cleanup.markerNonceHash(),
                identity
            )
        );
    }

    private DeletionIdentity prepareExactAttemptRoot(
        Path root,
        Path quarantine,
        String markerNonceHash
    ) throws IOException {
        boolean rootPresent = Files.exists(root, LinkOption.NOFOLLOW_LINKS);
        boolean quarantinePresent = Files.exists(
            quarantine,
            LinkOption.NOFOLLOW_LINKS
        );
        if (rootPresent && quarantinePresent) {
            throw blocked("BIM_LW_LOCAL_CLEANUP_ROOT_AMBIGUOUS");
        }
        if (!rootPresent && !quarantinePresent) {
            return DeletionIdentity.missing();
        }
        Path deletionRoot = quarantinePresent ? quarantine : root;
        BasicFileAttributes rootBefore = requireExactRoot(deletionRoot);
        MarkerIdentity markerIdentity = readMarker(deletionRoot.resolve(
            BimLwV2LocalAttemptCleanupPort.MARKER_FILE_NAME
        ));
        if (!markerIdentity.hash().equals(markerNonceHash)) {
            throw blocked("BIM_LW_LOCAL_CLEANUP_MARKER_MISMATCH");
        }
        BasicFileAttributes rootAfter = Files.readAttributes(
            deletionRoot,
            BasicFileAttributes.class,
            LinkOption.NOFOLLOW_LINKS
        );
        if (!Objects.equals(rootBefore.fileKey(), rootAfter.fileKey())) {
            throw blocked("BIM_LW_LOCAL_CLEANUP_ROOT_CHANGED");
        }
        return new DeletionIdentity(
            deletionRoot,
            rootBefore.fileKey(),
            markerIdentity.fileKey()
        );
    }

    private void deleteExactAttemptRoot(
        Path root,
        Path quarantine,
        String markerNonceHash,
        DeletionIdentity expected
    ) throws IOException {
        if (expected.rootFileKey() == null) {
            if (
                Files.exists(root, LinkOption.NOFOLLOW_LINKS)
                    || Files.exists(quarantine, LinkOption.NOFOLLOW_LINKS)
            ) {
                throw new IOException("local cleanup root appeared");
            }
            return;
        }
        Path deletionRoot = expected.deletionRoot();
        try {
            BasicFileAttributes rootBefore = requireExactRoot(deletionRoot);
            if (!Objects.equals(
                expected.rootFileKey(),
                rootBefore.fileKey()
            )) {
                throw new IOException("local cleanup root changed");
            }
            Path marker = deletionRoot.resolve(
                BimLwV2LocalAttemptCleanupPort.MARKER_FILE_NAME
            );
            MarkerIdentity markerIdentity = readMarker(marker);
            if (
                !markerIdentity.hash().equals(markerNonceHash)
                    || !Objects.equals(
                        expected.markerFileKey(),
                        markerIdentity.fileKey()
                    )
            ) {
                throw new IOException("local cleanup marker changed");
            }
            BasicFileAttributes rootAfter = Files.readAttributes(
                deletionRoot,
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            if (!Objects.equals(
                rootBefore.fileKey(),
                rootAfter.fileKey()
            )) {
                throw new IOException("local cleanup root changed");
            }

            if (deletionRoot.equals(root)) {
                if (Files.exists(quarantine, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("local cleanup quarantine exists");
                }
                try {
                    Files.move(
                        root,
                        quarantine,
                        StandardCopyOption.ATOMIC_MOVE
                    );
                } catch (AtomicMoveNotSupportedException unsupported) {
                    throw new IOException(
                        "local cleanup atomic quarantine unavailable",
                        unsupported
                    );
                }
                forceDirectory(attemptsRoot);
                deletionRoot = quarantine;
            } else if (Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("local cleanup root reappeared");
            }

            BasicFileAttributes quarantineRoot = requireExactRoot(deletionRoot);
            MarkerIdentity quarantineMarker = readMarker(deletionRoot.resolve(
                BimLwV2LocalAttemptCleanupPort.MARKER_FILE_NAME
            ));
            if (
                !Objects.equals(
                    expected.rootFileKey(),
                    quarantineRoot.fileKey()
                )
                    || !Objects.equals(
                        expected.markerFileKey(),
                        quarantineMarker.fileKey()
                    )
                    || !markerNonceHash.equals(quarantineMarker.hash())
            ) {
                throw new IOException("local cleanup quarantine changed");
            }
        } catch (BlockedCleanupException changedDuringRecovery) {
            throw new IOException(
                "local cleanup identity changed during recovery",
                changedDuringRecovery
            );
        }
        deleteTree(deletionRoot);
        forceDirectory(attemptsRoot);
        if (Files.exists(deletionRoot, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("local cleanup root remains present");
        }
    }

    private BasicFileAttributes requireExactRoot(Path root)
        throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(
            root,
            BasicFileAttributes.class,
            LinkOption.NOFOLLOW_LINKS
        );
        if (
            attributes.isSymbolicLink()
                || !attributes.isDirectory()
                || attributes.fileKey() == null
                || ownerUid(root) != expectedOwnerUid
                || !Files.getPosixFilePermissions(
                    root,
                    LinkOption.NOFOLLOW_LINKS
                ).equals(PRIVATE_DIRECTORY)
        ) {
            throw blocked("BIM_LW_LOCAL_CLEANUP_ROOT_INVALID");
        }
        return attributes;
    }

    private void requireContainerRecovery(
        Path root,
        String markerNonceHash,
        BimLwV2OrphanContainerRecoveryPort.SafeDeletion deletion
    ) throws IOException {
        BimLwV2OrphanContainerRecoveryPort.RecoveryDecision decision;
        AtomicBoolean deletionInvoked = new AtomicBoolean();
        try {
            decision = Objects.requireNonNull(
                containerRecovery.recoverAndDelete(
                    new BimLwV2OrphanContainerRecoveryPort.RecoveryRequest(
                        root,
                        markerNonceHash
                    ),
                    () -> {
                        if (!deletionInvoked.compareAndSet(false, true)) {
                            throw new IOException(
                                "local cleanup deletion invoked more than once"
                            );
                        }
                        deletion.delete();
                    }
                ),
                "container recovery decision"
            );
        } catch (IOException deletionFailure) {
            throw deletionFailure;
        } catch (RuntimeException unavailableOrAmbiguous) {
            throw retry("BIM_LW_CONTAINER_RECOVERY_FAILED");
        }
        if (!decision.safeToDelete()) {
            if (
                decision.disposition()
                    == BimLwV2OrphanContainerRecoveryPort.Disposition.BLOCK
            ) {
                throw blocked(decision.failureCode());
            }
            throw retry(decision.failureCode());
        }
        if (!deletionInvoked.get()) {
            throw retry("BIM_LW_CONTAINER_RECOVERY_DELETE_NOT_INVOKED");
        }
    }

    private MarkerIdentity readMarker(Path marker) throws IOException {
        if (!Files.exists(marker, LinkOption.NOFOLLOW_LINKS)) {
            throw blocked("BIM_LW_LOCAL_CLEANUP_MARKER_INVALID");
        }
        BasicFileAttributes before = Files.readAttributes(
            marker,
            BasicFileAttributes.class,
            LinkOption.NOFOLLOW_LINKS
        );
        if (
            before.isSymbolicLink()
                || !before.isRegularFile()
                || before.fileKey() == null
                || before.size() != 64L
                || ownerUid(marker) != expectedOwnerUid
                || hardLinkCount(marker) != 1L
                || !Files.getPosixFilePermissions(
                    marker,
                    LinkOption.NOFOLLOW_LINKS
                ).equals(READ_ONLY_MARKER)
        ) {
            throw blocked("BIM_LW_LOCAL_CLEANUP_MARKER_INVALID");
        }
        byte[] content = Files.readAllBytes(marker);
        BasicFileAttributes after = Files.readAttributes(
            marker,
            BasicFileAttributes.class,
            LinkOption.NOFOLLOW_LINKS
        );
        if (
            content.length != 64
                || !Objects.equals(before.fileKey(), after.fileKey())
                || before.size() != after.size()
        ) {
            throw blocked("BIM_LW_LOCAL_CLEANUP_MARKER_CHANGED");
        }
        String nonce = new String(content, StandardCharsets.US_ASCII);
        if (!nonce.matches("[a-f0-9]{64}")) {
            throw blocked("BIM_LW_LOCAL_CLEANUP_MARKER_INVALID");
        }
        return new MarkerIdentity(sha256(content), before.fileKey());
    }

    private long ownerUid(Path path) throws IOException {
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

    private static Path requireAttemptsRoot(Path value, long expectedOwnerUid) {
        try {
            Path requested = Objects.requireNonNull(
                value,
                "attemptsRoot"
            ).toAbsolutePath().normalize();
            if (
                expectedOwnerUid <= 0L
                    || Files.isSymbolicLink(requested)
                    || !Files.isDirectory(
                        requested,
                        LinkOption.NOFOLLOW_LINKS
                    )
                    || ((Number) Files.getAttribute(
                        requested,
                        "unix:uid",
                        LinkOption.NOFOLLOW_LINKS
                    )).longValue() != expectedOwnerUid
                    || !Files.getPosixFilePermissions(
                        requested,
                        LinkOption.NOFOLLOW_LINKS
                    ).equals(PRIVATE_DIRECTORY)
            ) {
                throw new IllegalStateException("unsafe attempts root");
            }
            return requested.toRealPath(LinkOption.NOFOLLOW_LINKS);
        } catch (Exception failure) {
            throw new IllegalArgumentException(
                "local cleanup attempts root is invalid",
                failure
            );
        }
    }

    private static void deleteTree(Path root) throws IOException {
        Path marker = root.resolve(
            BimLwV2LocalAttemptCleanupPort.MARKER_FILE_NAME
        );
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                if (!path.equals(root) && !path.equals(marker)) {
                    Files.deleteIfExists(path);
                }
            }
        }
        Files.deleteIfExists(marker);
        Files.deleteIfExists(root);
    }

    private static void forceDirectory(Path directory) throws IOException {
        try (FileChannel channel = FileChannel.open(
            directory,
            StandardOpenOption.READ,
            LinkOption.NOFOLLOW_LINKS
        )) {
            channel.force(true);
        }
    }

    private static String sha256(byte[] value) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(value)
            );
        } catch (Exception impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static BlockedCleanupException blocked(String code) {
        return new BlockedCleanupException(code);
    }

    private static RetryableCleanupException retry(String code) {
        return new RetryableCleanupException(code);
    }

    public record CleanupResult(
        int claimed,
        int completed,
        int retried,
        int blocked
    ) {
        public CleanupResult {
            if (
                claimed < 0
                    || completed < 0
                    || retried < 0
                    || blocked < 0
                    || completed + retried + blocked != claimed
            ) {
                throw new IllegalArgumentException(
                    "local cleanup result counts are invalid"
                );
            }
        }
    }

    private record MarkerIdentity(String hash, Object fileKey) {}

    private record DeletionIdentity(
        Path deletionRoot,
        Object rootFileKey,
        Object markerFileKey
    ) {
        private static DeletionIdentity missing() {
            return new DeletionIdentity(null, null, null);
        }
    }

    private static final class BlockedCleanupException
        extends RuntimeException {
        private final String code;

        private BlockedCleanupException(String code) {
            super("BIM-LW local cleanup validation failed");
            this.code = code;
        }

        private String code() {
            return code;
        }
    }

    private static final class RetryableCleanupException
        extends RuntimeException {
        private final String code;

        private RetryableCleanupException(String code) {
            super("BIM-LW local container recovery must retry");
            this.code = code;
        }

        private String code() {
            return code;
        }
    }
}
