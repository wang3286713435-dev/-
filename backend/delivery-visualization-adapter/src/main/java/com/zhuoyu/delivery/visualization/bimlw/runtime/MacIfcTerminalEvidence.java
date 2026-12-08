package com.zhuoyu.delivery.visualization.bimlw.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptOwnershipProbe;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ContainerExecutionScope;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2IfcWorkerRuntimePort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2LocalAttemptLaunchFence;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2DesiredTarget;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

/** Durable handoff from the materializer's disposable workspace to the Mac slot recovery coordinator. */
public final class MacIfcTerminalEvidence {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String[] STAGES = {"evidence", "candidate", "probe"};
    private final Path journals;
    private final Path attempts;
    private final long uid;
    private final TerminalStatus database;
    private final MacIfcContainerAbsence host;

    public enum State { SUCCEEDED, TERMINAL_FAILURE, NON_TERMINAL }
    @FunctionalInterface public interface TerminalStatus { State read(BimLwV2AttemptClaim claim); }

    public MacIfcTerminalEvidence(Path journalDirectory, Path attemptsDirectory, long uid, TerminalStatus database,
                                 MacIfcContainerAbsence host) throws IOException {
        this.journals = directory(journalDirectory, uid);
        this.attempts = directory(attemptsDirectory, uid);
        require(!journals.startsWith(attempts) && !attempts.startsWith(journals) && uid > 0);
        this.uid = uid;
        this.database = Objects.requireNonNull(database);
        this.host = Objects.requireNonNull(host);
    }

