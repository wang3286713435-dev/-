package com.zhuoyu.delivery.app.bimlw;

import com.sun.security.auth.module.UnixSystem;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

final class BimLwMacExecutionOwnership implements AutoCloseable {

    private static final Set<Identity> RESERVED_ROOTS = new HashSet<>();
    private static final Set<Identity> RESERVED_LOCKS = new HashSet<>();
    private final Path controlRoot;
    private final Path lockPath;
    private final long hostUid;
    private final ControlPin pin;
    private boolean reserved;
    private boolean poisoned;
    private FileChannel channel;
    private FileLock lock;

    /** The deployment authority provisions and records the same canonical local inode for all claimants. */
    record ControlPin(long rootDevice, long rootInode, long lockDevice, long lockInode) {
        ControlPin {
            if (rootDevice < 0 || rootDevice != lockDevice || rootInode <= 0 || lockInode <= 0) {
                throw new IllegalArgumentException("Invalid pinned Mac execution ownership identity");
            }
        }

        private Identity root() { return new Identity(rootDevice, rootInode); }
        private Identity lock() { return new Identity(lockDevice, lockInode); }
    }

    private record Identity(long device, long inode) { }

    BimLwMacExecutionOwnership(Path controlRoot, long hostUid, ControlPin pin) {
        this.controlRoot = Objects.requireNonNull(controlRoot, "controlRoot");
        this.lockPath = controlRoot.resolve("executor.lock");
        this.hostUid = hostUid;
        this.pin = Objects.requireNonNull(pin, "pin");
    }

    synchronized boolean tryAcquire() throws IOException {
        if (poisoned) throw new IOException("Execution ownership cleanup was not proven");
        if (channel != null || lock != null) {
            if (isOwned()) return true;
            throw new IOException("Previous execution ownership must be closed before reacquiring");
        }
        if (hostUid <= 0 || hostUid != new UnixSystem().getUid()) {
            throw new IOException("Execution ownership requires the actual non-root process UID");
        }
        requirePinnedPaths();
        synchronized (RESERVED_ROOTS) {
            // On POSIX, opening and closing another descriptor to an inode in
            // this process can release its existing lock. Reserve before open.
            if (RESERVED_ROOTS.contains(pin.root()) || RESERVED_LOCKS.contains(pin.lock())) return false;
            RESERVED_ROOTS.add(pin.root());
            RESERVED_LOCKS.add(pin.lock());
            reserved = true;
        }
        try {
            requirePinnedPaths();
            channel = FileChannel.open(lockPath, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
            requirePinnedPaths();
            try {
                lock = channel.tryLock();
            } catch (OverlappingFileLockException busy) {
                lock = null;
            }
            if (lock == null) close();
            return isOwned();
        } catch (IOException | RuntimeException failure) {
            try {
                close();
            } catch (IOException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    synchronized boolean isOwned() throws IOException {
        if (lock == null || !lock.isValid()) return false;
        requirePinnedPaths();
        return true;
    }

    private void requirePinnedPaths() throws IOException {
        if (!controlRoot.isAbsolute() || !controlRoot.normalize().equals(controlRoot)
            || !controlRoot.toRealPath().equals(controlRoot)) {
            throw new IOException("Execution control root must be a canonical non-symlink directory");
        }
        Map<String, Object> rootState = readUnixState(controlRoot);
        if (number(rootState, "uid") != hostUid || number(rootState, "mode") != 0040700) {
            throw new IOException("Execution control root must be process-owned and exactly 0700");
        }
        if (!pin.root().equals(identity(rootState))) {
            throw new IOException("Execution control root identity changed");
        }
        // No CREATE: a missing/replaced lock must not create a second slot.
        Map<String, Object> lockState = readUnixState(lockPath);
        if (number(lockState, "uid") != hostUid || number(lockState, "mode") != 0100600
            || number(lockState, "nlink") != 1) {
            throw new IOException("Execution lock must be an owned regular file with mode 0600 and one link");
        }
        if (!pin.lock().equals(identity(lockState))) {
            throw new IOException("Execution lock identity changed");
        }
    }

    private static Map<String, Object> readUnixState(Path path) throws IOException {
        try {
            return Files.readAttributes(path, "unix:dev,ino,uid,mode,nlink", LinkOption.NOFOLLOW_LINKS);
        } catch (UnsupportedOperationException | IllegalArgumentException failure) {
            throw new IOException("Execution ownership requires Unix inode metadata", failure);
        }
    }

    private static Identity identity(Map<String, Object> state) throws IOException {
        return new Identity(number(state, "dev"), number(state, "ino"));
    }

    private static long number(Map<String, Object> state, String field) throws IOException {
        if (state.get(field) instanceof Number number) return number.longValue();
        throw new IOException("Execution ownership Unix metadata is incomplete");
    }

    @Override
    public synchronized void close() throws IOException {
        if (poisoned) return;
        boolean released = false;
        try {
            try {
                if (lock != null) lock.release();
            } finally {
                if (channel != null) channel.close();
            }
            released = true;
        } finally {
            lock = null;
            channel = null;
            if (released && reserved) {
                synchronized (RESERVED_ROOTS) {
                    RESERVED_ROOTS.remove(pin.root());
                    RESERVED_LOCKS.remove(pin.lock());
                    reserved = false;
                }
            }
            if (!released) poisoned = true; // Keep the JVM reservations if cleanup was not proven.
        }
    }
}
