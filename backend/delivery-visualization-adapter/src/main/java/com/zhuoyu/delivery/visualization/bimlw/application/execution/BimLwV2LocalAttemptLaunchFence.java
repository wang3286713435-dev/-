package com.zhuoyu.delivery.visualization.bimlw.application.execution;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;

/**
 * A durable, cross-process launch/recovery fence for one local BIM-LW attempt.
 *
 * <p>The lock is deliberately stored next to, rather than inside, the attempt
 * root. It therefore survives deletion of that root and closes the final race
 * between a late launcher and orphan recovery. Every persisted transition is
 * bound to the cleanup marker, the exact attempt-root name and the root's file
 * identity.</p>
 */
public final class BimLwV2LocalAttemptLaunchFence {

    public static final String FENCE_DIRECTORY_NAME =
        ".bim-lw-launch-fences";
    private static final String VERSION = "bim-lw-launch-fence-v1";
    private static final Pattern MARKER_HASH = Pattern.compile(
        "sha256:[0-9a-f]{64}"
    );
    private static final Pattern ROOT_NAME = Pattern.compile(
        "[A-Za-z0-9][A-Za-z0-9._-]{0,159}"
    );
    private static final Pattern ROOT_IDENTITY = Pattern.compile(
        "sha256:[0-9a-f]{64}"
    );
    private static final long MAX_FENCE_BYTES = 1_024L;
    private static final long MAX_UID = 2_147_483_647L;
    private static final long LOCK_POLL_NANOS =
        TimeUnit.MILLISECONDS.toNanos(5L);
    private static final Set<PosixFilePermission> PRIVATE_DIRECTORY = Set.of(
        PosixFilePermission.OWNER_READ,
        PosixFilePermission.OWNER_WRITE,
        PosixFilePermission.OWNER_EXECUTE
    );
    private static final Set<PosixFilePermission> PRIVATE_FILE = Set.of(
        PosixFilePermission.OWNER_READ,
        PosixFilePermission.OWNER_WRITE
    );
    private static final ConcurrentHashMap<Path, ReentrantLock> JVM_LOCKS =
        new ConcurrentHashMap<>();

    private final long expectedOwnerUid;
    private final long acquisitionTimeoutNanos;

    public BimLwV2LocalAttemptLaunchFence(
        long expectedOwnerUid,
        Duration acquisitionTimeout
    ) {
        Duration timeout = Objects.requireNonNull(
            acquisitionTimeout,
            "acquisitionTimeout"
        );
        if (
            expectedOwnerUid <= 0L
                || expectedOwnerUid > MAX_UID
                || timeout.isZero()
                || timeout.isNegative()
                || timeout.compareTo(Duration.ofSeconds(30L)) > 0
        ) {
            throw new IllegalArgumentException(
                "BIM_LW_LOCAL_LAUNCH_FENCE_CONFIGURATION_INVALID"
            );
        }
        this.expectedOwnerUid = expectedOwnerUid;
        this.acquisitionTimeoutNanos = timeout.toNanos();
    }

    /** Creates the immutable root binding and the initial PRELAUNCH state. */
    public void initialize(Path attemptRoot, String cleanupMarkerHash)
        throws IOException {
        Binding binding = requireExistingRoot(
            attemptRoot,
            cleanupMarkerHash
        );
        Path fenceDirectory = requireFenceDirectory(binding.rootParent(), true);
        Path fencePath = fencePath(fenceDirectory, binding.markerHash());
        createFenceFileIfMissing(fencePath);
        try (Lease lease = acquire(
            binding,
            fencePath,
            true,
            Acquisition.INITIALIZE
        )) {
            if (lease.initiallyEmpty) {
                lease.persist(State.PRELAUNCH);
                forceDirectory(fenceDirectory);
                return;
            }
            if (
                lease.state() != State.PRELAUNCH
                    || !lease.binding.equals(binding)
            ) {
                throw failure("INITIALIZATION_CONFLICT");
            }
        }
    }

