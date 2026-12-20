package com.zhuoyu.delivery.app.bimlw;

import com.sun.security.auth.module.UnixSystem;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptContextPort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptOwnershipLostException;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptOwnershipProbe;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ContainerExecutionScope;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2IfcWorkerRuntimePort.ModelIdentity;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2DesiredTarget;
import com.zhuoyu.delivery.visualization.bimlw.runtime.MacIfcContainerAbsence;
import com.zhuoyu.delivery.visualization.bimlw.runtime.MacIfcTerminalEvidence;
import com.zhuoyu.delivery.visualization.bimlw.runtime.MacIfcWorkerRuntime;
import com.zhuoyu.delivery.visualization.bimlw.runtime.MacPinnedIfcRuntimeAdapter;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/** The installed process, converter binaries, and persistent slot used by the local Mac consumer. */
final class BimLwMacInstalledSite {
    private static final Duration MAX_SAMPLE_AGE = Duration.ofSeconds(5);
    private static final LinkOption NOFOLLOW = LinkOption.NOFOLLOW_LINKS;
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(BimLwMacInstalledSite.class);
    private final Clock clock;
    private final NamedParameterJdbcTemplate jdbc;
    private final BimLwMacHostAuthority.Identity identity;
    private final List<FilePin> pins;
    private final boolean autoBindRuntimeSocket;
    private final Object socketLock = new Object();
    private final Path configuredSocketPath;
    private final BimLwMacHostAuthority host;
    private final MacIfcTerminalEvidence terminal;
    private final BimLwV2DesiredTarget target;
    private final Path attempts, slot, node, stage, docker, socket;
    private final String socketIdentity, daemonId;
    private final long uid;
    private final BimLwMacExecutionOwnership.ControlPin control;
    private final MacIfcWorkerRuntime.Budget budget;
    private volatile FilePin socketPin;
    private volatile String liveSocketIdentity;
    private volatile BimLwMacHostAuthority.Observation observation;

    static BimLwMacInstalledSite load(Path propertiesPath, String expectedSha256, NamedParameterJdbcTemplate jdbc, Clock clock) {
        return load(propertiesPath, expectedSha256, jdbc, clock, false);
    }

    static BimLwMacInstalledSite load(Path propertiesPath, String expectedSha256, NamedParameterJdbcTemplate jdbc, Clock clock,
                                      boolean autoBindRuntimeSocket) {
        try {
            return new BimLwMacInstalledSite(propertiesPath, expectedSha256, jdbc, clock, runningJar(), bootSession(),
                autoBindRuntimeSocket);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot load the installed Mac converter", e);
        }
    }

    BimLwMacInstalledSite(Path file, String expectedSha, NamedParameterJdbcTemplate jdbc, Clock clock,
                          Path jar, String bootSession) throws IOException {
        this(file, expectedSha, jdbc, clock, jar, bootSession, false);
    }

