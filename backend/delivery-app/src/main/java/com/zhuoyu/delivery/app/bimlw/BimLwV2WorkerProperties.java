package com.zhuoyu.delivery.app.bimlw;

import com.sun.security.auth.module.UnixSystem;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "delivery.bim-lw.worker")
public final class BimLwV2WorkerProperties implements InitializingBean {

    @FunctionalInterface
    interface EffectiveProcessIdentity {
        ProcessIdentity read() throws Exception;
    }

    record ProcessIdentity(long uid, long gid) {}

    interface NodeIdentityFileAccess {
        Path canonicalPath(Path path) throws Exception;

        void requireTrustedAncestors(Path path) throws Exception;

        NodeIdentityRead readOnce(Path path, int maximumBytes) throws Exception;
    }

    record NodeIdentityRead(
        NodeIdentitySnapshot before,
        byte[] content,
        NodeIdentitySnapshot after
    ) {
        NodeIdentityRead {
            before = Objects.requireNonNull(before, "before");
            content = Objects.requireNonNull(content, "content").clone();
            after = Objects.requireNonNull(after, "after");
        }

        @Override
        public byte[] content() {
            return content.clone();
        }
    }

    record NodeIdentitySnapshot(
        boolean regularFile,
        boolean symbolicLink,
        Object fileKey,
        long size,
        long ownerUid,
        long hardLinkCount,
        Set<PosixFilePermission> permissions
    ) {
        NodeIdentitySnapshot {
            permissions = Set.copyOf(
                Objects.requireNonNull(permissions, "permissions")
            );
        }
    }

    private static final long MAX_POSIX_ID = 2_147_483_647L;
    private static final Pattern PINNED_IMAGE = Pattern.compile(
        "^[a-z0-9][a-z0-9./:_-]{0,255}@sha256:[a-f0-9]{64}$"
    );
    private static final Pattern IFC_BUILD = Pattern.compile(
        "^git-[a-f0-9]{40}$"
    );

    private Path runtimeExecutable;
    private Path workRoot;
    private String ifcImage;
    private String fragmentsImage;
    private String ifcWorkerBuildId;
    private String fragmentsWorkerBuildId;
    private long hostUid = -1L;
    private long hostGid = -1L;
    private int maxJobs = 1;
    private Duration leaseDuration = Duration.ofMinutes(5);
    private Duration sourceGrantTtl = Duration.ofMinutes(30);
    private Duration runtimeTimeout = Duration.ofMinutes(30);
    private Duration probeRuntimeTimeout = Duration.ofMinutes(10);
    private Duration pollDelay = Duration.ofSeconds(5);
    private Duration initialDelay = Duration.ofSeconds(30);
    private int localCleanupBatchSize = 25;
    private Duration localCleanupLeaseDuration = Duration.ofMinutes(2);
    private Duration localCleanupInitialDelay = Duration.ofSeconds(30);
    private Duration localCleanupPollDelay = Duration.ofSeconds(30);
    private Path localCleanupNodeIdentityFile;
    private final EffectiveProcessIdentity processIdentity;

    public BimLwV2WorkerProperties() {
        this(systemIdentity());
    }

    BimLwV2WorkerProperties(EffectiveProcessIdentity processIdentity) {
        this.processIdentity = java.util.Objects.requireNonNull(
            processIdentity,
            "processIdentity"
        );
    }

    static EffectiveProcessIdentity systemIdentity() {
        return BimLwV2WorkerProperties::readEffectiveIdentity;
    }