    /** Invoke after this exact claim and before beginning source materialization. */
    public BimLwV2IfcWorkerRuntimePort forClaim(BimLwV2AttemptClaim claim, String leaseOwner,
            BimLwV2IfcWorkerRuntimePort.ModelIdentity source, BimLwV2DesiredTarget target, BimLwV2ContainerExecutionScope scope,
            MacIfcWorkerRuntime.Site site, MacPinnedIfcRuntimeAdapter.HostAuthority authority, Clock clock) throws IOException {
        Path root = expectedRoot(claim);
        require(root.equals(site.attemptRoot()));
        require(scope.equals(BimLwV2ContainerExecutionScope.forPersistentAttempt(
            claim.attemptId(), claim.leaseEpoch(), claim.fencingToken(), leaseOwner, source)));
        authority.assertSlotHeld(scope);
        String scopeHash = scope.executionHash().substring(7);
        var intent = new Intent(claim.jobId(), claim.attemptId(), claim.leaseEpoch(), fenceHash(claim),
            scopeHash, scope.sourceBindingDigest(), site.socket().toString(), site.socketIdentity(), site.daemonId(), key(attempts), key(journals));
        // Each claim may open a runtime only once. An existing directory is reserved for recovery.
        Path dir = Files.createDirectory(claimDirectory(claim), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        sync(journals);
        var journal = new Attempt(dir, uid, intent);
        insert(dir.resolve("claim.json"), intent);
        authority.assertSlotHeld(scope);
        return MacIfcWorkerRuntime.guarded(source, target, scope, site, authority, clock, journal);
    }

    /** Compatible with BimLwMacSingleClaimCoordinator.TerminalCleanup, including after backend restart. */
    public void requireTerminalAndClean(BimLwV2AttemptClaim claim, Path root, BimLwV2AttemptOwnershipProbe guard) {
        try {
            guard.assertOwned();
            require(expectedRoot(claim).equals(root));
            var before = database.read(claim);
            require(before == State.SUCCEEDED || before == State.TERMINAL_FAILURE);
            directory(attempts, uid);
            directory(journals, uid);
            Path dir = directory(claimDirectory(claim), uid);
            Intent intent = read(dir.resolve("claim.json"), Intent.class, uid);
            require(intent.job == claim.jobId() && intent.attempt == claim.attemptId() && intent.epoch == claim.leaseEpoch()
                && intent.fenceHash.equals(fenceHash(claim)) && intent.attemptsKey.equals(key(attempts)) && intent.journalsKey.equals(key(journals))
                && intent.scopeHash.matches("[0-9a-f]{64}") && intent.sourceBinding.matches("sha256:[0-9a-f]{64}"));
            requireScratchGone(root);
            Materialized materialized = optional(dir.resolve("source.json"), Materialized.class, uid);
            String marker = materialized == null ? null : materialized.marker;
            if (marker != null) require(marker.matches("sha256:[0-9a-f]{64}"));
            var ids = new LinkedHashSet<String>();
            boolean ended = false;
            for (String stage : STAGES) {
                Started start = optional(dir.resolve(stage + ".child.json"), Started.class, uid);
                Closed closed = optional(dir.resolve(stage + ".closed.json"), Closed.class, uid);
                if (start == null) {
                    require(closed == null && before != State.SUCCEEDED);
                    ended = true;
                    continue;
                }
                require(!ended && start.stage.equals(stage) && marker != null);
                requireOriginalProcessGone(start);
                require(closed != null && closed.stage.equals(stage) && closed.marker.equals(marker));
                if (closed.id != null) require(closed.id.matches("[0-9a-f]{64}") && ids.add(closed.id));
                if (closed.exit != 0 || closed.id == null) {
                    require(before == State.TERMINAL_FAILURE);
                    ended = true;
                }
            }
            guard.assertOwned();
            if (marker == null) {
                require(before == State.TERMINAL_FAILURE && ids.isEmpty());
                host.requireAbsent(Path.of(intent.socket), intent.socketIdentity, intent.daemon, intent.scopeHash, null, List.of());
            } else {
                var fence = new BimLwV2LocalAttemptLaunchFence(uid, Duration.ofSeconds(2));
                try (var lock = fence.acquireForRecovery(root, marker)) {
                    require(!lock.rootPresent() && lock.state() == BimLwV2LocalAttemptLaunchFence.State.DELETING);
                    host.requireAbsent(Path.of(intent.socket), intent.socketIdentity, intent.daemon, intent.scopeHash, marker, List.copyOf(ids));
                    requireScratchGone(root);
                }
            }
            guard.assertOwned();
            require(database.read(claim) == before);
            guard.assertOwned();
        } catch (IOException e) {
            throw new IllegalStateException("Mac attempt cleanup is unconfirmed", e);
        }
    }

    private static void requireOriginalProcessGone(Started child) throws IOException {
        require(child.pid > 0 && child.birth != null);
        var live = ProcessHandle.of(child.pid);
        if (live.isPresent() && live.get().isAlive()) {
            // A reused PID is safe only when its kernel-reported birth is different.
            require(!live.get().info().startInstant().orElseThrow(() -> new IOException("Mac child identity unknown"))
                .equals(Instant.parse(child.birth)));
        }
    }

    private static void requireScratchGone(Path root) throws IOException {
        require(Files.notExists(root, LinkOption.NOFOLLOW_LINKS));
        try (var entries = Files.newDirectoryStream(root.getParent(), ".bim-lw-delete-" + root.getFileName() + "-*")) {
            require(!entries.iterator().hasNext());
        }
    }

    private Path expectedRoot(BimLwV2AttemptClaim claim) throws IOException {
        require(claim.attemptId() > 0 && claim.jobId() > 0 && claim.leaseEpoch() > 0);
        return attempts.resolve("attempt-" + claim.jobId() + "-" + claim.attemptId());
    }
    private Path claimDirectory(BimLwV2AttemptClaim claim) {
        return journals.resolve("claim-" + claim.jobId() + "-" + claim.attemptId() + "-" + claim.leaseEpoch());
    }
    private static String fenceHash(BimLwV2AttemptClaim claim) throws IOException {
        require(claim.fencingToken() != null && claim.fencingToken().matches("[0-9a-f]{64}"));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(claim.fencingToken().getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    record Intent(long job, long attempt, long epoch, String fenceHash, String scopeHash, String sourceBinding, String socket,
                  String socketIdentity, String daemon, String attemptsKey, String journalsKey) {}
    record Materialized(String marker, String rootKey) {}
    record Started(String stage, long pid, String birth) {}
    record Closed(String stage, String id, String marker, int exit) {}

    static final class Attempt {
        private final Path dir;
        private final long uid;
        private final Intent intent;
        Attempt(Path dir, long uid, Intent intent) { this.dir = dir; this.uid = uid; this.intent = intent; }
        void materialized(Path root, String marker) throws IOException {
            directory(root, uid);
            insert(dir.resolve("source.json"), new Materialized(marker, key(root)));
        }
        void started(String stage, ProcessHandle child) throws IOException {
            String birth = child.info().startInstant().orElseThrow(() -> new IOException("Mac child birth unavailable")).toString();
            insert(dir.resolve(stage + ".child.json"), new Started(stage, child.pid(), birth));
        }
        void closed(String stage, Path root, int exit) throws IOException {
            // Called only after the authenticated helper has exited and returned CLEAN.
            var source = read(dir.resolve("source.json"), Materialized.class, uid);
            require(source.rootKey.equals(key(root)));
            String id = null;
            try (var entries = Files.newDirectoryStream(root, ".mac-ifc-" + stage + "-*")) {
                var it = entries.iterator();
                if (it.hasNext()) {
                    Path folder = directory(it.next(), uid);
                    require(!it.hasNext());
                    JsonNode receipt = optional(folder.resolve("receipt.json"), JsonNode.class, uid);
                    if (receipt != null) {
                        require(stage.equals(receipt.path("stage").asText()) && intent.scopeHash.equals(receipt.path("scopeHash").asText())
                            && intent.socketIdentity.equals(receipt.path("socketIdentity").asText()) && intent.daemon.equals(receipt.path("daemonId").asText())
                            && source.marker.equals(receipt.path("markerHash").asText()) && receipt.path("name").asText().matches("zy-mac-ifc-[0-9a-f]{32}"));
                        String state = receipt.path("state").asText();
                        if (state.equals("REMOVED")) {
                            id = receipt.path("id").asText();
                            require(id.matches("[0-9a-f]{64}"));
                        } else {
                            require(state.equals("PREPARED") && receipt.path("id").isNull() && exit != 0);
                        }
                    }
                }
            }
            require(id != null || exit != 0);
            insert(dir.resolve(stage + ".closed.json"), new Closed(stage, id, source.marker, exit));
        }
    }

    private static String key(Path p) throws IOException {
        return Files.readAttributes(p, java.nio.file.attribute.BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).fileKey().toString();
    }
    private static Path directory(Path path, long uid) throws IOException {
        require(path.isAbsolute() && path.equals(path.toRealPath()) && Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)
            && ((Number) Files.getAttribute(path,"unix:uid",LinkOption.NOFOLLOW_LINKS)).longValue() == uid
            && Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS).equals(PosixFilePermissions.fromString("rwx------")));
        return path;
    }
    private static void insert(Path target, Object value) throws IOException {
        Path dir = target.getParent();
        Path temp = Files.createTempFile(dir, ".insert-", ".tmp", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        try {
            try (var file = FileChannel.open(temp, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                var data = ByteBuffer.wrap(JSON.writeValueAsBytes(value));
                while (data.hasRemaining()) file.write(data);
                file.force(true);
            }
            // link() publishes a complete file and never replaces an earlier entry.
            Files.createLink(target, temp);
        } finally {
            Files.deleteIfExists(temp);
            sync(dir);
        }
    }
    private static void sync(Path dir) throws IOException {
        try (var channel = FileChannel.open(dir, StandardOpenOption.READ)) { channel.force(true); }
    }
    private static <T> T optional(Path p, Class<T> type, long uid) throws IOException {
        if (Files.notExists(p, LinkOption.NOFOLLOW_LINKS)) return null;
        return read(p, type, uid);
    }
    private static <T> T read(Path p, Class<T> type, long uid) throws IOException {
        var a = Files.readAttributes(p,"unix:mode,nlink,uid,size",LinkOption.NOFOLLOW_LINKS);
        require(((Number)a.get("mode")).intValue() == 0100600 && ((Number)a.get("nlink")).longValue() == 1
            && ((Number)a.get("uid")).longValue() == uid && ((Number)a.get("size")).longValue() <= 4096L);
        try (var in = Files.newInputStream(p, LinkOption.NOFOLLOW_LINKS)) { return JSON.readValue(in.readNBytes(4097), type); }
    }
    private static void require(boolean valid) throws IOException {
        if (!valid) throw new IOException("Mac attempt evidence is incomplete");
    }
}