    BimLwMacInstalledSite(Path file, String expectedSha, NamedParameterJdbcTemplate jdbc, Clock clock,
                          Path jar, String bootSession, boolean autoBindRuntimeSocket) throws IOException {
        this.clock = Objects.requireNonNull(clock);
        this.jdbc = Objects.requireNonNull(jdbc);
        this.autoBindRuntimeSocket = autoBindRuntimeSocket;
        List<FilePin> files = new ArrayList<>();
        var configPin = FilePin.regular(file);
        if (configPin.stamp.size > 64 * 1024 || configPin.stamp.uid != new UnixSystem().getUid()
            || (configPin.stamp.mode & 0077) != 0) throw new IOException("Mac settings permissions or size differ");
        byte[] bytes = Files.readAllBytes(file);
        requireDigest(expectedSha, sha256().digest(bytes));
        configPin.verify();
        files.add(configPin);
        var config = new Properties();
        config.load(new ByteArrayInputStream(bytes));
        Settings s = new Settings(config);
        uid = s.number("uid");
        if (uid <= 0 || uid != new UnixSystem().getUid()) throw new IOException("Mac worker account differs");
        attempts = s.path("attempts-root");
        slot = s.path("slot-root");
        Path slotLockPath = s.path("slot-lock");
        if (!slot.resolve("executor.lock").equals(slotLockPath)) throw new IOException("Mac slot lock differs");
        if (autoBindRuntimeSocket) {
            Stamp slotStamp = Stamp.read(slot);
            Stamp lockStamp = Stamp.read(slotLockPath);
            long expectedRootInode = s.number("root-inode");
            long expectedLockInode = s.number("lock-inode");
            if (slotStamp.ino != expectedRootInode || slotStamp.uid != uid || (slotStamp.mode & 0170077) != 0040000
                || lockStamp.ino != expectedLockInode || lockStamp.uid != uid || (lockStamp.mode & 0170077) != 0100000) {
                throw new IOException("Mac slot root or lock identity differs");
            }
            control = new BimLwMacExecutionOwnership.ControlPin(slotStamp.dev, slotStamp.ino, lockStamp.dev, lockStamp.ino);
        } else {
            control = new BimLwMacExecutionOwnership.ControlPin(s.number("root-device"), s.number("root-inode"),
                s.number("lock-device"), s.number("lock-inode"));
        }
        node = s.path("node");
        docker = s.path("docker");
        stage = s.path("stage");
        Path verifier = s.path("verifier");
        if (!stage.equals(verifier.resolveSibling("stage.cjs")) || !Files.isExecutable(node) || !Files.isExecutable(docker)) {
            throw new IOException("Mac worker binaries are unavailable");
        }
        pinBinary(node, s.value("node-sha256"), files);
        pinBinary(docker, s.value("docker-sha256"), files);
        String stageSha = s.value("stage-sha256");
        pinBinary(stage, stageSha, files);
        pinBinary(verifier, s.value("verifier-sha256"), files);
        String jarSha = pinBinary(jar, null, files);
        daemonId = s.value("daemon-id");
        if (autoBindRuntimeSocket) {
            Path configured = Path.of(s.value("socket"));
            if (!configured.isAbsolute() || !configured.equals(configured.normalize())) {
                throw new IOException("Noncanonical Mac worker socket path");
            }
            configuredSocketPath = configured;
            socket = configured;
            socketIdentity = null;
            try {
                SocketBinding binding = bindLiveSocket(configuredSocketPath);
                socketPin = binding.pin();
                liveSocketIdentity = binding.identity();
            } catch (IOException waiting) {
                socketPin = null;
                liveSocketIdentity = null;
                LOG.warn("BIM_LW_MAC_DOCKER_SOCKET_WAITING: Docker Desktop socket not ready at startup; embedded worker will auto-bind once available");
            }
        } else {
            socket = s.path("socket");
            configuredSocketPath = socket;
            socketIdentity = s.value("socket-identity");
            var initialSocketPin = new FilePin(socket, Stamp.read(socket));
            if ((initialSocketPin.stamp.mode & 0170000) != 0140000) throw new IOException("Mac engine socket is unavailable");
            var st = initialSocketPin.stamp;
            String socketFields = "MAC_DOCKER_SOCKET_V1\n" + String.join("|", Long.toString(st.dev), Long.toString(st.ino),
                Long.toString(st.uid), Long.toString(st.gid), Integer.toString(st.mode),
                Long.toString(st.ctime.to(TimeUnit.NANOSECONDS))) + "\n";
            requireDigest(socketIdentity, sha256().digest(socketFields.getBytes(StandardCharsets.US_ASCII)));
            socketPin = initialSocketPin;
            liveSocketIdentity = socketIdentity;
            files.add(initialSocketPin);
        }
        pins = List.copyOf(files);
        budget = new MacIfcWorkerRuntime.Budget(s.number("max-source-bytes"), Math.toIntExact(s.number("memory-mib")),
            Math.toIntExact(s.number("cpu-count")), Duration.ofSeconds(s.number("stage-timeout-seconds")));
        target = new BimLwV2DesiredTarget(s.value("target-worker-build-id"), s.value("target-converter-version"),
            s.value("target-config-digest"), s.value("target-provider-version"));
        if (!MacIfcWorkerRuntime.supportedTarget().equals(target)) throw new IOException("Mac converter build differs");
        identity = new BimLwMacHostAuthority.Identity(bootSession, ProcessHandle.current().pid(), jarSha, stageSha);
        host = new BimLwMacHostAuthority(clock, identity, this::verifyHost, () -> observation);
        terminal = new MacIfcTerminalEvidence(s.path("receipts-root"), attempts, uid, new MacIfcJdbcTerminalStatus(jdbc),
            MacIfcContainerAbsence.usingNode(node, verifier, s.value("verifier-sha256"), stageSha));
    }