    static NodeIdentityFileAccess systemNodeIdentityFileAccess() {
        return new NodeIdentityFileAccess() {
            @Override
            public Path canonicalPath(Path path) throws Exception {
                return path.toRealPath();
            }

            @Override
            public void requireTrustedAncestors(Path path) throws Exception {
                requireRootOwnedNodeIdentityAncestors(path);
            }

            @Override
            public NodeIdentityRead readOnce(Path path, int maximumBytes)
                throws Exception {
                Path parent = Objects.requireNonNull(
                    path.getParent(),
                    "identity parent"
                );
                Path fileName = Objects.requireNonNull(
                    path.getFileName(),
                    "identity filename"
                );
                NodeIdentitySnapshot before = inspectNodeIdentity(path);
                try (DirectoryStream<Path> openedParent =
                    Files.newDirectoryStream(parent)) {
                    if (!(openedParent instanceof SecureDirectoryStream<Path>
                        secureParent)) {
                        throw new IllegalStateException(
                            "secure directory handles unavailable"
                        );
                    }
                    Set<OpenOption> options = Set.of(
                        StandardOpenOption.READ,
                        LinkOption.NOFOLLOW_LINKS
                    );
                    byte[] content;
                    try (SeekableByteChannel channel =
                        secureParent.newByteChannel(
                            fileName,
                            options
                        )) {
                        content = readAtMost(channel, maximumBytes);
                    }
                    NodeIdentitySnapshot after = inspectNodeIdentity(path);
                    return new NodeIdentityRead(before, content, after);
                }
            }
        };
    }

    public Path getRuntimeExecutable() {
        return runtimeExecutable;
    }

    public void setRuntimeExecutable(Path runtimeExecutable) {
        this.runtimeExecutable = runtimeExecutable;
    }

    public Path getWorkRoot() {
        return workRoot;
    }

    public void setWorkRoot(Path workRoot) {
        this.workRoot = workRoot;
    }

    public String getIfcImage() {
        return ifcImage;
    }

    public void setIfcImage(String ifcImage) {
        this.ifcImage = ifcImage;
    }

    public String getFragmentsImage() {
        return fragmentsImage;
    }

    public void setFragmentsImage(String fragmentsImage) {
        this.fragmentsImage = fragmentsImage;
    }

    public String getIfcWorkerBuildId() {
        return ifcWorkerBuildId;
    }

    public void setIfcWorkerBuildId(String ifcWorkerBuildId) {
        this.ifcWorkerBuildId = ifcWorkerBuildId;
    }

    public String getFragmentsWorkerBuildId() {
        return fragmentsWorkerBuildId;
    }

    public void setFragmentsWorkerBuildId(String fragmentsWorkerBuildId) {
        this.fragmentsWorkerBuildId = fragmentsWorkerBuildId;
    }

    public long getHostUid() {
        return hostUid;
    }

    public void setHostUid(long hostUid) {
        this.hostUid = hostUid;
    }

    public long getHostGid() {
        return hostGid;
    }

    public void setHostGid(long hostGid) {
        this.hostGid = hostGid;
    }

    public int getMaxJobs() {
        return maxJobs;
    }

    public void setMaxJobs(int maxJobs) {
        this.maxJobs = maxJobs;
    }

    public Duration getLeaseDuration() {
        return leaseDuration;
    }

    public void setLeaseDuration(Duration leaseDuration) {
        this.leaseDuration = leaseDuration;
    }

    public Duration getSourceGrantTtl() {
        return sourceGrantTtl;
    }

    public void setSourceGrantTtl(Duration sourceGrantTtl) {
        this.sourceGrantTtl = sourceGrantTtl;
    }

    public Duration getRuntimeTimeout() {
        return runtimeTimeout;
    }

    public void setRuntimeTimeout(Duration runtimeTimeout) {
        this.runtimeTimeout = runtimeTimeout;
    }

    public Duration getProbeRuntimeTimeout() {
        return probeRuntimeTimeout;
    }

    public void setProbeRuntimeTimeout(Duration probeRuntimeTimeout) {
        this.probeRuntimeTimeout = probeRuntimeTimeout;
    }

    public Duration getPollDelay() {
        return pollDelay;
    }

    public void setPollDelay(Duration pollDelay) {
        this.pollDelay = pollDelay;
    }