    /** Acquires the exclusive fence for the final launch and visible lifetime. */
    public Lease acquireForLaunch(
        Path attemptRoot,
        String cleanupMarkerHash
    ) throws IOException {
        Binding binding = requireExistingRoot(
            attemptRoot,
            cleanupMarkerHash
        );
        Lease lease = acquire(
            binding,
            existingFencePath(binding),
            false,
            Acquisition.LAUNCH
        );
        if (
            lease.state() != State.PRELAUNCH
                && lease.state() != State.QUIESCENT
        ) {
            lease.close();
            throw failure("LAUNCH_STATE_INVALID");
        }
        return lease;
    }

    /**
     * Acquires the exclusive fence for recovery. The attempt root may already
     * be absent, but the stable marker/name/identity binding must still exist.
     */
    public Lease acquireForRecovery(
        Path attemptRoot,
        String cleanupMarkerHash
    ) throws IOException {
        Path normalizedRoot = normalizeRoot(attemptRoot);
        String markerHash = requireMarker(cleanupMarkerHash);
        Path rootParent = requireRootParent(normalizedRoot);
        Path fenceDirectory = requireFenceDirectory(rootParent, false);
        Path fencePath = fencePath(fenceDirectory, markerHash);
        Binding requested = Files.exists(
            normalizedRoot,
            LinkOption.NOFOLLOW_LINKS
        )
            ? requireExistingRoot(normalizedRoot, markerHash)
            : new Binding(
                normalizedRoot,
                rootParent,
                markerHash,
                normalizedRoot.getFileName().toString(),
                null
            );
        return acquire(
            requested,
            fencePath,
            false,
            Acquisition.RECOVERY
        );
    }

    /** Exposes the deterministic stable path for diagnostics and tests only. */
    public Path fencePathFor(
        Path attemptRoot,
        String cleanupMarkerHash
    ) throws IOException {
        Path normalizedRoot = normalizeRoot(attemptRoot);
        return fencePath(
            normalizedRoot.getParent().resolve(FENCE_DIRECTORY_NAME),
            requireMarker(cleanupMarkerHash)
        );
    }

    private Lease acquire(
        Binding binding,
        Path fencePath,
        boolean allowEmpty,
        Acquisition acquisition
    ) throws IOException {
        long deadline = deadline();
        ReentrantLock jvmLock = JVM_LOCKS.computeIfAbsent(
            fencePath,
            ignored -> new ReentrantLock()
        );
        boolean jvmAcquired = false;
        FileChannel channel = null;
        FileLock fileLock = null;
        try {
            jvmAcquired = tryJvmLock(jvmLock, deadline);
            if (!jvmAcquired) throw failure("ACQUIRE_TIMEOUT");
            requireFenceFile(fencePath, allowEmpty);
            BasicFileAttributes before = attributes(fencePath);
            channel = FileChannel.open(
                fencePath,
                StandardOpenOption.READ,
                StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS
            );
            fileLock = tryFileLock(channel, deadline);
            if (fileLock == null) throw failure("ACQUIRE_TIMEOUT");
            BasicFileAttributes after = attributes(fencePath);
            if (
                !Objects.equals(before.fileKey(), after.fileKey())
                    || before.size() != after.size()
            ) {
                throw failure("FILE_CHANGED");
            }
            requireFenceFile(fencePath, allowEmpty);
            Persisted persisted = readPersisted(
                channel,
                allowEmpty,
                fencePath.getParent().getParent()
            );
            boolean initiallyEmpty = persisted == null;
            Binding effective = initiallyEmpty ? binding : persisted.binding();
            if (
                !initiallyEmpty
                    && !sameRequestedBinding(effective, binding)
            ) {
                if (
                    sameRequestedLocation(effective, binding)
                        && binding.rootIdentity() != null
                        && !effective.rootIdentity().equals(
                            binding.rootIdentity()
                        )
                ) {
                    throw failure("ROOT_IDENTITY_MISMATCH");
                }
                throw failure("BINDING_MISMATCH");
            }
            if (
                acquisition != Acquisition.RECOVERY
                    || Files.exists(binding.root(), LinkOption.NOFOLLOW_LINKS)
            ) {
                requireRootIdentity(binding);
            }
            return new Lease(
                effective,
                fencePath,
                channel,
                fileLock,
                jvmLock,
                after.fileKey(),
                initiallyEmpty,
                initiallyEmpty ? null : persisted.state()
            );
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            closeQuietly(fileLock, channel);
            if (jvmAcquired) jvmLock.unlock();
            throw failure("ACQUIRE_INTERRUPTED", interrupted);
        } catch (IOException | RuntimeException failure) {
            closeQuietly(fileLock, channel);
            if (jvmAcquired) jvmLock.unlock();
            throw failure;
        }
    }