    Path attemptsRoot() { return attempts; }
    BimLwV2DesiredTarget target() { return target; }
    MacIfcTerminalEvidence terminal() { return terminal; }
    BimLwMacHostAuthority hostGate() { return host; }

    boolean available() {
        var current = observation;
        Instant now = clock.instant();
        return current != null && current.eligible() && !now.isBefore(current.observedAt())
            && Duration.between(current.observedAt(), now).compareTo(MAX_SAMPLE_AGE) <= 0;
    }

    boolean admitted() {
        if (!available()) return false;
        try {
            host.requireAdmission();
            return true;
        } catch (RuntimeException notReady) {
            return false;
        }
    }

    BimLwMacSingleClaimCoordinator.Slots slots(PlatformTransactionManager tx) {
        return new BimLwMacProjectSlots(slot, uid, control, host,
            new JdbcBimLwMacSlotRecovery(jdbc, tx, attempts, terminal::requireTerminalAndClean));
    }

    synchronized void sample(boolean healthy) {
        Instant now = clock.instant();
        if (healthy) {
            try {
                verifyHost();
            } catch (UncheckedIOException changed) {
                if (autoBindRuntimeSocket && staticPinsIntact() && tryRebindLiveSocket()) {
                    try {
                        verifyHost();
                    } catch (UncheckedIOException stillBroken) {
                        healthy = false;
                    }
                } else {
                    healthy = false;
                }
            }
        }
        var prior = observation;
        if (!healthy && (prior == null || prior.eligible())) {
            LOG.warn("BIM_LW_MAC_HOST_UNAVAILABLE: conversion paused; platform APIs remain online");
        }
        boolean continuous = healthy && prior != null && prior.eligible() && !now.isBefore(prior.observedAt())
            && Duration.between(prior.observedAt(), now).compareTo(MAX_SAMPLE_AGE) <= 0;
        observation = new BimLwMacHostAuthority.Observation(identity, continuous ? prior.quietSince() : now, now, healthy);
    }

    BimLwMacGuardedExecutionFactory.ForAttemptRuntime runtimeFactory(BimLwV2AttemptContextPort contexts) {
        Objects.requireNonNull(contexts);
        return (attempt, guard) -> {
            guard.assertOwned();
            var claim = attempt.claim();
            var source = contexts.loadForExecution(claim);
            Path root = attempts.resolve("attempt-" + claim.jobId() + "-" + claim.attemptId());
            if (source == null || claim.attemptId() != source.attemptId() || claim.jobId() != source.jobId()
                || claim.leaseEpoch() != source.leaseEpoch() || !Objects.equals(claim.fencingToken(), source.fencingToken())
                || !root.equals(attempt.newAttemptRoot()) || !target.equals(source.desiredTarget())) throw wrongClaim();
            var model = new ModelIdentity(source.projectId(), source.modelId(), source.fileId(), source.canonicalAssetUuid(),
                source.revisionId(), source.sourceRevisionObjectId(), source.sourceObjectVersionId(),
                source.sourceChecksum(), source.sourceSizeBytes(), source.sourceMimeType());
            var scope = BimLwV2ContainerExecutionScope.forPersistentAttempt(claim.attemptId(), claim.leaseEpoch(),
                claim.fencingToken(), attempt.leaseOwner(), model);
            var authority = runtimeAuthority(scope, guard);
            String currentSocketIdentity = autoBindRuntimeSocket ? this.liveSocketIdentity : this.socketIdentity;
            FilePin currentSocketPin = this.socketPin;
            Path currentSocketPath = (autoBindRuntimeSocket && currentSocketPin != null) ? currentSocketPin.path() : this.socket;
            if (currentSocketIdentity == null) {
                throw new IllegalStateException("Mac engine socket is unavailable");
            }
            var site = new MacIfcWorkerRuntime.Site(node, stage, identity.runnerSha256(), docker, currentSocketPath,
                currentSocketIdentity, daemonId, identity.backendPid(), root, budget);
            try {
                contexts.assertStillOwned(claim);
                // The intent must exist before the standard service downloads the source or starts a child process.
                var runtime = terminal.forClaim(claim, attempt.leaseOwner(), model, target, scope, site, authority, clock);
                var used = new AtomicBoolean();
                return command -> {
                    if (!used.compareAndSet(false, true) || !command.sourcePath().equals(root.resolve("input/source.ifc"))
                        || !command.outputRoot().equals(root.resolve("output"))) throw wrongClaim();
                    return runtime.execute(command);
                };
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot reserve the Mac attempt journal", e);
            }
        };
    }