    public Duration getInitialDelay() {
        return initialDelay;
    }

    public void setInitialDelay(Duration initialDelay) {
        this.initialDelay = initialDelay;
    }

    public int getLocalCleanupBatchSize() {
        return localCleanupBatchSize;
    }

    public void setLocalCleanupBatchSize(int localCleanupBatchSize) {
        this.localCleanupBatchSize = localCleanupBatchSize;
    }

    public Duration getLocalCleanupLeaseDuration() {
        return localCleanupLeaseDuration;
    }

    public void setLocalCleanupLeaseDuration(
        Duration localCleanupLeaseDuration
    ) {
        this.localCleanupLeaseDuration = localCleanupLeaseDuration;
    }

    public Duration getLocalCleanupInitialDelay() {
        return localCleanupInitialDelay;
    }

    public void setLocalCleanupInitialDelay(
        Duration localCleanupInitialDelay
    ) {
        this.localCleanupInitialDelay = localCleanupInitialDelay;
    }

    public Duration getLocalCleanupPollDelay() {
        return localCleanupPollDelay;
    }

    public void setLocalCleanupPollDelay(Duration localCleanupPollDelay) {
        this.localCleanupPollDelay = localCleanupPollDelay;
    }

    public Path getLocalCleanupNodeIdentityFile() {
        return localCleanupNodeIdentityFile;
    }

    String localCleanupNodeIdHash() {
        return localCleanupNodeIdHash(systemNodeIdentityFileAccess());
    }