    private Binding requireExistingRoot(Path value, String markerHash)
        throws IOException {
        Path root = normalizeRoot(value);
        String marker = requireMarker(markerHash);
        Path canonical;
        try {
            canonical = root.toRealPath(LinkOption.NOFOLLOW_LINKS);
        } catch (IOException missing) {
            throw failure("ROOT_INVALID", missing);
        }
        BasicFileAttributes attributes = attributes(root);
        if (
            !canonical.equals(root)
                || attributes.isSymbolicLink()
                || !attributes.isDirectory()
                || attributes.fileKey() == null
                || ownerUid(root) != expectedOwnerUid
                || !Files.getPosixFilePermissions(
                    root,
                    LinkOption.NOFOLLOW_LINKS
                ).equals(PRIVATE_DIRECTORY)
        ) {
            throw failure("ROOT_INVALID");
        }
        Path parent = requireRootParent(root);
        String name = root.getFileName().toString();
        if (!ROOT_NAME.matcher(name).matches()) {
            throw failure("ROOT_NAME_INVALID");
        }
        return new Binding(
            root,
            parent,
            marker,
            name,
            identityDigest(attributes.fileKey())
        );
    }

    private Path requireRootParent(Path root) throws IOException {
        Path parent = root.getParent();
        if (parent == null) throw failure("ROOT_PARENT_INVALID");
        Path canonical = parent.toRealPath(LinkOption.NOFOLLOW_LINKS);
        BasicFileAttributes attributes = attributes(parent);
        if (
            !canonical.equals(parent)
                || attributes.isSymbolicLink()
                || !attributes.isDirectory()
                || ownerUid(parent) != expectedOwnerUid
        ) {
            throw failure("ROOT_PARENT_INVALID");
        }
        return canonical;
    }

    private Path requireFenceDirectory(Path rootParent, boolean create)
        throws IOException {
        Path directory = rootParent.resolve(FENCE_DIRECTORY_NAME);
        if (create) {
            try {
                Files.createDirectory(
                    directory,
                    PosixFilePermissions.asFileAttribute(PRIVATE_DIRECTORY)
                );
                forceDirectory(rootParent);
            } catch (FileAlreadyExistsException ignored) {
                // The exact directory is validated below.
            }
        }
        Path canonical;
        try {
            canonical = directory.toRealPath(LinkOption.NOFOLLOW_LINKS);
        } catch (IOException missing) {
            throw failure("DIRECTORY_INVALID", missing);
        }
        BasicFileAttributes attributes = attributes(directory);
        if (
            !canonical.equals(directory)
                || attributes.isSymbolicLink()
                || !attributes.isDirectory()
                || ownerUid(directory) != expectedOwnerUid
                || !Files.getPosixFilePermissions(
                    directory,
                    LinkOption.NOFOLLOW_LINKS
                ).equals(PRIVATE_DIRECTORY)
        ) {
            throw failure("DIRECTORY_INVALID");
        }
        return canonical;
    }

    private void createFenceFileIfMissing(Path fencePath) throws IOException {
        try {
            Files.createFile(
                fencePath,
                PosixFilePermissions.asFileAttribute(PRIVATE_FILE)
            );
        } catch (FileAlreadyExistsException ignored) {
            // Existing exact evidence is validated under its lock.
        }
    }

