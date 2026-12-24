package com.zhuoyu.delivery.visualization.bimlw.source;

import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrant;
import com.zhuoyu.delivery.datasteward.storage.port.ObjectificationReadPort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2LocalAttemptCleanupPort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2LocalAttemptLaunchFence;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2LocalAttemptRecoveryContract;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwLiveProgressTracker;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Creates one private, immutable source snapshot for a single conversion attempt.
 *
 * <p>The materializer never receives a bucket or object key. Every chunk is read
 * through the project-scoped {@link ObjectificationReadPort} and is re-bound to
 * the exact object version and checksum.</p>
 */
public final class BimSourceMaterializer {

    public static final long MAX_SOURCE_BYTES = 1024L * 1024L * 1024L;
    public static final long MAX_RANGE_BYTES = 64L * 1024L * 1024L;
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final String CONTAINER_RECOVERY_PREFIX =
        ".bim-lw-container-recovery-";
    private static final String CONTAINER_RECOVERY_ARMED =
        CONTAINER_RECOVERY_PREFIX + "armed.v1";
    private static final String CONTAINER_RECOVERY_QUIESCENT =
        CONTAINER_RECOVERY_PREFIX + "quiescent.v1";
    private static final String CONTAINER_RECOVERY_PRELAUNCH =
        BimLwV2LocalAttemptRecoveryContract.PRELAUNCH_FILE_NAME;
    private static final String DELETE_QUARANTINE_PREFIX =
        ".bim-lw-delete-";
    private static final SecureRandom CLEANUP_NONCE_RANDOM = new SecureRandom();
    private static final Duration LAUNCH_FENCE_TIMEOUT = Duration.ofSeconds(5);
    private static final byte[] IFC_HEADER =
        "ISO-10303-21".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] RVT_HEADER = new byte[] {
        (byte) 0xd0, (byte) 0xcf, 0x11, (byte) 0xe0,
        (byte) 0xa1, (byte) 0xb1, 0x1a, (byte) 0xe1
    };

    private final ObjectificationReadPort sourcePort;
    private final long rangeBytes;
    private final AttemptCleanup cleanup;

    public BimSourceMaterializer(ObjectificationReadPort sourcePort) {
        this(
            sourcePort,
            MAX_RANGE_BYTES,
            BimSourceMaterializer::deleteTree
        );
    }

    BimSourceMaterializer(ObjectificationReadPort sourcePort, long rangeBytes) {
        this(
            sourcePort,
            rangeBytes,
            BimSourceMaterializer::deleteTree
        );
    }

    BimSourceMaterializer(
        ObjectificationReadPort sourcePort,
        long rangeBytes,
        AttemptCleanup cleanup
    ) {
        this.sourcePort = Objects.requireNonNull(sourcePort, "sourcePort");
        if (rangeBytes <= 0 || rangeBytes > MAX_RANGE_BYTES) {
            throw new IllegalArgumentException("rangeBytes must be between 1 and 64 MiB");
        }
        this.rangeBytes = rangeBytes;
        this.cleanup = Objects.requireNonNull(cleanup, "cleanup");
    }

    MaterializedSource materialize(
        ExactSourceGrant grant,
        Path newAttemptRoot
    ) {
        return materialize(
            grant,
            newAttemptRoot,
            () -> {},
            newCleanupMarkerNonce()
        );
    }

    /**
     * Materializes one exact source while rechecking attempt ownership around
     * every external Range boundary.
     *
     * <p>The checkpoint must throw a safe {@link BimSourceMaterializationException}
     * when ownership is lost. The partially written private attempt is then
     * removed before that stable failure is returned to the executor.</p>
     */
    public MaterializedSource materialize(
        ExactSourceGrant grant,
        Path newAttemptRoot,
        OwnershipCheckpoint ownershipCheckpoint
    ) {
        return materialize(
            grant,
            newAttemptRoot,
            ownershipCheckpoint,
            newCleanupMarkerNonce()
        );
    }

    public MaterializedSource materialize(
        ExactSourceGrant grant,
        Path newAttemptRoot,
        OwnershipCheckpoint ownershipCheckpoint,
        String cleanupMarkerNonce
    ) {
        ExactSourceGrant safe = Objects.requireNonNull(grant, "grant");
        Objects.requireNonNull(newAttemptRoot, "newAttemptRoot");
        OwnershipCheckpoint checkpoint = Objects.requireNonNull(
            ownershipCheckpoint,
            "ownershipCheckpoint"
        );
        String markerNonce = normalizeCleanupMarkerNonce(cleanupMarkerNonce);
        if (safe.sizeBytes() > MAX_SOURCE_BYTES) {
            throw failure(
                "BIM_SOURCE_TOO_LARGE",
                "模型源文件超过转换大小限制"
            );
        }
        Path normalizedRoot = newAttemptRoot.toAbsolutePath().normalize();
        boolean rootCreated = false;
        try {
            createPrivateDirectory(normalizedRoot);
            rootCreated = true;
            createCleanupMarker(normalizedRoot, markerNonce);
            String markerHash = createPrelaunchEvidence(
                normalizedRoot,
                markerNonce
            );
            initializeLaunchFence(normalizedRoot, markerHash);
            Path inputDirectory = createPrivateDirectory(
                normalizedRoot.resolve("input")
            );

            checkpoint.assertOwned();
            ObjectificationReadPort.ObjectifiedSource described =
                sourcePort.describe(safe);
            requireExactIdentity(safe, described);
            checkpoint.assertOwned();

            String extension = safe.sourceFormat().toLowerCase(Locale.ROOT);
            Path temporary = inputDirectory.resolve(".source." + extension + ".part");
            Path target = inputDirectory.resolve("source." + extension);
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long written = writeRanges(
                safe,
                described,
                temporary,
                digest,
                checkpoint
            );
            if (written != safe.sizeBytes()) {
                throw failure(
                    "BIM_SOURCE_SIZE_MISMATCH",
                    "模型源文件大小校验失败"
                );
            }
            String checksum = HexFormat.of().formatHex(digest.digest());
            if (!checksum.equals(safe.checksum())) {
                throw failure(
                    "BIM_SOURCE_CHECKSUM_MISMATCH",
                    "模型源文件校验失败"
                );
            }
            checkpoint.assertOwned();
            requireFormatHeader(temporary, safe.sourceFormat());
            moveAtomically(temporary, target);
            if (Files.isSymbolicLink(target)
                || !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)
                || Files.size(target) != safe.sizeBytes()) {
                throw failure(
                    "BIM_SOURCE_SNAPSHOT_INVALID",
                    "模型源文件私有快照无效"
                );
            }
            makePrivateSourceReadOnly(target);
            requirePrivateSourcePermissions(target);
            LocalSourceIdentity localSourceIdentity = captureLocalIdentity(
                target,
                safe
            );
            checkpoint.assertOwned();
            return new MaterializedSource(
                normalizedRoot,
                target,
                described,
                localSourceIdentity,
                cleanup
            );
        } catch (BimSourceMaterializationException exception) {
            if (rootCreated) {
                attachCleanupFailure(exception, normalizedRoot);
            }
            throw exception;
        } catch (FileAlreadyExistsException exception) {
            if (rootCreated) {
                BimSourceMaterializationException failure =
                    new BimSourceMaterializationException(
                        "BIM_SOURCE_READ_FAILED",
                        "模型源文件读取失败",
                        exception
                    );
                attachCleanupFailure(failure, normalizedRoot);
                throw failure;
            }
            throw new BimSourceMaterializationException(
                "BIM_SOURCE_ATTEMPT_EXISTS",
                "模型转换任务目录已存在",
                exception
            );
        } catch (Exception exception) {
            BimSourceMaterializationException failure =
                new BimSourceMaterializationException(
                    "BIM_SOURCE_READ_FAILED",
                    "模型源文件读取失败",
                    exception
                );
            if (rootCreated) {
                attachCleanupFailure(failure, normalizedRoot);
            }
            throw failure;
        }
    }

    private long writeRanges(
        ExactSourceGrant grant,
        ObjectificationReadPort.ObjectifiedSource described,
        Path temporary,
        MessageDigest digest,
        OwnershipCheckpoint ownershipCheckpoint
    ) throws IOException {
        long written = 0L;
        createPrivateFile(temporary);
        try (OutputStream output = Files.newOutputStream(
            temporary,
            StandardOpenOption.WRITE
        )) {
            BimLwLiveProgressTracker.reportCurrentJobMaterializing(0L, described.sizeBytes());
            while (written < described.sizeBytes()) {
                ownershipCheckpoint.assertOwned();
                long expectedLength = Math.min(
                    rangeBytes,
                    described.sizeBytes() - written
                );
                ObjectificationReadPort.ObjectRange range = sourcePort.openRange(
                    grant,
                    written,
                    expectedLength
                );
                try {
                    requireExactRange(described, range, written, expectedLength);
                    copyExactly(range.inputStream(), output, digest, expectedLength);
                } finally {
                    closeRange(range);
                }
                ownershipCheckpoint.assertOwned();
                written += expectedLength;
                BimLwLiveProgressTracker.reportCurrentJobMaterializing(written, described.sizeBytes());
            }
        }
        return written;
    }

    private static void closeRange(ObjectificationReadPort.ObjectRange range)
        throws IOException {
        if (range == null) {
            return;
        }
        try {
            range.close();
        } catch (IOException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IOException("failed to close object range", exception);
        }
    }

    private void requireExactIdentity(
        ExactSourceGrant grant,
        ObjectificationReadPort.ObjectifiedSource actual
    ) {
        if (actual == null
            || actual.projectId() != grant.projectId()
            || actual.fileId() != grant.fileId()
            || actual.revisionId() != grant.revisionId()
            || actual.sourceRevisionObjectId()
                != grant.sourceRevisionObjectId()
            || actual.sourceObjectVersionId()
                != grant.sourceObjectVersionId()
            || actual.sourceStorageObjectId() != grant.storageObjectId()
            || !grant.physicalObjectVersionId().equals(
                actual.sourcePhysicalObjectVersionId()
            )
            || !grant.checksum().equals(normalizeChecksum(actual.checksum()))
            || actual.sizeBytes() != grant.sizeBytes()
            || !grant.mimeType().equals(normalizeMimeType(actual.contentType()))
            || !grant.sourceFormat().equals(
                normalizeFormat(actual.sourceFormat())
            )) {
            throw failure(
                "BIM_SOURCE_IDENTITY_MISMATCH",
                "模型源文件身份已变化"
            );
        }
    }

    private void requireExactRange(
        ObjectificationReadPort.ObjectifiedSource source,
        ObjectificationReadPort.ObjectRange range,
        long offset,
        long length
    ) {
        if (range == null
            || range.projectId() != source.projectId()
            || range.fileId() != source.fileId()
            || range.revisionId() != source.revisionId()
            || range.sourceRevisionObjectId()
                != source.sourceRevisionObjectId()
            || range.sourceObjectVersionId()
                != source.sourceObjectVersionId()
            || range.sourceStorageObjectId()
                != source.sourceStorageObjectId()
            || !source.sourcePhysicalObjectVersionId().equals(
                range.sourcePhysicalObjectVersionId()
            )
            || range.totalSizeBytes() != source.sizeBytes()
            || range.offset() != offset
            || range.length() != length
            || !source.checksum().equals(normalizeChecksum(range.checksum()))
            || !normalizeMimeType(source.contentType()).equals(
                normalizeMimeType(range.contentType())
            )
            || !normalizeFormat(source.sourceFormat()).equals(
                normalizeFormat(range.sourceFormat())
            )) {
            throw failure(
                "BIM_SOURCE_RANGE_MISMATCH",
                "模型源文件分段身份校验失败"
            );
        }
    }

    private static void copyExactly(
        InputStream input,
        OutputStream output,
        MessageDigest digest,
        long expectedLength
    ) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        long remaining = expectedLength;
        while (remaining > 0) {
            int read = input.read(buffer, 0, (int) Math.min(buffer.length, remaining));
            if (read < 0) {
                throw failure(
                    "BIM_SOURCE_RANGE_TRUNCATED",
                    "模型源文件分段读取不完整"
                );
            }
            output.write(buffer, 0, read);
            digest.update(buffer, 0, read);
            remaining -= read;
        }
        if (input.read() != -1) {
            throw failure(
                "BIM_SOURCE_RANGE_OVERRUN",
                "模型源文件分段长度异常"
            );
        }
    }

    private static void requireFormatHeader(Path path, String sourceFormat)
        throws IOException {
        byte[] expected = switch (sourceFormat) {
            case "IFC" -> IFC_HEADER;
            case "RVT" -> RVT_HEADER;
            default -> throw new IllegalStateException("unsupported format");
        };
        byte[] actual = new byte[expected.length];
        try (InputStream input = Files.newInputStream(path)) {
            if (input.readNBytes(actual, 0, actual.length) != actual.length
                || !java.util.Arrays.equals(actual, expected)) {
                throw failure(
                    "BIM_SOURCE_HEADER_INVALID",
                    "模型源文件格式校验失败"
                );
            }
        }
    }

    private static LocalSourceIdentity captureLocalIdentity(
        Path target,
        ExactSourceGrant grant
    ) throws Exception {
        BasicFileAttributes before = Files.readAttributes(
            target,
            BasicFileAttributes.class,
            LinkOption.NOFOLLOW_LINKS
        );
        Object fileKey = before.fileKey();
        if (
            before.isSymbolicLink()
                || !before.isRegularFile()
                || fileKey == null
                || before.size() != grant.sizeBytes()
        ) {
            throw failure(
                "BIM_SOURCE_SNAPSHOT_INVALID",
                "模型源文件私有快照无效"
            );
        }
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        long readBytes = 0L;
        try (InputStream input = Files.newInputStream(
            target,
            StandardOpenOption.READ,
            LinkOption.NOFOLLOW_LINKS
        )) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = input.read(buffer)) != -1) {
                readBytes = Math.addExact(readBytes, read);
                if (readBytes > grant.sizeBytes()) {
                    throw failure(
                        "BIM_SOURCE_SNAPSHOT_INVALID",
                        "模型源文件私有快照无效"
                    );
                }
                digest.update(buffer, 0, read);
            }
        }
        BasicFileAttributes after = Files.readAttributes(
            target,
            BasicFileAttributes.class,
            LinkOption.NOFOLLOW_LINKS
        );
        String checksum = HexFormat.of().formatHex(digest.digest());
        if (
            after.isSymbolicLink()
                || !after.isRegularFile()
                || !Objects.equals(fileKey, after.fileKey())
                || before.size() != after.size()
                || readBytes != grant.sizeBytes()
                || !grant.checksum().equals(checksum)
        ) {
            throw failure(
                "BIM_SOURCE_SNAPSHOT_INVALID",
                "模型源文件私有快照无效"
            );
        }
        return new LocalSourceIdentity(
            fileKey.toString(),
            readBytes,
            checksum
        );
    }

    private static void moveAtomically(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException exception) {
            Files.move(source, target);
        }
    }

    private static BimSourceMaterializationException failure(
        String code,
        String message
    ) {
        return new BimSourceMaterializationException(code, message);
    }

    private static String normalizeChecksum(String checksum) {
        if (checksum == null) {
            return "";
        }
        String normalized = checksum.trim().toLowerCase(Locale.ROOT);
        if (normalized.startsWith("sha256:")) {
            normalized = normalized.substring("sha256:".length());
        }
        return normalized;
    }

    private static String normalizeFormat(String format) {
        return format == null ? "" : format.trim().toUpperCase(Locale.ROOT);
    }

    private static String normalizeMimeType(String mimeType) {
        if (mimeType == null) {
            return "";
        }
        String normalized = mimeType.trim().toLowerCase(Locale.ROOT);
        int parameters = normalized.indexOf(';');
        return parameters < 0
            ? normalized
            : normalized.substring(0, parameters).trim();
    }

    private void attachCleanupFailure(
        BimSourceMaterializationException primary,
        Path root
    ) {
        try {
            cleanup.delete(root);
        } catch (Exception cleanupFailure) {
            primary.addSuppressed(cleanupFailure(cleanupFailure));
        }
    }

    private static BimSourceMaterializationException cleanupFailure(
        Throwable cause
    ) {
        return new BimSourceMaterializationException(
            "BIM_SOURCE_CLEANUP_FAILED",
            "模型转换临时文件清理失败",
            cause
        );
    }

    private static final Set<PosixFilePermission> PRIVATE_DIRECTORY_PERMISSIONS =
        Set.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE,
            PosixFilePermission.OWNER_EXECUTE
        );
    private static final Set<PosixFilePermission> PRIVATE_STAGING_PERMISSIONS =
        Set.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE
        );
    private static final Set<PosixFilePermission> PRIVATE_SOURCE_PERMISSIONS =
        Set.of(PosixFilePermission.OWNER_READ);

    private static Path createPrivateDirectory(Path path) throws IOException {
        FileAttribute<?>[] attributes = posixAttributes(
            path,
            PRIVATE_DIRECTORY_PERMISSIONS
        );
        return Files.createDirectory(path, attributes);
    }

    private static void createPrivateFile(Path path) throws IOException {
        FileAttribute<?>[] attributes = posixAttributes(
            path,
            PRIVATE_STAGING_PERMISSIONS
        );
        Files.createFile(path, attributes);
    }

    private static void makePrivateSourceReadOnly(Path path)
        throws IOException {
        if (!Files.getFileStore(path).supportsFileAttributeView("posix")) {
            return;
        }
        PosixFileAttributeView view = Files.getFileAttributeView(
            path,
            PosixFileAttributeView.class,
            LinkOption.NOFOLLOW_LINKS
        );
        if (view == null) {
            throw failure(
                "BIM_SOURCE_PRIVATE_PERMISSION_FAILED",
                "模型源文件私有权限校验失败"
            );
        }
        view.setPermissions(PRIVATE_SOURCE_PERMISSIONS);
    }

    private static void createCleanupMarker(Path attemptRoot, String nonce)
        throws IOException {
        Path marker = attemptRoot.resolve(
            BimLwV2LocalAttemptCleanupPort.MARKER_FILE_NAME
        );
        createPrivateFile(marker);
        byte[] encoded = nonce.getBytes(StandardCharsets.US_ASCII);
        try (FileChannel channel = FileChannel.open(
            marker,
            StandardOpenOption.WRITE,
            LinkOption.NOFOLLOW_LINKS
        )) {
            ByteBuffer content = ByteBuffer.wrap(encoded);
            while (content.hasRemaining()) {
                channel.write(content);
            }
            channel.force(true);
        }
        makePrivateSourceReadOnly(marker);
        requirePrivateSourcePermissions(marker);
    }

    private static String createPrelaunchEvidence(
        Path attemptRoot,
        String markerNonce
    ) throws IOException {
        byte[] marker = markerNonce.getBytes(StandardCharsets.US_ASCII);
        String markerHash = "sha256:" + sha256Hex(marker);
        byte[] content = BimLwV2LocalAttemptRecoveryContract.prelaunchBytes(
            markerHash
        );
        Path prelaunch = attemptRoot.resolve(
            BimLwV2LocalAttemptRecoveryContract.PRELAUNCH_FILE_NAME
        );
        createPrivateFile(prelaunch);
        try (FileChannel channel = FileChannel.open(
            prelaunch,
            StandardOpenOption.WRITE,
            LinkOption.NOFOLLOW_LINKS
        )) {
            ByteBuffer pending = ByteBuffer.wrap(content);
            while (pending.hasRemaining()) channel.write(pending);
            channel.force(true);
        }
        makePrivateSourceReadOnly(prelaunch);
        requirePrivateSourcePermissions(prelaunch);
        byte[] persisted = readStrictPrivateEvidence(
            attemptRoot,
            prelaunch,
            content.length
        );
        if (!MessageDigest.isEqual(content, persisted)) {
            throw new IOException("prelaunch evidence is invalid");
        }
        forceDirectory(attemptRoot);
        return markerHash;
    }

    private static void initializeLaunchFence(
        Path attemptRoot,
        String markerHash
    ) throws IOException {
        long ownerUid = ((Number) Files.getAttribute(
            attemptRoot,
            "unix:uid",
            LinkOption.NOFOLLOW_LINKS
        )).longValue();
        new BimLwV2LocalAttemptLaunchFence(
            ownerUid,
            LAUNCH_FENCE_TIMEOUT
        ).initialize(attemptRoot, markerHash);
    }

    private static void forceDirectory(Path root) throws IOException {
        try (FileChannel directory = FileChannel.open(
            root,
            StandardOpenOption.READ,
            LinkOption.NOFOLLOW_LINKS
        )) {
            directory.force(true);
        }
    }

    private static String newCleanupMarkerNonce() {
        byte[] nonce = new byte[32];
        CLEANUP_NONCE_RANDOM.nextBytes(nonce);
        return HexFormat.of().formatHex(nonce);
    }

    private static String normalizeCleanupMarkerNonce(String value) {
        String nonce = Objects.requireNonNull(
            value,
            "cleanupMarkerNonce"
        ).trim().toLowerCase(Locale.ROOT);
        if (!SHA256.matcher(nonce).matches()) {
            throw new IllegalArgumentException(
                "cleanup marker nonce must be 64 lowercase hex characters"
            );
        }
        return nonce;
    }

    private static FileAttribute<?>[] posixAttributes(
        Path path,
        Set<PosixFilePermission> permissions
    ) throws IOException {
        Path parent = path.toAbsolutePath().normalize().getParent();
        if (parent != null
            && Files.getFileStore(parent).supportsFileAttributeView("posix")) {
            return new FileAttribute<?>[] {
                PosixFilePermissions.asFileAttribute(permissions)
            };
        }
        // Non-POSIX candidate nodes enforce equivalent private ACLs in the
        // platform-owned bridge before this materializer is enabled.
        return new FileAttribute<?>[0];
    }

    private static void requirePrivateSourcePermissions(Path path)
        throws IOException {
        if (!Files.getFileStore(path).supportsFileAttributeView("posix")) {
            return;
        }
        Set<PosixFilePermission> actual = Files.getPosixFilePermissions(
            path,
            LinkOption.NOFOLLOW_LINKS
        );
        if (!actual.equals(PRIVATE_SOURCE_PERMISSIONS)) {
            throw failure(
                "BIM_SOURCE_PRIVATE_PERMISSION_FAILED",
                "模型源文件私有权限校验失败"
            );
        }
    }

    private static void deleteTree(Path root) throws IOException {
        if (root == null) return;
        Path originalRoot = root.toAbsolutePath().normalize();
        Path deletionRoot = Files.exists(
            originalRoot,
            LinkOption.NOFOLLOW_LINKS
        ) ? originalRoot : findDeleteQuarantine(originalRoot);
        if (deletionRoot == null) return;
        if (Files.isSymbolicLink(deletionRoot)) {
            throw new IOException("container recovery root is invalid");
        }
        boolean alreadyQuarantined = !deletionRoot.equals(originalRoot);
        Path prelaunch = deletionRoot.resolve(CONTAINER_RECOVERY_PRELAUNCH);
        if (
            !alreadyQuarantined
                && !Files.exists(prelaunch, LinkOption.NOFOLLOW_LINKS)
        ) {
            if (hasContainerStartupEvidence(deletionRoot)) {
                throw new IOException(
                    "container prelaunch proof is missing while startup evidence remains"
                );
            }
            deleteTreeContents(deletionRoot);
            return;
        }
        String markerHash = readCleanupMarkerHash(deletionRoot);
        long ownerUid = ((Number) Files.getAttribute(
            deletionRoot,
            "unix:uid",
            LinkOption.NOFOLLOW_LINKS
        )).longValue();
        BimLwV2LocalAttemptLaunchFence fence =
            new BimLwV2LocalAttemptLaunchFence(
                ownerUid,
                LAUNCH_FENCE_TIMEOUT
            );
        try (BimLwV2LocalAttemptLaunchFence.Lease lease =
            fence.acquireForRecovery(originalRoot, markerHash)) {
            if (alreadyQuarantined) {
                if (
                    lease.state()
                        != BimLwV2LocalAttemptLaunchFence.State.DELETING
                ) {
                    throw new IOException(
                        "container deletion quarantine is not committed"
                    );
                }
            } else {
                if (
                    lease.state()
                        == BimLwV2LocalAttemptLaunchFence.State.LAUNCHING
                        || lease.state()
                            == BimLwV2LocalAttemptLaunchFence.State.VISIBLE
                        || lease.state()
                            == BimLwV2LocalAttemptLaunchFence.State.DELETING
                ) {
                    throw new IOException(
                        "container launch is not quiescent"
                    );
                }
                requireContainerRecoveryQuiescent(originalRoot);
                lease.revalidateRoot();
                LocalDeletionIdentity identity = captureDeletionIdentity(
                    originalRoot,
                    markerHash
                );
                lease.markDeleting();
                Path quarantine = deleteQuarantinePath(
                    originalRoot,
                    markerHash
                );
                try {
                    Files.move(
                        originalRoot,
                        quarantine,
                        StandardCopyOption.ATOMIC_MOVE
                    );
                } catch (AtomicMoveNotSupportedException unsupported) {
                    throw new IOException(
                        "atomic cleanup quarantine is unavailable",
                        unsupported
                    );
                }
                forceDirectory(originalRoot.getParent());
                requireDeletionIdentity(quarantine, markerHash, identity);
                deletionRoot = quarantine;
            }
            deleteTreeContents(deletionRoot);
            forceDirectory(originalRoot.getParent());
        }
    }

    private static Path findDeleteQuarantine(Path originalRoot)
        throws IOException {
        Path parent = originalRoot.getParent();
        if (parent == null || !Files.isDirectory(parent)) return null;
        String prefix = DELETE_QUARANTINE_PREFIX
            + originalRoot.getFileName() + "-";
        Path found = null;
        try (var entries = Files.newDirectoryStream(parent, prefix + "*")) {
            for (Path entry : entries) {
                String suffix = entry.getFileName().toString().substring(
                    prefix.length()
                );
                if (!SHA256.matcher(suffix).matches()) continue;
                if (found != null) {
                    throw new IOException(
                        "multiple cleanup quarantines are ambiguous"
                    );
                }
                found = entry.toAbsolutePath().normalize();
            }
        }
        return found;
    }

    private static Path deleteQuarantinePath(
        Path originalRoot,
        String markerHash
    ) throws IOException {
        String hash = markerHash.startsWith("sha256:")
            ? markerHash.substring("sha256:".length())
            : markerHash;
        if (!SHA256.matcher(hash).matches()) {
            throw new IOException("cleanup marker hash is invalid");
        }
        return originalRoot.getParent().resolve(
            DELETE_QUARANTINE_PREFIX + originalRoot.getFileName() + "-" + hash
        );
    }

    private static LocalDeletionIdentity captureDeletionIdentity(
        Path root,
        String markerHash
    ) throws IOException {
        BasicFileAttributes rootAttributes = Files.readAttributes(
            root,
            BasicFileAttributes.class,
            LinkOption.NOFOLLOW_LINKS
        );
        Path marker = root.resolve(
            BimLwV2LocalAttemptCleanupPort.MARKER_FILE_NAME
        );
        BasicFileAttributes markerAttributes = Files.readAttributes(
            marker,
            BasicFileAttributes.class,
            LinkOption.NOFOLLOW_LINKS
        );
        if (
            rootAttributes.fileKey() == null
                || markerAttributes.fileKey() == null
                || !markerHash.equals(readCleanupMarkerHash(root))
        ) {
            throw new IOException("cleanup identity is invalid");
        }
        return new LocalDeletionIdentity(
            rootAttributes.fileKey(),
            markerAttributes.fileKey()
        );
    }

    private static void requireDeletionIdentity(
        Path root,
        String markerHash,
        LocalDeletionIdentity expected
    ) throws IOException {
        LocalDeletionIdentity actual = captureDeletionIdentity(root, markerHash);
        if (!actual.equals(expected)) {
            throw new IOException("cleanup quarantine identity changed");
        }
    }

    private static boolean hasContainerStartupEvidence(Path root)
        throws IOException {
        try (var entries = Files.newDirectoryStream(root)) {
            for (Path entry : entries) {
                String name = entry.getFileName().toString();
                if (
                    name.startsWith(CONTAINER_RECOVERY_PREFIX)
                        || (name.startsWith(".") && name.endsWith(".cid"))
                ) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void deleteTreeContents(Path root) throws IOException {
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

    private record LocalDeletionIdentity(
        Object rootFileKey,
        Object markerFileKey
    ) {}

    private static String readCleanupMarkerHash(Path root) throws IOException {
        byte[] marker = readStrictPrivateEvidence(
            root,
            root.resolve(BimLwV2LocalAttemptCleanupPort.MARKER_FILE_NAME),
            64
        );
        String markerNonce = new String(marker, StandardCharsets.US_ASCII);
        if (!SHA256.matcher(markerNonce).matches()) {
            throw new IOException("container recovery marker is invalid");
        }
        return "sha256:" + sha256Hex(marker);
    }

    /**
     * Never removes the only durable evidence for a container which may have
     * survived a runtime failure. An armed attempt is deletable only after the
     * runner has invalidated every role descriptor and written an exact,
     * marker-bound quiescent proof.
     */
    private static void requireContainerRecoveryQuiescent(Path root)
        throws IOException {
        Path armed = root.resolve(CONTAINER_RECOVERY_ARMED);
        boolean recoveryEvidencePresent = false;
        try (var entries = Files.newDirectoryStream(root)) {
            for (Path entry : entries) {
                if (entry.getFileName().toString().startsWith(
                    CONTAINER_RECOVERY_PREFIX
                )) {
                    recoveryEvidencePresent = true;
                    break;
                }
            }
        }
        if (!recoveryEvidencePresent) {
            return;
        }
        Path canonicalRoot = root.toRealPath(LinkOption.NOFOLLOW_LINKS);
        if (
            !canonicalRoot.equals(root.toAbsolutePath().normalize())
                || Files.isSymbolicLink(root)
                || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)
        ) {
            throw new IOException("container recovery root is invalid");
        }
        byte[] marker = readStrictPrivateEvidence(
            canonicalRoot,
            canonicalRoot.resolve(
                BimLwV2LocalAttemptCleanupPort.MARKER_FILE_NAME
            ),
            64
        );
        String markerNonce = new String(marker, StandardCharsets.US_ASCII);
        if (!SHA256.matcher(markerNonce).matches()) {
            throw new IOException("container recovery marker is invalid");
        }
        String markerHash = "sha256:" + sha256Hex(marker);
        byte[] expectedPrelaunch =
            BimLwV2LocalAttemptRecoveryContract.prelaunchBytes(markerHash);
        byte[] actualPrelaunch = readStrictPrivateEvidence(
            canonicalRoot,
            canonicalRoot.resolve(CONTAINER_RECOVERY_PRELAUNCH),
            expectedPrelaunch.length
        );
        if (!MessageDigest.isEqual(expectedPrelaunch, actualPrelaunch)) {
            throw new IOException("container prelaunch proof is invalid");
        }
        if (!Files.exists(armed, LinkOption.NOFOLLOW_LINKS)) {
            try (var entries = Files.newDirectoryStream(canonicalRoot)) {
                for (Path entry : entries) {
                    String name = entry.getFileName().toString();
                    if (
                        name.startsWith(CONTAINER_RECOVERY_PREFIX)
                            && !name.equals(CONTAINER_RECOVERY_PRELAUNCH)
                    ) {
                        throw new IOException(
                            "container recovery contract is incomplete"
                        );
                    }
                    if (name.startsWith(".") && name.endsWith(".cid")) {
                        throw new IOException(
                            "container recovery cid remains active"
                        );
                    }
                }
            }
            return;
        }
        byte[] expectedArmed = (
            "bim-lw-container-recovery-armed-v1\n"
                + "cleanup-marker-hash=" + markerHash + "\n"
        ).getBytes(StandardCharsets.US_ASCII);
        byte[] actualArmed = readStrictPrivateEvidence(
            canonicalRoot,
            canonicalRoot.resolve(CONTAINER_RECOVERY_ARMED),
            expectedArmed.length
        );
        if (!MessageDigest.isEqual(expectedArmed, actualArmed)) {
            throw new IOException("container recovery contract is invalid");
        }
        try (var entries = Files.newDirectoryStream(canonicalRoot)) {
            for (Path entry : entries) {
                String name = entry.getFileName().toString();
                if (
                    name.startsWith(CONTAINER_RECOVERY_PREFIX)
                        && !name.equals(CONTAINER_RECOVERY_ARMED)
                        && !name.equals(CONTAINER_RECOVERY_QUIESCENT)
                        && !name.equals(CONTAINER_RECOVERY_PRELAUNCH)
                ) {
                    throw new IOException(
                        "container recovery evidence remains active"
                    );
                }
            }
        }
        byte[] expectedQuiescent = (
            "bim-lw-container-recovery-quiescent-v1\n"
                + "cleanup-marker-hash=" + markerHash + "\n"
        ).getBytes(StandardCharsets.US_ASCII);
        byte[] actualQuiescent = readStrictPrivateEvidence(
            canonicalRoot,
            canonicalRoot.resolve(CONTAINER_RECOVERY_QUIESCENT),
            expectedQuiescent.length
        );
        if (!MessageDigest.isEqual(expectedQuiescent, actualQuiescent)) {
            throw new IOException("container recovery proof is invalid");
        }
    }

    private static byte[] readStrictPrivateEvidence(
        Path root,
        Path path,
        long expectedSize
    ) throws IOException {
        if (!path.normalize().getParent().equals(root)) {
            throw new IOException("container recovery evidence escaped root");
        }
        BasicFileAttributes before = Files.readAttributes(
            path,
            BasicFileAttributes.class,
            LinkOption.NOFOLLOW_LINKS
        );
        long owner = ((Number) Files.getAttribute(
            path,
            "unix:uid",
            LinkOption.NOFOLLOW_LINKS
        )).longValue();
        long rootOwner = ((Number) Files.getAttribute(
            root,
            "unix:uid",
            LinkOption.NOFOLLOW_LINKS
        )).longValue();
        long links = ((Number) Files.getAttribute(
            path,
            "unix:nlink",
            LinkOption.NOFOLLOW_LINKS
        )).longValue();
        if (
            before.isSymbolicLink()
                || !before.isRegularFile()
                || before.fileKey() == null
                || before.size() != expectedSize
                || owner != rootOwner
                || links != 1L
                || !Files.getPosixFilePermissions(
                    path,
                    LinkOption.NOFOLLOW_LINKS
                ).equals(PRIVATE_SOURCE_PERMISSIONS)
        ) {
            throw new IOException("container recovery evidence is invalid");
        }
        byte[] content = Files.readAllBytes(path);
        BasicFileAttributes after = Files.readAttributes(
            path,
            BasicFileAttributes.class,
            LinkOption.NOFOLLOW_LINKS
        );
        if (
            content.length != expectedSize
                || !Objects.equals(before.fileKey(), after.fileKey())
                || before.size() != after.size()
        ) {
            throw new IOException("container recovery evidence changed");
        }
        return content;
    }

    private static String sha256Hex(byte[] value) throws IOException {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(value)
            );
        } catch (Exception unavailable) {
            throw new IOException("SHA-256 is unavailable", unavailable);
        }
    }

    public record LocalSourceIdentity(
        String fileKey,
        long sizeBytes,
        String checksum
    ) {
        public LocalSourceIdentity {
            fileKey = Objects.requireNonNull(fileKey, "fileKey");
            checksum = Objects.requireNonNull(checksum, "checksum");
            if (
                fileKey.isBlank()
                    || sizeBytes <= 0L
                    || !SHA256.matcher(checksum).matches()
            ) {
                throw new IllegalArgumentException(
                    "local source identity is invalid"
                );
            }
            if (
                fileKey.indexOf('\0') >= 0
                    || fileKey.indexOf('\n') >= 0
                    || fileKey.indexOf('\r') >= 0
            ) {
                throw new IllegalArgumentException(
                    "local source identity is invalid"
                );
            }
        }

        @Override
        public String toString() {
            return "LocalSourceIdentity[fileKey=<redacted>, sizeBytes="
                + sizeBytes + ", checksum=<redacted>]";
        }
    }

    @FunctionalInterface
    public interface OwnershipCheckpoint {
        void assertOwned();
    }

    @FunctionalInterface
    interface AttemptCleanup {
        void delete(Path root) throws IOException;
    }

    public static final class MaterializedSource implements AutoCloseable {

        private final Path attemptRoot;
        private final Path path;
        private final ObjectificationReadPort.ObjectifiedSource source;
        private final LocalSourceIdentity localSourceIdentity;
        private final AttemptCleanup cleanup;
        private boolean closed;

        private MaterializedSource(
            Path attemptRoot,
            Path path,
            ObjectificationReadPort.ObjectifiedSource source,
            LocalSourceIdentity localSourceIdentity,
            AttemptCleanup cleanup
        ) {
            this.attemptRoot = attemptRoot;
            this.path = path;
            this.source = source;
            this.localSourceIdentity = localSourceIdentity;
            this.cleanup = cleanup;
        }

        public Path attemptRoot() {
            requireOpen();
            return attemptRoot;
        }

        public Path path() {
            requireOpen();
            return path;
        }

        public ObjectificationReadPort.ObjectifiedSource source() {
            requireOpen();
            return source;
        }

        public LocalSourceIdentity localSourceIdentity() {
            requireOpen();
            return localSourceIdentity;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            try {
                cleanup.delete(attemptRoot);
                closed = true;
            } catch (Exception exception) {
                throw cleanupFailure(exception);
            }
        }

        private void requireOpen() {
            if (closed) {
                throw new IllegalStateException("materialized source is closed");
            }
        }
    }
}
