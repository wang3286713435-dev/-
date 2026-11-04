package com.zhuoyu.delivery.datasteward.maintenance;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public final class FileMaintenanceStateStore implements AutoCloseable {

    public record State(long epoch, String runId, String ownerIdentity, FileWorkGate.Mode mode) { }

    /** V2 receipts are the commit source; state.json is a verified, replayable mirror. */
    private record Receipt(int formatVersion, String previousSha256, State state) { }
    private record Journal(java.util.Map<Long, State> states, String lastSha256, long lastLegacyEpoch) {
        Optional<State> latest() { return Optional.ofNullable(states.get((long) states.size())); }
    }
    enum CommitBoundary {
        RECEIPT_TEMPORARY_FORCED, RECEIPT_RENAMED, RECEIPT_DIRECTORY_FORCED,
        SNAPSHOT_TEMPORARY_FORCED, SNAPSHOT_RENAMED, SNAPSHOT_DIRECTORY_FORCED
    }
    private final java.util.function.Consumer<CommitBoundary> commitObserver;

    private static final int MAX_STATE_BYTES = 16 * 1024;
    private static final int MAX_JOURNAL_RECORDS = 10_000;
    private final Path directory;
    private final Path lockPath;
    private final Path statePath;
    private final Path journal;
    private final ObjectMapper mapper;
    private final FileChannel channel;
    private final FileLock lock;
    private final Object directoryKey;
    private final Object lockKey;
    private final Object journalKey;
    private Optional<StateIdentity> expectedState;
    private boolean closed;

    public FileMaintenanceStateStore(Path directory, ObjectMapper mapper) {
        this(directory, mapper, boundary -> { });
    }

    // Fault injection is package-private and never configurable in a running platform.
    FileMaintenanceStateStore(Path directory, ObjectMapper mapper,
                              java.util.function.Consumer<CommitBoundary> commitObserver) {
        this.commitObserver = Objects.requireNonNull(commitObserver, "commitObserver");
        FileChannel opened = null;
        FileLock acquired = null;
        try {
            Objects.requireNonNull(directory, "directory");
            if (Files.isSymbolicLink(directory)) throw invalid();
            Files.createDirectories(directory, PosixFilePermissions.asFileAttribute(
                PosixFilePermissions.fromString("rwx------")));
            this.directory = directory.toRealPath();
            requirePermissions(this.directory, "rwx------");
            String type = Files.getFileStore(this.directory).type().toLowerCase(java.util.Locale.ROOT);
            if (type.contains("smb") || type.contains("nfs") || type.contains("cifs")) throw invalid();
            this.directoryKey = key(this.directory);
            this.lockPath = this.directory.resolve("owner.lock");
            this.statePath = this.directory.resolve("state.json");
            this.journal = this.directory.resolve("journal");
            this.mapper = Objects.requireNonNull(mapper, "mapper").copy()
                .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
            opened = FileChannel.open(lockPath,
                Set.of(StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE,
                    LinkOption.NOFOLLOW_LINKS),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            requirePrivateFile(lockPath);
            acquired = opened.tryLock();
            if (acquired == null) throw new IllegalStateException("Maintenance control is already owned");
            this.lockKey = key(lockPath);
            this.channel = opened;
            this.lock = acquired;
            Files.createDirectories(journal, PosixFilePermissions.asFileAttribute(
                PosixFilePermissions.fromString("rwx------")));
            requirePermissions(journal, "rwx------");
            if (!Files.isDirectory(journal, LinkOption.NOFOLLOW_LINKS)) throw invalid();
            this.journalKey = key(journal);
            this.expectedState = stateIdentity();
            assertOwned();
        } catch (IOException | RuntimeException failure) {
            try { if (acquired != null) acquired.close(); } catch (IOException ignored) { }
            try { if (opened != null) opened.close(); } catch (IOException ignored) { }
            if (failure instanceof OverlappingFileLockException) {
                throw new IllegalStateException("Maintenance control is already owned");
            }
            throw new IllegalStateException("Maintenance control storage is unavailable", failure);
        }
    }

    public synchronized Optional<State> read() {
        try {
            assertOwned();
            try {
                requirePrivateFile(statePath);
            } catch (NoSuchFileException missing) {
                Journal history = readJournal();
                if (history.lastLegacyEpoch() != 0) throw invalid();
                return history.latest();
            }
            if (Files.size(statePath) > MAX_STATE_BYTES) throw invalid();
            State state = mapper.readerFor(State.class)
                .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .readValue(Files.readAllBytes(statePath));
            validate(state);
            Journal history = readJournal();
            if (history.latest().isEmpty() || !state.equals(history.states().get(state.epoch()))
                || state.epoch() < history.lastLegacyEpoch()) throw invalid();
            // A legacy tail still requires exact snapshot equality. Only a complete V2
            // receipt can prove that a newer commit survived a crash before mirroring.
            if (history.lastLegacyEpoch() == history.states().size()
                && state.epoch() != history.states().size()) throw invalid();
            return history.latest();
        } catch (IOException failure) {
            throw new IllegalStateException("Maintenance control state is unreadable", failure);
        }
    }

    public synchronized void save(long expectedEpoch, State next) {
        Path temporary = null;
        try {
            assertOwned();
            validate(next);
            Optional<State> previous = read();
            if (previous.filter(next::equals).isPresent()) {
                // A prior attempt may have published the receipt but lost its ACK
                // before directory force. Reaffirm durability before acknowledging.
                forceDirectory(journal);
                forceDirectory(directory);
                return;
            }
            if (previous.map(State::epoch).orElse(0L) != expectedEpoch
                || next.epoch() != Math.addExact(expectedEpoch, 1L)) {
                throw new IllegalStateException("Maintenance control version differs");
            }
            Journal history = readJournal();
            byte[] committed = mapper.writeValueAsBytes(new Receipt(2, history.lastSha256(), next));
            if (committed.length > MAX_STATE_BYTES) throw invalid();
            Path receipt = journal.resolve(receiptName(next.epoch(), sha256(committed)));
            temporary = directory.resolve(".receipt-" + UUID.randomUUID() + ".tmp");
            writeNew(temporary, committed);
            commitObserver.accept(CommitBoundary.RECEIPT_TEMPORARY_FORCED);
            assertOwned();
            // The private local directory and exclusive owner lock serialize publishers.
            // A complete, forced temporary is published atomically; a torn temporary is
            // never a journal entry. There is no overwrite/replacement fallback.
            if (Files.exists(receipt, LinkOption.NOFOLLOW_LINKS)) throw invalid();
            Files.move(temporary, receipt, StandardCopyOption.ATOMIC_MOVE);
            temporary = null;
            commitObserver.accept(CommitBoundary.RECEIPT_RENAMED);
            forceDirectory(journal);
            forceDirectory(directory);
            commitObserver.accept(CommitBoundary.RECEIPT_DIRECTORY_FORCED);

            byte[] snapshot = mapper.writeValueAsBytes(next);
            temporary = directory.resolve(".state-" + UUID.randomUUID() + ".tmp");
            writeNew(temporary, snapshot);
            commitObserver.accept(CommitBoundary.SNAPSHOT_TEMPORARY_FORCED);
            assertOwned();
            Files.move(temporary, statePath, StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
            temporary = null;
            expectedState = stateIdentity();
            commitObserver.accept(CommitBoundary.SNAPSHOT_RENAMED);
            forceDirectory(directory);
            commitObserver.accept(CommitBoundary.SNAPSHOT_DIRECTORY_FORCED);
            assertOwned();
        } catch (IOException failure) {
            throw new IllegalStateException("Maintenance control state could not be committed", failure);
        } finally {
            if (temporary != null) {
                try { Files.deleteIfExists(temporary); } catch (IOException ignored) { }
            }
        }
    }

    public synchronized void assertOwned() {
        try {
            if (closed || !lock.isValid() || !channel.isOpen()
                || !directoryKey.equals(key(directory)) || !lockKey.equals(key(lockPath))
                || !journalKey.equals(key(journal))
                || !expectedState.equals(stateIdentity())) throw invalid();
            requirePermissions(directory, "rwx------");
            requirePrivateFile(lockPath);
            requirePermissions(journal, "rwx------");
        } catch (IOException failure) {
            throw new IllegalStateException("Maintenance control ownership is unavailable", failure);
        }
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        try { lock.close(); }
        catch (IOException failure) { throw new IllegalStateException("Maintenance lock did not close", failure); }
        finally {
            try { channel.close(); }
            catch (IOException failure) { throw new IllegalStateException("Maintenance owner did not close", failure); }
        }
    }

    private record StateIdentity(Object fileKey, long size, String sha256) { }

    private Journal readJournal() throws IOException {
        java.util.Map<Long, State> states = new java.util.TreeMap<>();
        java.util.Map<Long, String> digests = new java.util.HashMap<>();
        java.util.Map<Long, Receipt> modern = new java.util.HashMap<>();
        long lastLegacyEpoch = 0;
        try (var entries = Files.newDirectoryStream(journal)) {
            for (Path entry : entries) {
                if (states.size() >= MAX_JOURNAL_RECORDS) throw invalid();
                String name = entry.getFileName().toString();
                if (!name.matches("[0-9]{20}-[0-9a-f]{64}\\.json")) throw invalid();
                requirePrivateFile(entry);
                if (Files.size(entry) > MAX_STATE_BYTES) throw invalid();
                byte[] bytes = Files.readAllBytes(entry);
                var tree = mapper.readTree(bytes);
                State state;
                if (tree.has("formatVersion")) {
                    Receipt receipt = mapper.readerFor(Receipt.class)
                        .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).readValue(bytes);
                    if (receipt.formatVersion() != 2 || receipt.previousSha256() == null
                        || !receipt.previousSha256().matches("[0-9a-f]{64}")) throw invalid();
                    state = receipt.state();
                    validate(state);
                    modern.put(state.epoch(), receipt);
                } else {
                    state = mapper.readerFor(State.class)
                        .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).readValue(bytes);
                    validate(state);
                    lastLegacyEpoch = Math.max(lastLegacyEpoch, state.epoch());
                }
                String digest = sha256(bytes);
                if (!receiptName(state.epoch(), digest).equals(name)
                    || states.put(state.epoch(), state) != null) throw invalid();
                digests.put(state.epoch(), digest);
            }
        }
        String previous = "0".repeat(64);
        boolean v2 = false;
        for (long epoch = 1; epoch <= states.size(); epoch++) {
            if (!states.containsKey(epoch)) throw invalid();
            Receipt receipt = modern.get(epoch);
            if (receipt != null) {
                v2 = true;
                if (!previous.equals(receipt.previousSha256())) throw invalid();
            } else if (v2) throw invalid();
            previous = digests.get(epoch);
        }
        return new Journal(java.util.Map.copyOf(states), previous, lastLegacyEpoch);
    }

    private static String receiptName(long epoch, String digest) {
        return String.format(java.util.Locale.ROOT, "%020d-%s.json", epoch, digest);
    }

    private static String sha256(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (java.security.NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 is unavailable", unavailable);
        }
    }

    private Optional<StateIdentity> stateIdentity() throws IOException {
        try { requirePrivateFile(statePath); }
        catch (NoSuchFileException missing) { return Optional.empty(); }
        if (Files.size(statePath) > MAX_STATE_BYTES) throw invalid();
        try {
            byte[] bytes = Files.readAllBytes(statePath);
            return Optional.of(new StateIdentity(key(statePath), bytes.length,
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))));
        } catch (java.security.NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 is unavailable", unavailable);
        }
    }

    private static void validate(State state) {
        if (state == null || state.epoch() <= 0 || state.epoch() > MAX_JOURNAL_RECORDS
            || state.mode() == null || state.ownerIdentity() == null
            || state.ownerIdentity().isBlank() || state.ownerIdentity().length() > 128
            || !UUID.fromString(state.runId()).toString().equals(state.runId())) throw invalid();
    }

    private static void writeNew(Path path, byte[] bytes) throws IOException {
        try (FileChannel output = FileChannel.open(path,
            Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS),
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) output.write(buffer);
            output.force(true);
        }
    }

    private static void forceDirectory(Path path) throws IOException {
        try (FileChannel directory = FileChannel.open(path, StandardOpenOption.READ)) {
            directory.force(true);
        }
    }

    private static Object key(Path path) throws IOException {
        Object key = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).fileKey();
        if (key == null) throw invalid();
        return key;
    }

    private static void requirePrivateFile(Path path) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile() || attributes.isSymbolicLink()
            || ((Number) Files.getAttribute(path, "unix:nlink", LinkOption.NOFOLLOW_LINKS)).longValue() != 1) throw invalid();
        requirePermissions(path, "rw-------");
    }

    private static void requirePermissions(Path path, String expected) throws IOException {
        if (Files.isSymbolicLink(path)
            || !Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS)
                .equals(PosixFilePermissions.fromString(expected))) throw invalid();
    }

    private static IllegalStateException invalid() {
        return new IllegalStateException("Maintenance control identity or permissions differ");
    }
}