    private void requireFenceFile(Path path, boolean allowEmpty)
        throws IOException {
        BasicFileAttributes attributes = attributes(path);
        if (
            attributes.isSymbolicLink()
                || !attributes.isRegularFile()
                || attributes.fileKey() == null
                || (!allowEmpty && attributes.size() <= 0L)
                || attributes.size() > MAX_FENCE_BYTES
                || ownerUid(path) != expectedOwnerUid
                || hardLinkCount(path) != 1L
                || !Files.getPosixFilePermissions(
                    path,
                    LinkOption.NOFOLLOW_LINKS
                ).equals(PRIVATE_FILE)
        ) {
            throw failure("FILE_INVALID");
        }
    }

    private Persisted readPersisted(
        FileChannel channel,
        boolean allowEmpty,
        Path rootParent
    ) throws IOException {
        long size = channel.size();
        if (size == 0L && allowEmpty) return null;
        if (size <= 0L || size > MAX_FENCE_BYTES) {
            throw failure("FILE_INVALID");
        }
        ByteBuffer bytes = ByteBuffer.allocate(Math.toIntExact(size));
        channel.position(0L);
        while (bytes.hasRemaining()) {
            if (channel.read(bytes) < 0) throw failure("FILE_CHANGED");
        }
        String value = new String(bytes.array(), StandardCharsets.US_ASCII);
        String[] lines = value.split("\n", -1);
        if (
            lines.length != 6
                || !VERSION.equals(lines[0])
                || !lines[5].isEmpty()
        ) {
            throw failure("CONTENT_INVALID");
        }
        String markerHash = field(lines[1], "cleanup-marker-hash");
        String rootName = field(lines[2], "attempt-root-name");
        String rootIdentity = field(lines[3], "attempt-root-identity");
        String stateName = field(lines[4], "state");
        if (
            !MARKER_HASH.matcher(markerHash).matches()
                || !ROOT_NAME.matcher(rootName).matches()
                || !ROOT_IDENTITY.matcher(rootIdentity).matches()
        ) {
            throw failure("CONTENT_INVALID");
        }
        State state;
        try {
            state = State.valueOf(stateName);
        } catch (IllegalArgumentException invalid) {
            throw failure("CONTENT_INVALID", invalid);
        }
        Path attemptRoot = rootParent.resolve(rootName);
        Binding binding = new Binding(
            attemptRoot,
            rootParent,
            markerHash,
            rootName,
            rootIdentity
        );
        if (!MessageDigest.isEqual(bytes.array(), content(binding, state))) {
            throw failure("CONTENT_NONCANONICAL");
        }
        return new Persisted(binding, state);
    }

    private Path existingFencePath(Binding binding) throws IOException {
        return fencePath(
            requireFenceDirectory(binding.rootParent(), false),
            binding.markerHash()
        );
    }

    private static Path fencePath(Path fenceDirectory, String markerHash) {
        return fenceDirectory.resolve(
            "sha256-" + markerHash.substring("sha256:".length()) + ".lock"
        );
    }

    private void requireRootIdentity(Binding binding) throws IOException {
        Binding current = requireExistingRoot(
            binding.root(),
            binding.markerHash()
        );
        if (!current.equals(binding)) {
            throw failure("ROOT_IDENTITY_MISMATCH");
        }
    }

    private static boolean sameRequestedBinding(
        Binding persisted,
        Binding requested
    ) {
        return sameRequestedLocation(persisted, requested)
            && (
                requested.rootIdentity() == null
                    || persisted.rootIdentity().equals(
                        requested.rootIdentity()
                    )
            );
    }

    private static boolean sameRequestedLocation(
        Binding persisted,
        Binding requested
    ) {
        return persisted.root().equals(requested.root())
            && persisted.rootParent().equals(requested.rootParent())
            && persisted.markerHash().equals(requested.markerHash())
            && persisted.rootName().equals(requested.rootName());
    }