    /**
     * Reads a root-controlled, world-readable identity seed. The seed is not
     * an authentication credential: 0444 is intentional because the Java
     * worker runs as a dedicated non-root UID, while root ownership prevents
     * that worker from changing its durable node identity.
     */
    String localCleanupNodeIdHash(NodeIdentityFileAccess access) {
        Objects.requireNonNull(access, "access");
        try {
            Path configured = Objects.requireNonNull(
                localCleanupNodeIdentityFile,
                "localCleanupNodeIdentityFile"
            );
            if (!configured.equals(access.canonicalPath(configured))) {
                throw new IllegalStateException("identity path changed");
            }
            access.requireTrustedAncestors(configured);
            NodeIdentityRead read = access.readOnce(configured, 65);
            NodeIdentitySnapshot before = read.before();
            requireSecureNodeIdentity(before);
            byte[] rawIdentity = read.content();
            NodeIdentitySnapshot after = read.after();
            requireSecureNodeIdentity(after);
            if (
                rawIdentity.length != 64
                    || !Objects.equals(before.fileKey(), after.fileKey())
                    || before.size() != after.size()
            ) {
                throw new IllegalStateException("identity changed");
            }
            String identity = new String(
                rawIdentity,
                StandardCharsets.US_ASCII
            );
            if (!identity.matches("[a-f0-9]{64}")) {
                throw new IllegalStateException("identity content invalid");
            }
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(rawIdentity)
            );
        } catch (Exception failure) {
            throw new IllegalStateException(
                "BIM_LW_LOCAL_CLEANUP_NODE_IDENTITY_INVALID"
            );
        }
    }

    private static void requireSecureNodeIdentity(
        NodeIdentitySnapshot snapshot
    ) {
        if (
            !snapshot.regularFile()
                || snapshot.symbolicLink()
                || snapshot.fileKey() == null
                || snapshot.size() != 64L
                || snapshot.ownerUid() != 0L
                || snapshot.hardLinkCount() != 1L
                || !snapshot.permissions().equals(
                    Set.of(
                        PosixFilePermission.OWNER_READ,
                        PosixFilePermission.GROUP_READ,
                        PosixFilePermission.OTHERS_READ
                    )
                )
        ) {
            throw new IllegalStateException("identity metadata invalid");
        }
    }

    private static NodeIdentitySnapshot inspectNodeIdentity(Path path)
        throws Exception {
        BasicFileAttributes attributes = Files.readAttributes(
            path,
            BasicFileAttributes.class,
            LinkOption.NOFOLLOW_LINKS
        );
        return new NodeIdentitySnapshot(
            attributes.isRegularFile(),
            attributes.isSymbolicLink(),
            attributes.fileKey(),
            attributes.size(),
            ((Number) Files.getAttribute(
                path,
                "unix:uid",
                LinkOption.NOFOLLOW_LINKS
            )).longValue(),
            ((Number) Files.getAttribute(
                path,
                "unix:nlink",
                LinkOption.NOFOLLOW_LINKS
            )).longValue(),
            Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS)
        );
    }

    private static byte[] readAtMost(
        SeekableByteChannel channel,
        int maximumBytes
    ) throws Exception {
        if (maximumBytes < 1) {
            throw new IllegalArgumentException("maximumBytes");
        }
        ByteBuffer buffer = ByteBuffer.allocate(maximumBytes);
        while (buffer.hasRemaining() && channel.read(buffer) >= 0) {
            // Keep reading the same pinned file handle until EOF or bound.
        }
        byte[] result = new byte[buffer.position()];
        buffer.flip();
        buffer.get(result);
        return result;
    }

    private static void requireRootOwnedNodeIdentityAncestors(Path target)
        throws Exception {
        Path ancestor = target.getParent();
        while (ancestor != null) {
            if (
                Files.isSymbolicLink(ancestor)
                    || !Files.isDirectory(
                        ancestor,
                        LinkOption.NOFOLLOW_LINKS
                    )
                    || !ancestor.toRealPath().equals(
                        ancestor.toAbsolutePath().normalize()
                    )
                    || ((Number) Files.getAttribute(
                        ancestor,
                        "unix:uid",
                        LinkOption.NOFOLLOW_LINKS
                    )).longValue() != 0L
            ) {
                throw new IllegalStateException(
                    "identity ancestor is not root controlled"
                );
            }
            Set<PosixFilePermission> permissions =
                Files.getPosixFilePermissions(
                    ancestor,
                    LinkOption.NOFOLLOW_LINKS
                );
            if (
                permissions.contains(PosixFilePermission.GROUP_WRITE)
                    || permissions.contains(
                        PosixFilePermission.OTHERS_WRITE
                    )
            ) {
                throw new IllegalStateException(
                    "identity ancestor is externally writable"
                );
            }
            ancestor = ancestor.getParent();
        }
    }

    public void setLocalCleanupNodeIdentityFile(
        Path localCleanupNodeIdentityFile
    ) {
        this.localCleanupNodeIdentityFile = localCleanupNodeIdentityFile;
    }

    @Override
    public void afterPropertiesSet() {
        validate();
    }

    public void validate() {
        validateRuntimeExecutable();
        if (!PINNED_IMAGE.matcher(ifcImage == null ? "" : ifcImage).matches()) {
            throw new IllegalStateException(
                "delivery.bim-lw.worker.ifc-image must be pinned by @sha256"
            );
        }
        if (
            !PINNED_IMAGE.matcher(
                fragmentsImage == null ? "" : fragmentsImage
            ).matches()
        ) {
            throw new IllegalStateException(
                "delivery.bim-lw.worker.fragments-image must be pinned by @sha256"
            );
        }
        if (
            !IFC_BUILD.matcher(
                ifcWorkerBuildId == null ? "" : ifcWorkerBuildId
            ).matches()
        ) {
            throw new IllegalStateException(
                "delivery.bim-lw.worker.ifc-worker-build-id must be git- plus 40 lowercase hex characters"
            );
        }
        String fragmentsDigest = fragmentsImage.substring(
            fragmentsImage.lastIndexOf('@') + 1
        );
        if (!fragmentsDigest.equals(fragmentsWorkerBuildId)) {
            throw new IllegalStateException(
                "delivery.bim-lw.worker.fragments-worker-build-id must exactly equal the fragments image digest"
            );
        }
        if (hostUid <= 0L || hostUid > MAX_POSIX_ID) {
            throw new IllegalStateException(
                "delivery.bim-lw.worker.host-uid must be between 1 and 2147483647"
            );
        }
        if (hostGid <= 0L || hostGid > MAX_POSIX_ID) {
            throw new IllegalStateException(
                "delivery.bim-lw.worker.host-gid must be between 1 and 2147483647"
            );
        }
        validateEffectiveProcessIdentity();
        if (maxJobs < 1 || maxJobs > 8) {
            throw new IllegalStateException(
                "delivery.bim-lw.worker.max-jobs must be between 1 and 8"
            );
        }
        requireDurationBetween(
            leaseDuration,
            Duration.ofSeconds(30),
            Duration.ofHours(1),
            "lease-duration"
        );
        requireDurationBetween(
            sourceGrantTtl,
            Duration.ofSeconds(30),
            Duration.ofHours(2),
            "source-grant-ttl"
        );
        requireDurationBetween(
            runtimeTimeout,
            Duration.ofSeconds(1),
            Duration.ofHours(2),
            "runtime-timeout"
        );
        requireDurationBetween(
            probeRuntimeTimeout,
            Duration.ofSeconds(1),
            Duration.ofMinutes(15),
            "probe-runtime-timeout"
        );
        requireDurationBetween(
            pollDelay,
            Duration.ofMillis(100),
            Duration.ofMinutes(5),
            "poll-delay"
        );
        requireDurationBetween(
            initialDelay,
            Duration.ofSeconds(1),
            Duration.ofMinutes(10),
            "initial-delay"
        );
        if (localCleanupBatchSize < 1 || localCleanupBatchSize > 100) {
            throw new IllegalStateException(
                "delivery.bim-lw.worker.local-cleanup-batch-size must be between 1 and 100"
            );
        }
        requireDurationBetween(
            localCleanupLeaseDuration,
            Duration.ofSeconds(10),
            Duration.ofHours(1),
            "local-cleanup-lease-duration"
        );
        requireDurationBetween(
            localCleanupInitialDelay,
            Duration.ofSeconds(1),
            Duration.ofMinutes(10),
            "local-cleanup-initial-delay"
        );
        requireDurationBetween(
            localCleanupPollDelay,
            Duration.ofSeconds(1),
            Duration.ofMinutes(10),
            "local-cleanup-poll-delay"
        );
        if (leaseDuration.getNano() != 0) {
            throw new IllegalStateException(
                "delivery.bim-lw.worker.lease-duration must use whole seconds"
            );
        }
        if (localCleanupLeaseDuration.getNano() != 0) {
            throw new IllegalStateException(
                "delivery.bim-lw.worker.local-cleanup-lease-duration must use whole seconds"
            );
        }
        validateLocalCleanupNodeIdentityPath();
        validateWorkRoot();
    }

    public Path attemptsRoot() {
        return workRoot.resolve("attempts");
    }

    public Path probeRoot() {
        return workRoot.resolve("probe");
    }

    public Path homeRoot() {
        return workRoot.resolve("home");
    }

    public Path xdgRoot() {
        return workRoot.resolve("xdg");
    }

    private static void requireDurationBetween(
        Duration value,
        Duration minimum,
        Duration maximum,
        String property
    ) {
        if (
            value == null
                || value.compareTo(minimum) < 0
                || value.compareTo(maximum) > 0
        ) {
            throw new IllegalStateException(
                "delivery.bim-lw.worker." + property + " is outside its safe bounds"
            );
        }
    }

    private void validateLocalCleanupNodeIdentityPath() {
        try {
            if (
                localCleanupNodeIdentityFile == null
                    || !localCleanupNodeIdentityFile.isAbsolute()
            ) {
                throw new IllegalStateException("not absolute");
            }
            Path configured = localCleanupNodeIdentityFile.normalize();
            if (!configured.equals(localCleanupNodeIdentityFile)) {
                throw new IllegalStateException("not normalized");
            }
            Path canonical = configured.toRealPath();
            if (!canonical.equals(configured)) {
                throw new IllegalStateException("not canonical");
            }
            localCleanupNodeIdentityFile = canonical;
        } catch (Exception failure) {
            throw new IllegalStateException(
                "delivery.bim-lw.worker.local-cleanup-node-identity-file must be an absolute canonical path"
            );
        }
    }

    private void validateWorkRoot() {
        try {
            if (
                workRoot == null
                    || !workRoot.isAbsolute()
                    || workRoot.normalize().getParent() == null
                    || Files.isSymbolicLink(workRoot)
                    || !Files.isDirectory(workRoot, LinkOption.NOFOLLOW_LINKS)
            ) {
                throw new IllegalStateException("invalid work root");
            }
            Path requested = workRoot.toAbsolutePath().normalize();
            Path real = requirePrivateDirectory(requested);
            requireTrustedAncestorChain(real, "work-root");
            requirePrivateDirectory(real.resolve("attempts"));
            requirePrivateDirectory(real.resolve("probe"));
            requirePrivateDirectory(real.resolve("home"));
            requirePrivateDirectory(real.resolve("xdg"));
            workRoot = real;
        } catch (Exception failure) {
            throw new IllegalStateException(
                "delivery.bim-lw.worker.work-root must be a pre-provisioned private directory owned by host-uid and host-gid",
                failure
            );
        }
    }

    private void validateEffectiveProcessIdentity() {
        try {
            ProcessIdentity effective = Objects.requireNonNull(
                processIdentity.read(),
                "effective process identity"
            );
            if (effective.uid() <= 0L || effective.uid() != hostUid) {
                throw new IllegalStateException("unsafe effective uid");
            }
            if (effective.gid() <= 0L || effective.gid() != hostGid) {
                throw new IllegalStateException("unsafe effective gid");
            }
        } catch (Exception ignored) {
            throw new IllegalStateException(
                "delivery.bim-lw.worker effective uid/gid must be non-root and exactly match host-uid/host-gid"
            );
        }
    }

    private void validateRuntimeExecutable() {
        if (
            runtimeExecutable == null
                || !runtimeExecutable.isAbsolute()
                || Files.isSymbolicLink(runtimeExecutable)
                || !Files.isRegularFile(
                    runtimeExecutable,
                    LinkOption.NOFOLLOW_LINKS
                )
                || !Files.isExecutable(runtimeExecutable)
        ) {
            throw new IllegalStateException(
                "delivery.bim-lw.worker.runtime-executable must be an absolute regular non-symlink executable file"
            );
        }
        try {
            Path real = runtimeExecutable.toRealPath();
            long ownerUid = ((Number) Files.getAttribute(
                real,
                "unix:uid",
                LinkOption.NOFOLLOW_LINKS
            )).longValue();
            if (ownerUid != hostUid) {
                throw new IllegalStateException(
                    "delivery.bim-lw.worker.runtime-executable owner must equal host-uid"
                );
            }
            Set<PosixFilePermission> permissions =
                Files.getPosixFilePermissions(real, LinkOption.NOFOLLOW_LINKS);
            if (
                permissions.contains(PosixFilePermission.GROUP_WRITE)
                    || permissions.contains(PosixFilePermission.OTHERS_WRITE)
            ) {
                throw new IllegalStateException(
                    "delivery.bim-lw.worker.runtime-executable must not be group/other writable"
                );
            }
            requireTrustedAncestorChain(real, "runtime-executable");
            runtimeExecutable = real;
        } catch (IllegalStateException known) {
            throw known;
        } catch (Exception failure) {
            throw new IllegalStateException(
                "delivery.bim-lw.worker.runtime-executable metadata could not be safely verified"
            );
        }
    }

    private static ProcessIdentity readEffectiveIdentity() throws Exception {
        Path processStatus = Path.of("/proc/self/status");
        if (Files.isRegularFile(processStatus, LinkOption.NOFOLLOW_LINKS)) {
            Long uid = null;
            Long gid = null;
            for (
                String line : Files.readAllLines(
                    processStatus,
                    StandardCharsets.US_ASCII
                )
            ) {
                if (line.startsWith("Uid:") || line.startsWith("Gid:")) {
                    String[] fields = line.trim().split("\\s+");
                    if (fields.length != 5) {
                        throw new IllegalStateException(
                            "effective process identity unavailable"
                        );
                    }
                    if (line.startsWith("Uid:")) {
                        uid = Long.parseLong(fields[2]);
                    } else {
                        gid = Long.parseLong(fields[2]);
                    }
                }
            }
            if (uid != null && gid != null) {
                return new ProcessIdentity(uid, gid);
            }
            throw new IllegalStateException(
                "effective process identity unavailable"
            );
        }
        UnixSystem unix = new UnixSystem();
        return new ProcessIdentity(unix.getUid(), unix.getGid());
    }

    private void requireTrustedAncestorChain(
        Path target,
        String property
    ) throws Exception {
        Path ancestor = target.getParent();
        while (ancestor != null) {
            if (
                Files.isSymbolicLink(ancestor)
                    || !Files.isDirectory(
                        ancestor,
                        LinkOption.NOFOLLOW_LINKS
                    )
                    || !ancestor.toRealPath().equals(
                        ancestor.toAbsolutePath().normalize()
                    )
            ) {
                throw new IllegalStateException(
                    property + " has an untrusted ancestor"
                );
            }
            long ownerUid = ((Number) Files.getAttribute(
                ancestor,
                "unix:uid",
                LinkOption.NOFOLLOW_LINKS
            )).longValue();
            if (ownerUid != 0L && ownerUid != hostUid) {
                throw new IllegalStateException(
                    property + " ancestor owner is untrusted"
                );
            }
            Set<PosixFilePermission> permissions =
                Files.getPosixFilePermissions(
                    ancestor,
                    LinkOption.NOFOLLOW_LINKS
                );
            boolean externallyWritable =
                permissions.contains(PosixFilePermission.GROUP_WRITE)
                    || permissions.contains(
                        PosixFilePermission.OTHERS_WRITE
                    );
            if (externallyWritable && !hasStickyBit(ancestor)) {
                throw new IllegalStateException(
                    property + " ancestor is externally writable"
                );
            }
            ancestor = ancestor.getParent();
        }
    }

    private static boolean hasStickyBit(Path directory) throws Exception {
        int mode = ((Number) Files.getAttribute(
            directory,
            "unix:mode",
            LinkOption.NOFOLLOW_LINKS
        )).intValue();
        return (mode & 01000) != 0;
    }

    private Path requirePrivateDirectory(Path requested) throws Exception {
        if (
            Files.isSymbolicLink(requested)
                || !Files.isDirectory(requested, LinkOption.NOFOLLOW_LINKS)
        ) {
            throw new IllegalStateException("missing private directory");
        }
        Path normalized = requested.toAbsolutePath().normalize();
        Path real = normalized.toRealPath();
        if (!real.equals(normalized)) {
            throw new IllegalStateException("aliased private directory");
        }
        Set<PosixFilePermission> expected = Set.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE,
            PosixFilePermission.OWNER_EXECUTE
        );
        if (!Files.getPosixFilePermissions(real).equals(expected)) {
            throw new IllegalStateException("non-private directory");
        }
        long ownerUid = ((Number) Files.getAttribute(real, "unix:uid"))
            .longValue();
        long ownerGid = ((Number) Files.getAttribute(real, "unix:gid"))
            .longValue();
        if (ownerUid != hostUid || ownerGid != hostGid) {
            throw new IllegalStateException("private directory owner mismatch");
        }
        return real;
    }

}
