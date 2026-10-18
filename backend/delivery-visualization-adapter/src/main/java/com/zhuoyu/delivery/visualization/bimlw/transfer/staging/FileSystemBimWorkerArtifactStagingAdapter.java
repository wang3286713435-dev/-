package com.zhuoyu.delivery.visualization.bimlw.transfer.staging;

import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerArtifactStagingPort;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Restart-safe server-side spool for untrusted remote-worker parts.
 *
 * <p>The spool contains no storage coordinates or raw credentials. It is only
 * an unpublished holding area; the publication handoff re-reads every byte,
 * validates the package, and writes the canonical package to MinIO before a
 * READY pointer can move.</p>
 */
public final class FileSystemBimWorkerArtifactStagingAdapter
    implements BimWorkerArtifactStagingPort {

    private static final Set<OpenOption> READ_NOFOLLOW = Set.of(
        StandardOpenOption.READ,
        LinkOption.NOFOLLOW_LINKS
    );
    private static final Set<PosixFilePermission> OWNER_DIRECTORY = Set.of(
        PosixFilePermission.OWNER_READ,
        PosixFilePermission.OWNER_WRITE,
        PosixFilePermission.OWNER_EXECUTE
    );
    private static final Set<PosixFilePermission> OWNER_FILE = Set.of(
        PosixFilePermission.OWNER_READ,
        PosixFilePermission.OWNER_WRITE
    );
    private static final int LOCK_STRIPES = 64;

    private final Path root;
    private final long maxBatchBytes;
    private final Object[] locks = new Object[LOCK_STRIPES];

    public FileSystemBimWorkerArtifactStagingAdapter(
        Path root,
        long maxBatchBytes
    ) {
        if (maxBatchBytes < 1L) {
            throw new IllegalArgumentException("maxBatchBytes must be positive");
        }
        this.root = secureDirectory(Objects.requireNonNull(root, "root"));
        this.maxBatchBytes = maxBatchBytes;
        for (int index = 0; index < locks.length; index++) {
            locks[index] = new Object();
        }
    }

    @Override
    public void create(CreateBatch command) {
        CreateBatch safe = Objects.requireNonNull(command, "command");
        long total = 0L;
        for (StagingMember member : safe.members()) {
            total = Math.addExact(total, member.member().sizeBytes());
        }
        if (total > maxBatchBytes) {
            throw invalid("artifact batch exceeds the configured spool limit");
        }
        Path batch = batchDirectory(safe.batchHandle());
        synchronized (lockFor(batch)) {
            createSecureDirectories(batch);
            Path identity = batch.resolve(".batch-identity");
            byte[] expected = batchIdentity(safe).getBytes(
                StandardCharsets.UTF_8
            );
            if (Files.exists(identity, LinkOption.NOFOLLOW_LINKS)) {
                requireRegularFile(identity);
                try {
                    if (!MessageDigest.isEqual(expected, Files.readAllBytes(identity))) {
                        throw invalid("artifact batch identity changed");
                    }
                } catch (IOException failure) {
                    throw invalid("artifact batch identity is unavailable", failure);
                }
                return;
            }
            writeAtomic(identity, expected);
        }
    }

    @Override
    public void append(WritePart command, InputStream content) {
        WritePart safe = Objects.requireNonNull(command, "command");
        InputStream body = Objects.requireNonNull(content, "content");
        Path batch = requireBatchDirectory(safe.batchHandle());
        Path incoming = createIncoming(batch);
        try {
            copyExact(body, incoming, safe.length(), safe.contentSha256());
            Path payload = payload(batch, safe.slot().name(), safe.objectHandle());
            synchronized (lockFor(payload)) {
                appendIdempotently(payload, incoming, safe);
            }
        } finally {
            deleteQuietly(incoming);
        }
    }

    @Override
    public void complete(CompleteObject command) {
        CompleteObject safe = Objects.requireNonNull(command, "command");
        if (safe.sizeBytes() > maxBatchBytes) {
            throw invalid("artifact member exceeds the configured spool limit");
        }
        Path batch = requireBatchDirectory(safe.batchHandle());
        Path payload = payload(batch, safe.slot().name(), safe.objectHandle());
        synchronized (lockFor(payload)) {
            requirePayload(payload, safe.sizeBytes(), safe.contentSha256());
            writeOrVerifyMarker(
                marker(payload),
                markerEvidence(
                    safe.slot().name(),
                    safe.objectHandle(),
                    safe.sizeBytes(),
                    safe.contentSha256(),
                    safe.mimeType()
                )
            );
        }
    }

    @Override
    public VerifiedBatch verify(VerifyBatch command) {
        VerifyBatch safe = Objects.requireNonNull(command, "command");
        Path batch = requireBatchDirectory(safe.batchHandle());
        List<VerifiedMember> verified = safe.expectedMembers().stream()
            .map(expected -> verifyMember(batch, expected))
            .toList();
        return new VerifiedBatch(safe.batchHandle(), verified, java.time.Instant.now());
    }

    @Override
    public VerifiedMemberContent openVerified(OpenVerifiedMember command) {
        OpenVerifiedMember safe = Objects.requireNonNull(command, "command");
        Path batch = requireBatchDirectory(safe.batchHandle());
        VerifiedMember member = safe.member();
        Path payload = payload(
            batch,
            member.slot().name(),
            member.objectHandle()
        );
        synchronized (lockFor(payload)) {
            verifyMarkerAndPayload(payload, member);
            try {
                FileChannel channel = FileChannel.open(
                    payload,
                    READ_NOFOLLOW.toArray(OpenOption[]::new)
                );
                if (channel.size() != member.sizeBytes()) {
                    channel.close();
                    throw invalid("verified evidence changed before open");
                }
                return new VerifiedMemberContent(
                    safe.batchHandle(),
                    member.slot(),
                    member.objectHandle(),
                    member.sizeBytes(),
                    member.contentSha256(),
                    member.mimeType(),
                    Channels.newInputStream(channel)
                );
            } catch (IOException failure) {
                throw invalid("verified artifact cannot be opened", failure);
            }
        }
    }

    @Override
    public void abort(AbortBatch command) {
        AbortBatch safe = Objects.requireNonNull(command, "command");
        Path batch = batchDirectory(safe.batchHandle());
        synchronized (lockFor(batch)) {
            if (!Files.exists(batch, LinkOption.NOFOLLOW_LINKS)) return;
            if (Files.isSymbolicLink(batch)) {
                throw invalid("artifact batch directory is not trusted");
            }
            try (var paths = Files.walk(batch)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException failure) {
                        throw new StagingIoException(failure);
                    }
                });
            } catch (StagingIoException failure) {
                throw invalid("artifact batch cleanup failed", failure.getCause());
            } catch (IOException failure) {
                throw invalid("artifact batch cleanup failed", failure);
            }
        }
    }

    private VerifiedMember verifyMember(Path batch, StagingMember expected) {
        VerifiedMember member = new VerifiedMember(
            expected.member().slot(),
            expected.objectHandle(),
            expected.member().sizeBytes(),
            expected.member().contentSha256(),
            expected.member().mimeType()
        );
        Path payload = payload(
            batch,
            member.slot().name(),
            member.objectHandle()
        );
        synchronized (lockFor(payload)) {
            verifyMarkerAndPayload(payload, member);
        }
        return member;
    }

    private void verifyMarkerAndPayload(Path payload, VerifiedMember member) {
        String expectedMarker = markerEvidence(
            member.slot().name(),
            member.objectHandle(),
            member.sizeBytes(),
            member.contentSha256(),
            member.mimeType()
        );
        Path marker = marker(payload);
        requireRegularFile(marker);
        try {
            if (!MessageDigest.isEqual(
                expectedMarker.getBytes(StandardCharsets.UTF_8),
                Files.readAllBytes(marker)
            )) {
                throw invalid("verified evidence no longer matches the member");
            }
        } catch (IOException failure) {
            throw invalid("verified evidence is unavailable", failure);
        }
        try {
            requirePayload(payload, member.sizeBytes(), member.contentSha256());
        } catch (IllegalArgumentException changed) {
            throw invalid("verified evidence changed after completion", changed);
        }
    }

    private void appendIdempotently(
        Path payload,
        Path incoming,
        WritePart command
    ) {
        if (Files.exists(marker(payload), LinkOption.NOFOLLOW_LINKS)) {
            requireExistingPart(payload, incoming, command);
            return;
        }
        try {
            if (Files.exists(payload, LinkOption.NOFOLLOW_LINKS)) {
                requireRegularFile(payload);
                long current = Files.size(payload);
                long end = Math.addExact(command.offset(), command.length());
                if (current == end) {
                    requireExistingPart(payload, incoming, command);
                    return;
                }
                if (current > command.offset() && current < end) {
                    try (FileChannel repair = FileChannel.open(
                        payload,
                        StandardOpenOption.WRITE,
                        LinkOption.NOFOLLOW_LINKS
                    )) {
                        repair.truncate(command.offset());
                        repair.force(true);
                    }
                    current = command.offset();
                }
                if (current != command.offset()) {
                    throw invalid("artifact part offset does not match the spool");
                }
            } else if (command.offset() != 0L) {
                throw invalid("artifact part cannot create a gap in the spool");
            }
            try (
                FileChannel target = FileChannel.open(
                    payload,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE,
                    LinkOption.NOFOLLOW_LINKS
                );
                FileChannel source = FileChannel.open(
                    incoming,
                    StandardOpenOption.READ,
                    LinkOption.NOFOLLOW_LINKS
                )
            ) {
                target.position(command.offset());
                long position = 0L;
                while (position < command.length()) {
                    long written = source.transferTo(
                        position,
                        command.length() - position,
                        target
                    );
                    if (written <= 0L) {
                        throw invalid("artifact part could not be persisted");
                    }
                    position += written;
                }
                target.force(true);
            }
            ownerOnly(payload, false);
        } catch (IOException failure) {
            throw invalid("artifact part could not be persisted", failure);
        }
    }

    private static void requireExistingPart(
        Path payload,
        Path incoming,
        WritePart command
    ) {
        try {
            if (Files.size(incoming) != command.length()
                || !command.contentSha256().equals(sha256(incoming))) {
                throw invalid("artifact part replay digest is invalid");
            }
            try (FileChannel channel = FileChannel.open(
                payload,
                READ_NOFOLLOW.toArray(OpenOption[]::new)
            )) {
                if (channel.size() < command.offset() + command.length()) {
                    throw invalid("artifact part replay is incomplete");
                }
                MessageDigest digest = sha256Digest();
                channel.position(command.offset());
                ByteBuffer buffer = ByteBuffer.allocate(64 * 1024);
                long remaining = command.length();
                while (remaining > 0L) {
                    buffer.clear();
                    buffer.limit((int) Math.min(buffer.capacity(), remaining));
                    int read = channel.read(buffer);
                    if (read < 0) throw invalid("artifact part replay is incomplete");
                    digest.update(buffer.array(), 0, read);
                    remaining -= read;
                }
                String actual = HexFormat.of().formatHex(digest.digest());
                if (!command.contentSha256().equals(actual)) {
                    throw invalid("artifact part replay digest is invalid");
                }
            }
        } catch (IOException failure) {
            throw invalid("artifact part replay cannot be verified", failure);
        }
    }

    private static void copyExact(
        InputStream input,
        Path target,
        int expectedLength,
        String expectedDigest
    ) {
        MessageDigest digest = sha256Digest();
        int written = 0;
        byte[] buffer = new byte[64 * 1024];
        try (var output = Files.newOutputStream(
            target,
            StandardOpenOption.TRUNCATE_EXISTING,
            StandardOpenOption.WRITE,
            LinkOption.NOFOLLOW_LINKS
        )) {
            while (written < expectedLength) {
                int read = input.read(
                    buffer,
                    0,
                    Math.min(buffer.length, expectedLength - written)
                );
                if (read < 0) throw invalid("artifact part length is incomplete");
                output.write(buffer, 0, read);
                digest.update(buffer, 0, read);
                written += read;
            }
            if (input.read() >= 0) {
                throw invalid("artifact part length contains trailing bytes");
            }
        } catch (IOException failure) {
            throw invalid("artifact part cannot be read", failure);
        }
        String actual = HexFormat.of().formatHex(digest.digest());
        if (!expectedDigest.equals(actual)) {
            throw invalid("artifact part digest does not match its declaration");
        }
        ownerOnly(target, false);
    }

    private static void requirePayload(
        Path payload,
        long expectedSize,
        String expectedDigest
    ) {
        requireRegularFile(payload);
        try {
            if (Files.size(payload) != expectedSize
                || !expectedDigest.equals(sha256(payload))) {
                throw invalid("artifact payload size or digest is invalid");
            }
        } catch (IOException failure) {
            throw invalid("artifact payload cannot be verified", failure);
        }
    }

    private static String sha256(Path path) throws IOException {
        MessageDigest digest = sha256Digest();
        try (InputStream input = Files.newInputStream(
            path,
            READ_NOFOLLOW.toArray(OpenOption[]::new)
        )) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                if (read > 0) digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest sha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private Path batchDirectory(String batchHandle) {
        if (batchHandle == null || !batchHandle.matches("bimbatch_[0-9a-f]{64}")) {
            throw invalid("artifact batch handle is invalid");
        }
        Path resolved = root.resolve(batchHandle).normalize();
        if (!resolved.getParent().equals(root)) {
            throw invalid("artifact batch escaped the spool root");
        }
        return resolved;
    }

    private Path requireBatchDirectory(String batchHandle) {
        Path batch = batchDirectory(batchHandle);
        if (!Files.isDirectory(batch, LinkOption.NOFOLLOW_LINKS)
            || Files.isSymbolicLink(batch)) {
            throw invalid("artifact batch is unavailable");
        }
        requireRegularFile(batch.resolve(".batch-identity"));
        return batch;
    }

    private static Path payload(
        Path batch,
        String slot,
        String objectHandle
    ) {
        if (!slot.matches("[A-Z_]{1,32}")
            || objectHandle == null
            || !objectHandle.matches("bimuploadobject_[0-9a-f]{64}")) {
            throw invalid("artifact member identity is invalid");
        }
        return batch.resolve(slot + "-" + objectHandle + ".payload");
    }

    private static Path marker(Path payload) {
        return payload.resolveSibling(payload.getFileName() + ".verified");
    }

    private static String markerEvidence(
        String slot,
        String objectHandle,
        long size,
        String digest,
        String mimeType
    ) {
        return String.join("\n", slot, objectHandle, Long.toString(size), digest,
            mimeType) + "\n";
    }

    private static String batchIdentity(CreateBatch batch) {
        return String.join(
            "\n",
            Long.toString(batch.attemptId()),
            Long.toString(batch.jobId()),
            batch.binding().nodeId(),
            batch.binding().attemptHandle(),
            Long.toString(batch.binding().leaseEpoch()),
            batch.binding().fencingTokenDigest(),
            batch.batchHandle(),
            batch.commandHandle(),
            batch.sourceBindingDigest(),
            batch.packageSchemaVersion(),
            batch.inventoryDigest()
        ) + "\n";
    }

    private static Path secureDirectory(Path requested) {
        Path normalized = requested.toAbsolutePath().normalize();
        createSecureDirectories(normalized);
        if (Files.isSymbolicLink(normalized)) {
            throw invalid("artifact spool root cannot be a symbolic link");
        }
        return normalized;
    }

    private static void createSecureDirectories(Path directory) {
        try {
            Files.createDirectories(directory);
            if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(directory)) {
                throw invalid("artifact spool path is not a trusted directory");
            }
            ownerOnly(directory, true);
        } catch (IOException failure) {
            throw invalid("artifact spool directory cannot be created", failure);
        }
    }

    private static Path createIncoming(Path batch) {
        try {
            Path incoming = Files.createTempFile(batch, ".incoming-", ".part");
            ownerOnly(incoming, false);
            return incoming;
        } catch (IOException failure) {
            throw invalid("artifact incoming part cannot be created", failure);
        }
    }

    private static void writeOrVerifyMarker(Path target, String evidence) {
        byte[] bytes = evidence.getBytes(StandardCharsets.UTF_8);
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            requireRegularFile(target);
            try {
                if (!MessageDigest.isEqual(bytes, Files.readAllBytes(target))) {
                    throw invalid("artifact completion evidence conflicts");
                }
                return;
            } catch (IOException failure) {
                throw invalid("artifact completion evidence is unavailable", failure);
            }
        }
        writeAtomic(target, bytes);
    }

    private static void writeAtomic(Path target, byte[] bytes) {
        Path temporary = null;
        try {
            temporary = Files.createTempFile(
                target.getParent(),
                ".metadata-",
                ".tmp"
            );
            Files.write(
                temporary,
                bytes,
                StandardOpenOption.TRUNCATE_EXISTING,
                LinkOption.NOFOLLOW_LINKS
            );
            ownerOnly(temporary, false);
            try {
                Files.move(
                    temporary,
                    target,
                    StandardCopyOption.ATOMIC_MOVE
                );
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, target);
            }
        } catch (IOException failure) {
            throw invalid("artifact evidence cannot be persisted", failure);
        } finally {
            deleteQuietly(temporary);
        }
    }

    private static void requireRegularFile(Path path) {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
            || Files.isSymbolicLink(path)) {
            throw invalid("artifact evidence is not a trusted regular file");
        }
    }

    private static void ownerOnly(Path path, boolean directory) {
        try {
            Files.setPosixFilePermissions(
                path,
                directory ? OWNER_DIRECTORY : OWNER_FILE
            );
        } catch (UnsupportedOperationException ignored) {
            // Windows ACLs are applied by the service installer and root ACL.
        } catch (IOException failure) {
            throw invalid("artifact spool permissions cannot be restricted", failure);
        }
    }

    private Object lockFor(Path path) {
        return locks[Math.floorMod(path.toString().hashCode(), locks.length)];
    }

    private static void deleteQuietly(Path path) {
        if (path == null) return;
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // The authoritative failure remains visible to the caller.
        }
    }

    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException(message);
    }

    private static IllegalArgumentException invalid(
        String message,
        Throwable cause
    ) {
        return new IllegalArgumentException(message, cause);
    }

    private static final class StagingIoException extends RuntimeException {
        private StagingIoException(IOException cause) {
            super(cause);
        }

        @Override
        public synchronized IOException getCause() {
            return (IOException) super.getCause();
        }
    }
}
