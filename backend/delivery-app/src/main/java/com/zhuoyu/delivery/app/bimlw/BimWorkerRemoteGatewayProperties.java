package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerUploadContracts;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerArtifactUploadService;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerSourceTransferService;
import com.zhuoyu.delivery.visualization.bimlw.transfer.control.BimWorkerRemoteControlPolicy;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.util.Base64;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Fail-closed limits and local trust roots for the remote BIM worker gateway.
 * Raw secrets and physical paths are never returned by its HTTP contracts.
 */
@ConfigurationProperties(prefix = "delivery.bim-lw.remote-gateway")
public final class BimWorkerRemoteGatewayProperties
    implements InitializingBean {

    private static final long MIB = 1024L * 1024L;
    private static final long GIB = 1024L * MIB;
    private static final Pattern SHA_256 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern OCI_SHA_256 = Pattern.compile(
        "sha256:[0-9a-f]{64}"
    );
    private static final Pattern PINNED_IMAGE = Pattern.compile(
        "^[a-z0-9][a-z0-9./:_-]{0,255}@sha256:[a-f0-9]{64}$"
    );
    private static final Set<PosixFilePermission> GROUP_OR_OTHER = Set.of(
        PosixFilePermission.GROUP_READ,
        PosixFilePermission.GROUP_WRITE,
        PosixFilePermission.GROUP_EXECUTE,
        PosixFilePermission.OTHERS_READ,
        PosixFilePermission.OTHERS_WRITE,
        PosixFilePermission.OTHERS_EXECUTE
    );

    private boolean enabled;
    private String tokenHmacKeyBase64;
    private Path stagingRoot;
    private Path publicationRoot;
    private String publisherInstanceId;
    private String expectedAgentBuildDigest;
    private String workerBuildId;
    private String converterVersion;
    private String providerVersion;
    private String configDigest;
    private int leaseSeconds = 300;
    private Duration ticketTtl = Duration.ofMinutes(2);
    private Duration transferSessionTtl = Duration.ofMinutes(15);
    private Duration uploadSessionTtl = Duration.ofMinutes(30);
    private Duration maxClockSkew = Duration.ofMinutes(2);
    private Duration replayRetention = Duration.ofHours(1);
    private Duration cleanupAuthorizationTtl = Duration.ofMinutes(15);
    private Duration publicationReservationTtl = Duration.ofMinutes(5);
    private int maxTickets = 32;
    private int maxTransferSessions = 8;
    private int maxConcurrentRanges = 2;
    private int uploadPartSizeBytes = 8 * (int) MIB;
    private int maxUploadSessions = 4;
    private int maxConcurrentParts = 2;
    private int maxConcurrentPartsPerSession = 2;
    private long maxPackageBytes = GIB;
    private Path fragmentsProbeDockerExecutable;
    private String fragmentsProbeImage;
    private Duration fragmentsProbeTimeout = Duration.ofMinutes(10);

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getTokenHmacKeyBase64() {
        return tokenHmacKeyBase64;
    }

    public void setTokenHmacKeyBase64(String tokenHmacKeyBase64) {
        this.tokenHmacKeyBase64 = tokenHmacKeyBase64;
    }

    public Path getStagingRoot() {
        return stagingRoot;
    }

    public void setStagingRoot(Path stagingRoot) {
        this.stagingRoot = stagingRoot;
    }

    public Path getPublicationRoot() {
        return publicationRoot;
    }

    public void setPublicationRoot(Path publicationRoot) {
        this.publicationRoot = publicationRoot;
    }

    public String getPublisherInstanceId() {
        return publisherInstanceId;
    }

    public void setPublisherInstanceId(String publisherInstanceId) {
        this.publisherInstanceId = publisherInstanceId;
    }

    public String getExpectedAgentBuildDigest() {
        return expectedAgentBuildDigest;
    }

    public void setExpectedAgentBuildDigest(String value) {
        this.expectedAgentBuildDigest = value;
    }

    public String getWorkerBuildId() {
        return workerBuildId;
    }

    public void setWorkerBuildId(String workerBuildId) {
        this.workerBuildId = workerBuildId;
    }

    public String getConverterVersion() {
        return converterVersion;
    }

    public void setConverterVersion(String converterVersion) {
        this.converterVersion = converterVersion;
    }

    public String getProviderVersion() {
        return providerVersion;
    }

    public void setProviderVersion(String providerVersion) {
        this.providerVersion = providerVersion;
    }

    public String getConfigDigest() {
        return configDigest;
    }

    public void setConfigDigest(String configDigest) {
        this.configDigest = configDigest;
    }

    public int getLeaseSeconds() {
        return leaseSeconds;
    }

    public void setLeaseSeconds(int leaseSeconds) {
        this.leaseSeconds = leaseSeconds;
    }

    public Duration getTicketTtl() {
        return ticketTtl;
    }

    public void setTicketTtl(Duration ticketTtl) {
        this.ticketTtl = ticketTtl;
    }

    public Duration getTransferSessionTtl() {
        return transferSessionTtl;
    }

    public void setTransferSessionTtl(Duration transferSessionTtl) {
        this.transferSessionTtl = transferSessionTtl;
    }

    public Duration getUploadSessionTtl() {
        return uploadSessionTtl;
    }

    public void setUploadSessionTtl(Duration uploadSessionTtl) {
        this.uploadSessionTtl = uploadSessionTtl;
    }

    public Duration getMaxClockSkew() {
        return maxClockSkew;
    }

    public void setMaxClockSkew(Duration maxClockSkew) {
        this.maxClockSkew = maxClockSkew;
    }

    public Duration getReplayRetention() {
        return replayRetention;
    }

    public void setReplayRetention(Duration replayRetention) {
        this.replayRetention = replayRetention;
    }

    public Duration getCleanupAuthorizationTtl() {
        return cleanupAuthorizationTtl;
    }

    public void setCleanupAuthorizationTtl(Duration cleanupAuthorizationTtl) {
        this.cleanupAuthorizationTtl = cleanupAuthorizationTtl;
    }

    public Duration getPublicationReservationTtl() {
        return publicationReservationTtl;
    }

    public void setPublicationReservationTtl(Duration value) {
        this.publicationReservationTtl = value;
    }

    public int getMaxTickets() {
        return maxTickets;
    }

    public void setMaxTickets(int maxTickets) {
        this.maxTickets = maxTickets;
    }

    public int getMaxTransferSessions() {
        return maxTransferSessions;
    }

    public void setMaxTransferSessions(int maxTransferSessions) {
        this.maxTransferSessions = maxTransferSessions;
    }

    public int getMaxConcurrentRanges() {
        return maxConcurrentRanges;
    }

    public void setMaxConcurrentRanges(int maxConcurrentRanges) {
        this.maxConcurrentRanges = maxConcurrentRanges;
    }

    public int getUploadPartSizeBytes() {
        return uploadPartSizeBytes;
    }

    public void setUploadPartSizeBytes(int uploadPartSizeBytes) {
        this.uploadPartSizeBytes = uploadPartSizeBytes;
    }

    public int getMaxUploadSessions() {
        return maxUploadSessions;
    }

    public void setMaxUploadSessions(int maxUploadSessions) {
        this.maxUploadSessions = maxUploadSessions;
    }

    public int getMaxConcurrentParts() {
        return maxConcurrentParts;
    }

    public void setMaxConcurrentParts(int maxConcurrentParts) {
        this.maxConcurrentParts = maxConcurrentParts;
    }

    public int getMaxConcurrentPartsPerSession() {
        return maxConcurrentPartsPerSession;
    }

    public void setMaxConcurrentPartsPerSession(int value) {
        this.maxConcurrentPartsPerSession = value;
    }

    public long getMaxPackageBytes() {
        return maxPackageBytes;
    }

    public void setMaxPackageBytes(long maxPackageBytes) {
        this.maxPackageBytes = maxPackageBytes;
    }

    public Path getFragmentsProbeDockerExecutable() {
        return fragmentsProbeDockerExecutable;
    }

    public void setFragmentsProbeDockerExecutable(Path value) {
        this.fragmentsProbeDockerExecutable = value;
    }

    public String getFragmentsProbeImage() {
        return fragmentsProbeImage;
    }

    public void setFragmentsProbeImage(String value) {
        this.fragmentsProbeImage = value;
    }

    public Duration getFragmentsProbeTimeout() {
        return fragmentsProbeTimeout;
    }

    public void setFragmentsProbeTimeout(Duration value) {
        this.fragmentsProbeTimeout = value;
    }

    public byte[] tokenHmacKey() {
        String encoded = requireText(
            tokenHmacKeyBase64,
            "token-hmac-key-base64"
        );
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(encoded);
        } catch (IllegalArgumentException invalid) {
            throw invalid("token-hmac-key-base64 must be valid Base64");
        }
        if (decoded.length < 32 || allBytesEqual(decoded)) {
            throw invalid(
                "token-hmac-key-base64 must decode to a strong 32-byte secret"
            );
        }
        return decoded.clone();
    }

    public Path trustedStagingRoot() {
        return requirePrivateRoot(stagingRoot, "staging-root");
    }

    public Path trustedPublicationRoot() {
        return requirePrivateRoot(publicationRoot, "publication-root");
    }

    public String publisherInstanceIdentity() {
        return requireText(publisherInstanceId, "publisher-instance-id");
    }

    public BimWorkerRemoteControlPolicy controlPolicy() {
        try {
            return new BimWorkerRemoteControlPolicy(
                digest(expectedAgentBuildDigest, "expected-agent-build-digest"),
                immutableDigest(workerBuildId, "worker-build-id"),
                requireText(converterVersion, "converter-version"),
                immutableDigest(providerVersion, "provider-version"),
                digest(configDigest, "config-digest"),
                leaseSeconds
            );
        } catch (IllegalArgumentException invalid) {
            throw invalid("remote control policy is unsafe", invalid);
        }
    }

    public BimWorkerSourceTransferService.Limits transferLimits() {
        requireDuration(ticketTtl, Duration.ofMinutes(5), "ticket-ttl");
        requireDuration(
            transferSessionTtl,
            Duration.ofMinutes(30),
            "transfer-session-ttl"
        );
        requireDuration(maxClockSkew, Duration.ofMinutes(5), "max-clock-skew");
        requireRange(maxTickets, 1, 512, "max-tickets");
        requireRange(maxTransferSessions, 1, 64, "max-transfer-sessions");
        requireRange(maxConcurrentRanges, 1, 16, "max-concurrent-ranges");
        return new BimWorkerSourceTransferService.Limits(
            ticketTtl,
            transferSessionTtl,
            maxClockSkew,
            maxTickets,
            maxTransferSessions,
            maxConcurrentRanges
        );
    }

    public BimWorkerArtifactUploadService.Limits uploadLimits() {
        requireDuration(
            uploadSessionTtl,
            Duration.ofHours(1),
            "upload-session-ttl"
        );
        requireDuration(maxClockSkew, Duration.ofMinutes(5), "max-clock-skew");
        requireRange(
            uploadPartSizeBytes,
            5 * (int) MIB,
            64 * (int) MIB,
            "upload-part-size-bytes"
        );
        requireRange(maxUploadSessions, 1, 32, "max-upload-sessions");
        requireRange(maxConcurrentParts, 1, 16, "max-concurrent-parts");
        requireRange(
            maxConcurrentPartsPerSession,
            1,
            Math.min(4, maxConcurrentParts),
            "max-concurrent-parts-per-session"
        );
        if (maxPackageBytes < 64 * MIB || maxPackageBytes > 2 * GIB) {
            throw invalid(
                "max-package-bytes must be between 64 MiB and 2 GiB"
            );
        }
        return new BimWorkerArtifactUploadService.Limits(
            uploadSessionTtl,
            maxClockSkew,
            uploadPartSizeBytes,
            maxUploadSessions,
            maxConcurrentParts,
            maxConcurrentPartsPerSession,
            uploadSlotLimits(),
            maxPackageBytes
        );
    }

    public Duration validatedReplayRetention() {
        return requireDuration(
            replayRetention,
            Duration.ofDays(30),
            "replay-retention"
        );
    }

    public Duration validatedCleanupAuthorizationTtl() {
        return requireDuration(
            cleanupAuthorizationTtl,
            Duration.ofHours(1),
            "cleanup-authorization-ttl"
        );
    }

    public Duration validatedPublicationReservationTtl() {
        return requireDuration(
            publicationReservationTtl,
            Duration.ofMinutes(30),
            "publication-reservation-ttl"
        );
    }

    public Path validatedFragmentsProbeDockerExecutable() {
        Path candidate = fragmentsProbeDockerExecutable;
        if (candidate == null || !candidate.isAbsolute()) {
            throw invalid(
                "fragments-probe-docker-executable must be an absolute executable"
            );
        }
        try {
            if (Files.isSymbolicLink(candidate)
                || !Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS)
                || !Files.isExecutable(candidate)) {
                throw invalid(
                    "fragments-probe-docker-executable must be a non-symlink executable"
                );
            }
            return candidate.toRealPath(LinkOption.NOFOLLOW_LINKS);
        } catch (IOException failure) {
            throw invalid(
                "fragments-probe-docker-executable cannot be verified",
                failure
            );
        }
    }

    public String validatedFragmentsProbeImage() {
        String value = requireText(
            fragmentsProbeImage,
            "fragments-probe-image"
        );
        if (!PINNED_IMAGE.matcher(value).matches()) {
            throw invalid(
                "fragments-probe-image must be pinned by sha256 digest"
            );
        }
        return value;
    }

    public Duration validatedFragmentsProbeTimeout() {
        return requireDuration(
            fragmentsProbeTimeout,
            Duration.ofMinutes(15),
            "fragments-probe-timeout"
        );
    }

    @Override
    public void afterPropertiesSet() {
        if (!enabled) return;
        byte[] key = tokenHmacKey();
        java.util.Arrays.fill(key, (byte) 0);
        Path staging = trustedStagingRoot();
        Path publication = trustedPublicationRoot();
        if (staging.equals(publication)
            || staging.startsWith(publication)
            || publication.startsWith(staging)) {
            throw invalid(
                "staging-root and publication-root must be separate trees"
            );
        }
        publisherInstanceIdentity();
        controlPolicy();
        transferLimits();
        uploadLimits();
        validatedReplayRetention();
        validatedCleanupAuthorizationTtl();
        validatedPublicationReservationTtl();
        validatedFragmentsProbeDockerExecutable();
        validatedFragmentsProbeImage();
        validatedFragmentsProbeTimeout();
    }

    private static Map<BimWorkerUploadContracts.UploadSlot, Long>
        uploadSlotLimits() {
        EnumMap<BimWorkerUploadContracts.UploadSlot, Long> limits =
            new EnumMap<>(BimWorkerUploadContracts.UploadSlot.class);
        for (BimWorkerUploadContracts.UploadSlot slot
            : BimWorkerUploadContracts.UploadSlot.values()) {
            long bytes = switch (slot) {
                case FRAGMENTS_MODEL -> 768 * MIB;
                case THUMBNAIL_IMAGE, PREVIEW_IMAGE -> 32 * MIB;
                case CANDIDATE_MANIFEST -> 8 * MIB;
                default -> 128 * MIB;
            };
            limits.put(slot, bytes);
        }
        return Map.copyOf(limits);
    }

    private static Path requirePrivateRoot(Path candidate, String field) {
        if (candidate == null || !candidate.isAbsolute()) {
            throw invalid(field + " must be an absolute private directory");
        }
        try {
            if (Files.isSymbolicLink(candidate)
                || !Files.isDirectory(candidate, LinkOption.NOFOLLOW_LINKS)) {
                throw invalid(field + " must be an existing non-symlink directory");
            }
            Path canonical = candidate.toRealPath(LinkOption.NOFOLLOW_LINKS);
            if (canonical.getParent() == null) {
                throw invalid(field + " must not be a filesystem root");
            }
            Set<PosixFilePermission> permissions =
                Files.getPosixFilePermissions(canonical, LinkOption.NOFOLLOW_LINKS);
            if (permissions.stream().anyMatch(GROUP_OR_OTHER::contains)) {
                throw invalid(field + " must be owner-only");
            }
            return canonical;
        } catch (IOException | UnsupportedOperationException failure) {
            throw invalid(field + " cannot be proven private", failure);
        }
    }

    private static String digest(String value, String field) {
        String safe = requireText(value, field);
        if (!SHA_256.matcher(safe).matches()) {
            throw invalid(field + " must be a lowercase SHA-256 digest");
        }
        return safe;
    }

    private static String immutableDigest(String value, String field) {
        String safe = requireText(value, field);
        if (!OCI_SHA_256.matcher(safe).matches()) {
            throw invalid(field + " must be an immutable sha256 digest");
        }
        return safe;
    }

    private static boolean allBytesEqual(byte[] value) {
        if (value.length < 2) return true;
        for (int index = 1; index < value.length; index++) {
            if (value[index] != value[0]) return false;
        }
        return true;
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank() || value.length() > 128) {
            throw invalid(field + " must contain between 1 and 128 characters");
        }
        return value.trim();
    }

    private static Duration requireDuration(
        Duration value,
        Duration maximum,
        String field
    ) {
        Duration safe = Objects.requireNonNull(value, field);
        if (safe.isZero()
            || safe.isNegative()
            || safe.compareTo(maximum) > 0) {
            throw invalid(field + " must be positive and no greater than " + maximum);
        }
        return safe;
    }

    private static void requireRange(
        int value,
        int minimum,
        int maximum,
        String field
    ) {
        if (value < minimum || value > maximum) {
            throw invalid(
                field + " must be between " + minimum + " and " + maximum
            );
        }
    }

    private static IllegalStateException invalid(String message) {
        return new IllegalStateException(
            "BIM_WORKER_REMOTE_GATEWAY_CONFIGURATION_INVALID: " + message
        );
    }

    private static IllegalStateException invalid(
        String message,
        Throwable cause
    ) {
        return new IllegalStateException(
            "BIM_WORKER_REMOTE_GATEWAY_CONFIGURATION_INVALID: " + message,
            cause
        );
    }
}