    private MacPinnedIfcRuntimeAdapter.HostAuthority runtimeAuthority(BimLwV2ContainerExecutionScope selected,
                                                                     BimLwV2AttemptOwnershipProbe guard) {
        return new MacPinnedIfcRuntimeAdapter.HostAuthority() {
            @Override public void assertSlotHeld(BimLwV2ContainerExecutionScope actual) {
                if (!selected.equals(actual)) throw wrongClaim();
                guard.assertOwned();
                host.requireSameHost();
            }

            @Override public MacPinnedIfcRuntimeAdapter.HostEvidence latestFor(BimLwV2ContainerExecutionScope actual) {
                assertSlotHeld(actual);
                host.requireAdmission();
                var current = observation;
                if (current == null || !current.eligible()) throw new IllegalStateException("Mac host is not healthy");
                return new MacPinnedIfcRuntimeAdapter.HostEvidence(current.quietSince(), current.observedAt(),
                    identity.backendPid(), identity.runnerSha256());
            }
        };
    }

    private BimLwMacHostAuthority.Identity verifyHost() {
        try {
            for (FilePin pin : pins) pin.verify();
            if (autoBindRuntimeSocket) {
                FilePin current = this.socketPin;
                if (current == null) {
                    throw new IOException("Mac engine socket is not bound");
                }
                current.verify();
            }
            return identity;
        } catch (IOException changed) {
            throw new UncheckedIOException("Installed Mac host files changed", changed);
        }
    }

    private boolean staticPinsIntact() {
        try {
            for (FilePin pin : pins) pin.verify();
            return true;
        } catch (IOException changed) {
            return false;
        }
    }

    private boolean tryRebindLiveSocket() {
        synchronized (socketLock) {
            boolean wasUnbound = (this.socketPin == null);
            try {
                SocketBinding rebound = bindLiveSocket(configuredSocketPath);
                this.socketPin = rebound.pin();
                this.liveSocketIdentity = rebound.identity();
                if (wasUnbound) {
                    LOG.warn("BIM_LW_MAC_DOCKER_SOCKET_BOUND: embedded worker bound to Docker Desktop socket");
                } else {
                    LOG.warn("BIM_LW_MAC_DOCKER_SOCKET_REBOUND: Docker Desktop socket rotated; embedded worker re-bound automatically");
                }
                return true;
            } catch (IOException unavailable) {
                return false;
            }
        }
    }

    private SocketBinding bindLiveSocket(Path socketPath) throws IOException {
        Path realSocket = canonical(socketPath);
        Stamp st = Stamp.read(realSocket);
        if ((st.mode & 0170000) != 0140000 || st.uid != uid) {
            throw new IOException("Mac engine socket is unavailable or ownership differs");
        }
        String socketFields = "MAC_DOCKER_SOCKET_V1\n" + String.join("|", Long.toString(st.dev), Long.toString(st.ino),
            Long.toString(st.uid), Long.toString(st.gid), Integer.toString(st.mode),
            Long.toString(st.ctime.to(TimeUnit.NANOSECONDS))) + "\n";
        String digest = HexFormat.of().formatHex(sha256().digest(socketFields.getBytes(StandardCharsets.US_ASCII)));
        return new SocketBinding(new FilePin(realSocket, st), digest);
    }