    private long deadline() {
        long now = System.nanoTime();
        long deadline = now + acquisitionTimeoutNanos;
        return deadline < now ? Long.MAX_VALUE : deadline;
    }

    private static boolean tryJvmLock(ReentrantLock lock, long deadline)
        throws InterruptedException {
        long remaining = deadline - System.nanoTime();
        return remaining > 0L
            && lock.tryLock(remaining, TimeUnit.NANOSECONDS);
    }

    private static FileLock tryFileLock(FileChannel channel, long deadline)
        throws IOException, InterruptedException {
        while (System.nanoTime() < deadline) {
            try {
                FileLock lock = channel.tryLock();
                if (lock != null) return lock;
            } catch (OverlappingFileLockException ignored) {
                // A defensive fallback; JVM_LOCKS normally prevents this.
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0L) break;
            TimeUnit.NANOSECONDS.sleep(Math.min(remaining, LOCK_POLL_NANOS));
        }
        return null;
    }

    private static BasicFileAttributes attributes(Path path)
        throws IOException {
        return Files.readAttributes(
            path,
            BasicFileAttributes.class,
            LinkOption.NOFOLLOW_LINKS
        );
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

    private static Path normalizeRoot(Path value) throws IOException {
        Path root = Objects.requireNonNull(value, "attemptRoot")
            .toAbsolutePath()
            .normalize();
        if (root.getFileName() == null || root.getParent() == null) {
            throw failure("ROOT_INVALID");
        }
        return root;
    }

    private static String requireMarker(String value) throws IOException {
        String marker = Objects.requireNonNull(
            value,
            "cleanupMarkerHash"
        );
        if (!MARKER_HASH.matcher(marker).matches()) {
            throw failure("MARKER_INVALID");
        }
        return marker;
    }

    private static String identityDigest(Object fileKey) throws IOException {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(
                fileKey.toString().getBytes(StandardCharsets.UTF_8)
            );
            return "sha256:" + HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IOException(impossible);
        }
    }

    private static String field(String line, String name) throws IOException {
        String prefix = name + "=";
        if (!line.startsWith(prefix) || line.length() == prefix.length()) {
            throw failure("CONTENT_INVALID");
        }
        return line.substring(prefix.length());
    }

    private static byte[] content(Binding binding, State state) {
        return (VERSION + "\n"
            + "cleanup-marker-hash=" + binding.markerHash() + "\n"
            + "attempt-root-name=" + binding.rootName() + "\n"
            + "attempt-root-identity=" + binding.rootIdentity() + "\n"
            + "state=" + state.name() + "\n")
            .getBytes(StandardCharsets.US_ASCII);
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

    private static void closeQuietly(FileLock lock, FileChannel channel) {
        try {
            if (lock != null) lock.close();
        } catch (IOException ignored) {
            // Preserve the primary failure.
        }
        try {
            if (channel != null) channel.close();
        } catch (IOException ignored) {
            // Preserve the primary failure.
        }
    }

    private static IOException failure(String suffix) {
        return new IOException("BIM_LW_LOCAL_LAUNCH_FENCE_" + suffix);
    }

    private static IOException failure(String suffix, Throwable cause) {
        return new IOException(
            "BIM_LW_LOCAL_LAUNCH_FENCE_" + suffix,
            cause
        );
    }

    public enum State {
        PRELAUNCH,
        LAUNCHING,
        VISIBLE,
        QUIESCENT,
        DELETING
    }

    /** Exclusive RAII lease. Callers should hold it through launch/cleanup. */
    public final class Lease implements AutoCloseable {
        private final Binding binding;
        private final Path fencePath;
        private final FileChannel channel;
        private final FileLock fileLock;
        private final ReentrantLock jvmLock;
        private final Object fenceIdentity;
        private final boolean initiallyEmpty;
        private State state;
        private boolean closed;

        private Lease(
            Binding binding,
            Path fencePath,
            FileChannel channel,
            FileLock fileLock,
            ReentrantLock jvmLock,
            Object fenceIdentity,
            boolean initiallyEmpty,
            State state
        ) {
            this.binding = binding;
            this.fencePath = fencePath;
            this.channel = channel;
            this.fileLock = fileLock;
            this.jvmLock = jvmLock;
            this.fenceIdentity = fenceIdentity;
            this.initiallyEmpty = initiallyEmpty;
            this.state = state;
        }

        public State state() throws IOException {
            requireOpen();
            return state;
        }

        public boolean rootPresent() throws IOException {
            requireOpen();
            if (!Files.exists(binding.root(), LinkOption.NOFOLLOW_LINKS)) {
                return false;
            }
            requireRootIdentity(binding);
            return true;
        }

        public void revalidateRoot() throws IOException {
            requireOpen();
            requireRootIdentity(binding);
        }

        public void markLaunching() throws IOException {
            requireOpen();
            if (state != State.PRELAUNCH && state != State.QUIESCENT) {
                throw failure("STATE_TRANSITION_INVALID");
            }
            requireRootIdentity(binding);
            persist(State.LAUNCHING);
        }

        public void markVisible() throws IOException {
            requireOpen();
            if (state != State.LAUNCHING) {
                throw failure("STATE_TRANSITION_INVALID");
            }
            requireRootIdentity(binding);
            persist(State.VISIBLE);
        }

        public void markQuiescent() throws IOException {
            requireOpen();
            if (state == State.DELETING) {
                throw failure("STATE_TRANSITION_INVALID");
            }
            if (Files.exists(binding.root(), LinkOption.NOFOLLOW_LINKS)) {
                requireRootIdentity(binding);
            }
            persist(State.QUIESCENT);
        }

        /**
         * Irreversibly closes this attempt to future launches before any
         * destructive cleanup starts. Repeated recovery may keep using the
         * same state after a partial deletion failure.
         */
        public void markDeleting() throws IOException {
            requireOpen();
            if (state == State.DELETING) return;
            if (Files.exists(binding.root(), LinkOption.NOFOLLOW_LINKS)) {
                requireRootIdentity(binding);
            }
            persist(State.DELETING);
        }

        private void persist(State next) throws IOException {
            requireOpen();
            requireStableFenceIdentity();
            byte[] encoded = content(binding, next);
            channel.truncate(0L);
            channel.position(0L);
            ByteBuffer pending = ByteBuffer.wrap(encoded);
            while (pending.hasRemaining()) channel.write(pending);
            channel.force(true);
            channel.position(0L);
            ByteBuffer verify = ByteBuffer.allocate(encoded.length);
            while (verify.hasRemaining()) {
                if (channel.read(verify) < 0) throw failure("WRITE_FAILED");
            }
            if (!MessageDigest.isEqual(encoded, verify.array())) {
                throw failure("WRITE_FAILED");
            }
            requireFenceFile(fencePath, false);
            requireStableFenceIdentity();
            this.state = next;
        }

        private void requireStableFenceIdentity() throws IOException {
            if (!Objects.equals(
                fenceIdentity,
                attributes(fencePath).fileKey()
            )) {
                throw failure("FILE_CHANGED");
            }
        }

        private void requireOpen() throws IOException {
            if (closed || !fileLock.isValid() || !channel.isOpen()) {
                throw failure("LEASE_CLOSED");
            }
        }

        @Override
        public void close() throws IOException {
            if (closed) return;
            closed = true;
            IOException failure = null;
            try {
                fileLock.close();
            } catch (IOException closeFailure) {
                failure = closeFailure;
            }
            try {
                channel.close();
            } catch (IOException closeFailure) {
                if (failure == null) failure = closeFailure;
                else failure.addSuppressed(closeFailure);
            } finally {
                jvmLock.unlock();
            }
            if (failure != null) throw failure;
        }
    }

    private enum Acquisition {
        INITIALIZE,
        LAUNCH,
        RECOVERY
    }

    private record Binding(
        Path root,
        Path rootParent,
        String markerHash,
        String rootName,
        String rootIdentity
    ) {}

    private record Persisted(Binding binding, State state) {}
}