    private record SocketBinding(FilePin pin, String identity) { }

    private static BimLwV2AttemptOwnershipLostException wrongClaim() {
        return new BimLwV2AttemptOwnershipLostException(new IllegalStateException("Wrong Mac attempt or source"));
    }

    private record Settings(Properties properties) {
        String value(String key) {
            var text = properties.getProperty("mac.ifc." + key);
            if (text == null || text.isBlank() || !text.equals(text.trim())) throw new IllegalArgumentException("Missing Mac setting " + key);
            return text;
        }
        long number(String key) { return Long.parseLong(value(key)); }
        Path path(String key) throws IOException { return canonical(Path.of(value(key))); }
    }

    private static Path canonical(Path path) throws IOException {
        if (!path.isAbsolute() || !path.equals(path.toRealPath())) throw new IOException("Noncanonical Mac worker path");
        return path;
    }

    private record Stamp(long dev, long ino, long uid, long gid, int mode, long size, FileTime ctime, FileTime mtime) {
        static Stamp read(Path path) throws IOException {
            var a = Files.readAttributes(path, "unix:dev,ino,uid,gid,mode,size,ctime,lastModifiedTime", NOFOLLOW);
            return new Stamp(((Number)a.get("dev")).longValue(), ((Number)a.get("ino")).longValue(),
                ((Number)a.get("uid")).longValue(), ((Number)a.get("gid")).longValue(), ((Number)a.get("mode")).intValue(),
                ((Number)a.get("size")).longValue(), (FileTime)a.get("ctime"), (FileTime)a.get("lastModifiedTime"));
        }
    }

    private record FilePin(Path path, Stamp stamp) {
        static FilePin regular(Path path) throws IOException {
            var stamp = Stamp.read(canonical(path));
            if ((stamp.mode & 0170022) != 0100000) throw new IOException("Mac worker binary or permissions differ");
            return new FilePin(path, stamp);
        }
        void verify() throws IOException {
            if (!stamp.equals(Stamp.read(path))) throw new IOException("Mac worker file identity differs");
        }
    }

    private static String pinBinary(Path path, String expected, List<FilePin> pins) throws IOException {
        var pin = FilePin.regular(path);
        var hash = sha256();
        try (InputStream input = Files.newInputStream(path, NOFOLLOW)) {
            byte[] buffer = new byte[64 * 1024];
            for (int n; (n = input.read(buffer)) != -1;) hash.update(buffer, 0, n);
        }
        byte[] digest = hash.digest();
        if (expected != null) requireDigest(expected, digest);
        pin.verify();
        pins.add(pin);
        return HexFormat.of().formatHex(digest);
    }

    private static void requireDigest(String expected, byte[] actual) throws IOException {
        if (expected == null || !HexFormat.of().formatHex(actual).equals(expected)) throw new IOException("Mac worker digest differs");
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private static Path runningJar() throws IOException {
        String[] args = ProcessHandle.current().info().arguments().orElse(new String[0]);
        for (int i = 0; i + 1 < args.length; i++) {
            if ("-jar".equals(args[i])) return canonical(Path.of(args[i + 1]));
        }
        // Some macOS JDKs omit process arguments. A JVM launched with -jar also sets these two launcher properties.
        String cp = System.getProperty("java.class.path", "");
        String command = System.getProperty("sun.java.command", "");
        if (cp.endsWith(".jar") && (command.equals(cp) || command.startsWith(cp + " "))) return canonical(Path.of(cp));
        throw new IOException("Mac worker requires the installed executable application JAR");
    }

    private static String bootSession() throws IOException {
        Process child = new ProcessBuilder("/usr/sbin/sysctl", "-n", "kern.bootsessionuuid").start();
        try {
            if (!child.waitFor(3, TimeUnit.SECONDS) || child.exitValue() != 0) throw new IOException("Mac boot identity unavailable");
            try (var out = child.getInputStream()) { return new String(out.readNBytes(64), StandardCharsets.US_ASCII).trim(); }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Mac boot identity read interrupted", interrupted);
        } finally {
            if (child.isAlive()) child.destroyForcibly();
        }
    }
}
