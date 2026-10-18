package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BimLwV2WorkerPropertiesTest {

    private static final String IFC_IMAGE =
        "zhuoyu-ifc-worker@sha256:c0905b8867e4ceee024063351479493454f6fe9bb35fc4ae8bb35a5259550ab2";
    private static final String FRAGMENTS_IMAGE =
        "zhuoyu-bim-fragments-worker@sha256:e828d3b1f631246bb3ecdec5c32aa02922eb9f12a22a937261e308bed583d30a";
    private static final String IFC_BUILD =
        "git-366332f6493b848617d9a76746f40c3b0db183a9";
    private static final String FRAGMENTS_BUILD =
        "sha256:e828d3b1f631246bb3ecdec5c32aa02922eb9f12a22a937261e308bed583d30a";

    @TempDir
    Path temporaryDirectory;

    @Test
    void applicationConfigurationHasOneAuditableWorkerEnableSwitch()
        throws Exception {
        try (var input = getClass().getResourceAsStream("/application.yml")) {
            assertThat(input).isNotNull();
            String source = new String(
                input.readAllBytes(),
                java.nio.charset.StandardCharsets.UTF_8
            );
            assertThat(source)
                .contains(
                    "worker: ${DELIVERY_BIM_LW_ACTIVATION_WORKER:false}",
                    "source-grant-ttl: ${DELIVERY_BIM_LW_WORKER_SOURCE_GRANT_TTL:PT30M}"
                )
                .doesNotContain(
                    "BIM_LW_WORKER_ENABLED",
                    "DELIVERY_BIM_LW_WORKER_ENABLED"
                );
        }
    }

    @Test
    void enabledWorkerRequiresARuntimeExecutable() {
        BimLwV2WorkerProperties properties = new BimLwV2WorkerProperties();

        assertThatIllegalStateException()
            .isThrownBy(properties::validate)
            .withMessageContaining("runtime-executable");
    }

    @Test
    void enabledWorkerRequiresAnAbsoluteWorkRoot() throws Exception {
        BimLwV2WorkerProperties properties = baseProperties();
        properties.setWorkRoot(null);

        assertThatIllegalStateException()
            .isThrownBy(properties::validate)
            .withMessageContaining("work-root");
    }

    @Test
    void cleanupNodeIdentityConfigurationMustUseAnAbsoluteCanonicalPath()
        throws Exception {
        BimLwV2WorkerProperties properties = baseProperties();
        properties.setLocalCleanupNodeIdentityFile(
            Path.of("relative-cleanup-node-id")
        );

        assertThatIllegalStateException()
            .isThrownBy(properties::validate)
            .withMessageContaining("local-cleanup-node-identity-file")
            .withMessageContaining("absolute canonical");
    }

    @Test
    void cleanupNodeIdentityCanUseAnInjectedSecureFileProbeInTests()
        throws Exception {
        BimLwV2WorkerProperties properties = baseProperties();
        Path identity = properties.getLocalCleanupNodeIdentityFile();
        var snapshot = new BimLwV2WorkerProperties.NodeIdentitySnapshot(
            true,
            false,
            "stable-file-key",
            64L,
            0L,
            1L,
            Set.of(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.GROUP_READ,
                PosixFilePermission.OTHERS_READ
            )
        );
        var probe = new BimLwV2WorkerProperties.NodeIdentityFileAccess() {
            @Override
            public Path canonicalPath(Path path) {
                return identity;
            }

            @Override
            public void requireTrustedAncestors(Path path) {}

            @Override
            public BimLwV2WorkerProperties.NodeIdentityRead readOnce(
                Path path,
                int maximumBytes
            ) {
                return new BimLwV2WorkerProperties.NodeIdentityRead(
                    snapshot,
                    "a".repeat(64).getBytes(StandardCharsets.US_ASCII),
                    snapshot
                );
            }
        };

        assertThat(properties.localCleanupNodeIdHash(probe))
            .isEqualTo(sha256("a".repeat(64)));
    }

    @Test
    void cleanupNodeIdentityFailsClosedUnlessTheSeedIsRootOwned()
        throws Exception {
        BimLwV2WorkerProperties properties = baseProperties();
        Path identity = properties.getLocalCleanupNodeIdentityFile();
        var insecure = new BimLwV2WorkerProperties.NodeIdentitySnapshot(
            true,
            false,
            "stable-file-key",
            64L,
            501L,
            1L,
            Set.of(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.GROUP_READ,
                PosixFilePermission.OTHERS_READ
            )
        );
        var probe = nodeIdentityProbe(identity, insecure, "a".repeat(64));

        assertThatIllegalStateException()
            .isThrownBy(() -> properties.localCleanupNodeIdHash(probe))
            .withMessage("BIM_LW_LOCAL_CLEANUP_NODE_IDENTITY_INVALID")
            .satisfies(failure -> assertThat(failure.getCause()).isNull());
    }

    @Test
    void cleanupNodeIdentityFailsClosedWhenTheFileChangesDuringRead()
        throws Exception {
        BimLwV2WorkerProperties properties = baseProperties();
        Path identity = properties.getLocalCleanupNodeIdentityFile();
        var before = new BimLwV2WorkerProperties.NodeIdentitySnapshot(
            true,
            false,
            "file-key-before",
            64L,
            0L,
            1L,
            readOnlyPermissions()
        );
        var after = new BimLwV2WorkerProperties.NodeIdentitySnapshot(
            true,
            false,
            "file-key-after",
            64L,
            0L,
            1L,
            readOnlyPermissions()
        );
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var probe = new BimLwV2WorkerProperties.NodeIdentityFileAccess() {
            @Override
            public Path canonicalPath(Path path) {
                return identity;
            }

            @Override
            public void requireTrustedAncestors(Path path) {}

            @Override
            public BimLwV2WorkerProperties.NodeIdentityRead readOnce(
                Path path,
                int maximumBytes
            ) {
                calls.incrementAndGet();
                return new BimLwV2WorkerProperties.NodeIdentityRead(
                    before,
                    "a".repeat(64).getBytes(StandardCharsets.US_ASCII),
                    after
                );
            }
        };

        assertThatIllegalStateException()
            .isThrownBy(() -> properties.localCleanupNodeIdHash(probe))
            .withMessage("BIM_LW_LOCAL_CLEANUP_NODE_IDENTITY_INVALID");
        assertThat(calls).hasValue(1);
    }

    @Test
    void cleanupNodeIdentityRejectsAWritableAncestorBeforePathSwapRead()
        throws Exception {
        BimLwV2WorkerProperties properties = baseProperties();
        Path identity = properties.getLocalCleanupNodeIdentityFile();
        AtomicBoolean readAttempted = new AtomicBoolean();
        var snapshot = secureNodeIdentitySnapshot("original-file-key");
        var probe = new BimLwV2WorkerProperties.NodeIdentityFileAccess() {
            @Override
            public Path canonicalPath(Path path) {
                return identity;
            }

            @Override
            public void requireTrustedAncestors(Path path) {
                throw new IllegalStateException("writable ancestor");
            }

            @Override
            public BimLwV2WorkerProperties.NodeIdentityRead readOnce(
                Path path,
                int maximumBytes
            ) {
                readAttempted.set(true);
                return new BimLwV2WorkerProperties.NodeIdentityRead(
                    snapshot,
                    "f".repeat(64).getBytes(StandardCharsets.US_ASCII),
                    snapshot
                );
            }
        };

        assertThatIllegalStateException()
            .isThrownBy(() -> properties.localCleanupNodeIdHash(probe))
            .withMessage("BIM_LW_LOCAL_CLEANUP_NODE_IDENTITY_INVALID");
        assertThat(readAttempted).isFalse();
    }

    @Test
    void productionNodeIdentityReadUsesOneSecureNoFollowHandle()
        throws Exception {
        String source = Files.readString(Path.of(
            "src/main/java/com/zhuoyu/delivery/app/bimlw/"
                + "BimLwV2WorkerProperties.java"
        ));

        assertThat(source)
            .contains("SecureDirectoryStream<Path>")
            .contains("secureParent.newByteChannel")
            .contains("LinkOption.NOFOLLOW_LINKS")
            .contains("requireRootOwnedNodeIdentityAncestors")
            .doesNotContain("access.inspect(configured)")
            .doesNotContain("access.readAtMost(configured");
    }

    @Test
    void enabledWorkerRequiresAPinnedIfcImage() throws Exception {
        BimLwV2WorkerProperties properties = baseProperties();
        properties.setIfcImage("zhuoyu-ifc-worker:latest");

        assertThatIllegalStateException()
            .isThrownBy(properties::validate)
            .withMessageContaining("ifc-image");
    }

    @Test
    void enabledWorkerRequiresAPinnedFragmentsImage() throws Exception {
        BimLwV2WorkerProperties properties = baseProperties();
        properties.setFragmentsImage("zhuoyu-bim-fragments-worker:latest");

        assertThatIllegalStateException()
            .isThrownBy(properties::validate)
            .withMessageContaining("fragments-image");
    }

    @Test
    void enabledWorkerRequiresAnExactIfcBuildIdentity() throws Exception {
        BimLwV2WorkerProperties properties = baseProperties();
        properties.setIfcWorkerBuildId("git-main");

        assertThatIllegalStateException()
            .isThrownBy(properties::validate)
            .withMessageContaining("ifc-worker-build-id");
    }

    @Test
    void fragmentsBuildIdentityMustEqualItsImageDigest() throws Exception {
        BimLwV2WorkerProperties properties = baseProperties();
        properties.setFragmentsWorkerBuildId(
            "sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        );

        assertThatIllegalStateException()
            .isThrownBy(properties::validate)
            .withMessageContaining("fragments-worker-build-id");
    }

    @Test
    void hostIdentityMustUseNonnegativeBoundedIds() throws Exception {
        BimLwV2WorkerProperties properties = baseProperties();
        properties.setHostUid(-1L);

        assertThatIllegalStateException()
            .isThrownBy(properties::validate)
            .withMessageContaining("host-uid");
    }

    @Test
    void rootHostIdentityIsRejectedForTheRootlessWorker() throws Exception {
        BimLwV2WorkerProperties properties = baseProperties();
        properties.setHostUid(0L);

        assertThatIllegalStateException()
            .isThrownBy(properties::validate)
            .withMessageContaining("host-uid");
    }

    @Test
    void enabledWorkerRejectsARootJavaProcess() throws Exception {
        BimLwV2WorkerProperties properties = baseProperties(
            () -> new BimLwV2WorkerProperties.ProcessIdentity(
                0L,
                unixId(temporaryDirectory, "unix:gid")
            )
        );

        assertThatIllegalStateException()
            .isThrownBy(properties::validate)
            .withMessageContaining("effective uid");
    }

    @Test
    void enabledWorkerRejectsAJavaProcessWithADifferentUid() throws Exception {
        long configuredUid = unixId(temporaryDirectory, "unix:uid");
        long differentUid = configuredUid == 1L ? 2L : 1L;
        BimLwV2WorkerProperties properties = baseProperties(
            () -> new BimLwV2WorkerProperties.ProcessIdentity(
                differentUid,
                unixId(temporaryDirectory, "unix:gid")
            )
        );

        assertThatIllegalStateException()
            .isThrownBy(properties::validate)
            .withMessageContaining("effective uid");
    }

    @Test
    void enabledWorkerRejectsAJavaProcessWithADifferentGid() throws Exception {
        long configuredUid = unixId(temporaryDirectory, "unix:uid");
        long configuredGid = unixId(temporaryDirectory, "unix:gid");
        long differentGid = configuredGid == 1L ? 2L : 1L;
        BimLwV2WorkerProperties properties = baseProperties(
            () -> new BimLwV2WorkerProperties.ProcessIdentity(
                configuredUid,
                differentGid
            )
        );

        assertThatIllegalStateException()
            .isThrownBy(properties::validate)
            .withMessageContaining("effective uid/gid");
    }

    @Test
    void processIdentityFailureDoesNotExposeProbeDetails() throws Exception {
        BimLwV2WorkerProperties properties = baseProperties(
            () -> {
                throw new IllegalStateException("SENSITIVE_IDENTITY_DETAIL");
            }
        );

        assertThatIllegalStateException()
            .isThrownBy(properties::validate)
            .withMessageContaining("effective uid")
            .withMessageNotContaining("SENSITIVE_IDENTITY_DETAIL")
            .satisfies(failure -> assertThat(failure.getCause()).isNull());
    }

    @Test
    void runtimeExecutableMustBeOwnedByTheConfiguredHostUid() throws Exception {
        long runtimeOwner = unixId(temporaryDirectory, "unix:uid");
        long differentUid = runtimeOwner == 1L ? 2L : 1L;
        BimLwV2WorkerProperties properties = baseProperties(
            () -> new BimLwV2WorkerProperties.ProcessIdentity(
                differentUid,
                unixId(temporaryDirectory, "unix:gid")
            )
        );
        properties.setHostUid(differentUid);

        assertThatIllegalStateException()
            .isThrownBy(properties::validate)
            .withMessageContaining("runtime-executable owner");
    }

    @Test
    void runtimeExecutableMustNotBeWritableByGroupOrOthers() throws Exception {
        BimLwV2WorkerProperties properties = baseProperties();
        Files.setPosixFilePermissions(
            properties.getRuntimeExecutable(),
            Set.of(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE,
                PosixFilePermission.GROUP_WRITE,
                PosixFilePermission.GROUP_EXECUTE
            )
        );

        assertThatIllegalStateException()
            .isThrownBy(properties::validate)
            .withMessageContaining("group/other writable");
    }

    @Test
    void runtimeExecutableMustNotBeASymbolicLink() throws Exception {
        BimLwV2WorkerProperties properties = baseProperties();
        Path link = temporaryDirectory.resolve("runtime-link");
        Files.createSymbolicLink(link, properties.getRuntimeExecutable());
        properties.setRuntimeExecutable(link);

        assertThatIllegalStateException()
            .isThrownBy(properties::validate)
            .withMessageContaining("non-symlink");
    }

    @Test
    void runtimeExecutableMustBeARegularFile() throws Exception {
        BimLwV2WorkerProperties properties = baseProperties();
        properties.setRuntimeExecutable(properties.getWorkRoot());

        assertThatIllegalStateException()
            .isThrownBy(properties::validate)
            .withMessageContaining("regular");
    }

    @Test
    void runtimeExecutableRejectsAnExternallyWritableAncestor()
        throws Exception {
        BimLwV2WorkerProperties properties = baseProperties();
        Path untrusted = Files.createDirectory(
            temporaryDirectory.resolve("untrusted-runtime-parent")
        );
        Files.setPosixFilePermissions(
            untrusted,
            Set.of(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE,
                PosixFilePermission.GROUP_WRITE,
                PosixFilePermission.GROUP_EXECUTE
            )
        );
        Path executable = Files.createFile(untrusted.resolve("runtime"));
        assertThat(executable.toFile().setExecutable(true)).isTrue();
        properties.setRuntimeExecutable(executable);

        assertThatIllegalStateException()
            .isThrownBy(properties::validate)
            .withMessageContaining("ancestor is externally writable");
    }

    @Test
    void maxJobsMustStayWithinTheCandidateBound() throws Exception {
        BimLwV2WorkerProperties properties = baseProperties();
        properties.setMaxJobs(0);

        assertThatIllegalStateException()
            .isThrownBy(properties::validate)
            .withMessageContaining("max-jobs");
    }

    @Test
    void leaseDurationMustStayWithinOperationalBounds() throws Exception {
        BimLwV2WorkerProperties properties = baseProperties();
        properties.setLeaseDuration(Duration.ofSeconds(29));

        assertThatIllegalStateException()
            .isThrownBy(properties::validate)
            .withMessageContaining("lease-duration");
    }

    @Test
    void exactSourceGrantLifetimeIsExplicitAndShortLived() throws Exception {
        assertThat(new BimLwV2WorkerProperties().getSourceGrantTtl())
            .isEqualTo(Duration.ofMinutes(30));
        BimLwV2WorkerProperties properties = baseProperties();
        properties.setSourceGrantTtl(Duration.ofSeconds(29));
        assertThatIllegalStateException()
            .isThrownBy(properties::validate)
            .withMessageContaining("source-grant-ttl");

        properties.setSourceGrantTtl(Duration.ofHours(2).plusSeconds(1));
        assertThatIllegalStateException()
            .isThrownBy(properties::validate)
            .withMessageContaining("source-grant-ttl");
    }

    @Test
    void runtimeTimeoutMustStayWithinOperationalBounds() throws Exception {
        BimLwV2WorkerProperties properties = baseProperties();
        properties.setRuntimeTimeout(Duration.ZERO);

        assertThatIllegalStateException()
            .isThrownBy(properties::validate)
            .withMessageContaining("runtime-timeout");
    }

    @Test
    void probeRuntimeTimeoutCannotExceedTheProbeBudget() throws Exception {
        BimLwV2WorkerProperties properties = baseProperties();
        properties.setProbeRuntimeTimeout(Duration.ofMinutes(16));

        assertThatIllegalStateException()
            .isThrownBy(properties::validate)
            .withMessageContaining("probe-runtime-timeout");
    }

    @Test
    void leaseDurationMustUseWholeSeconds() throws Exception {
        BimLwV2WorkerProperties properties = baseProperties();
        properties.setLeaseDuration(Duration.ofMillis(30_500));

        assertThatIllegalStateException()
            .isThrownBy(properties::validate)
            .withMessageContaining("whole seconds");
    }

    @Test
    void pollDelayMustStayWithinOperationalBounds() throws Exception {
        BimLwV2WorkerProperties properties = baseProperties();
        properties.setPollDelay(Duration.ofMillis(99));

        assertThatIllegalStateException()
            .isThrownBy(properties::validate)
            .withMessageContaining("poll-delay");
    }

    @Test
    void enabledWorkerRejectsANonexistentWorkRootWithoutCreatingIt()
        throws Exception {
        BimLwV2WorkerProperties properties = baseProperties();
        Path missing = temporaryDirectory.resolve("missing-work-root");
        properties.setWorkRoot(missing);

        assertThatIllegalStateException()
            .isThrownBy(properties::validate)
            .withMessageContaining("work-root");

        assertThat(Files.exists(missing)).isFalse();
    }

    @Test
    void enabledWorkerRequiresEveryPrivateRuntimeChild() throws Exception {
        BimLwV2WorkerProperties properties = baseProperties();
        Files.delete(properties.getWorkRoot().resolve("probe"));

        assertThatIllegalStateException()
            .isThrownBy(properties::validate)
            .withMessageContaining("work-root");
    }

    @Test
    void workRootRejectsAnExternallyWritableAncestor() throws Exception {
        BimLwV2WorkerProperties properties = baseProperties();
        Path untrusted = Files.createDirectory(
            temporaryDirectory.resolve("untrusted-work-parent")
        );
        Files.setPosixFilePermissions(
            untrusted,
            Set.of(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE,
                PosixFilePermission.GROUP_WRITE,
                PosixFilePermission.GROUP_EXECUTE
            )
        );
        Path workRoot = Files.createDirectory(untrusted.resolve("worker"));
        makePrivate(workRoot);
        for (String child : Set.of("attempts", "probe", "home", "xdg")) {
            makePrivate(Files.createDirectory(workRoot.resolve(child)));
        }
        properties.setWorkRoot(workRoot);

        assertThatIllegalStateException()
            .isThrownBy(properties::validate)
            .withMessageContaining("work-root");
    }

    private BimLwV2WorkerProperties baseProperties() throws Exception {
        return baseProperties(BimLwV2WorkerProperties.systemIdentity());
    }

    private BimLwV2WorkerProperties baseProperties(
        BimLwV2WorkerProperties.EffectiveProcessIdentity processIdentity
    ) throws Exception {
        BimLwV2WorkerProperties properties = new BimLwV2WorkerProperties(
            processIdentity
        );
        properties.setRuntimeExecutable(executable());
        Path nodeIdentity = Files.writeString(
            temporaryDirectory.resolve("cleanup-node-id"),
            "a".repeat(64)
        );
        Files.setPosixFilePermissions(
            nodeIdentity,
            readOnlyPermissions()
        );
        properties.setLocalCleanupNodeIdentityFile(
            nodeIdentity.toRealPath()
        );
        Path workRoot = Files.createDirectory(temporaryDirectory.resolve("work"));
        makePrivate(workRoot);
        for (String child : Set.of("attempts", "probe", "home", "xdg")) {
            makePrivate(Files.createDirectory(workRoot.resolve(child)));
        }
        properties.setWorkRoot(workRoot);
        properties.setIfcImage(IFC_IMAGE);
        properties.setFragmentsImage(FRAGMENTS_IMAGE);
        properties.setIfcWorkerBuildId(IFC_BUILD);
        properties.setFragmentsWorkerBuildId(FRAGMENTS_BUILD);
        properties.setHostUid(unixId(workRoot, "unix:uid"));
        properties.setHostGid(unixId(workRoot, "unix:gid"));
        return properties;
    }

    private Path executable() throws Exception {
        Path executable = Files.createFile(temporaryDirectory.resolve("runtime"));
        assertThat(executable.toFile().setExecutable(true)).isTrue();
        return executable;
    }

    private static long unixId(Path path, String attribute) throws Exception {
        return ((Number) Files.getAttribute(path, attribute)).longValue();
    }

    private static void makePrivate(Path path) throws Exception {
        Files.setPosixFilePermissions(
            path,
            Set.of(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE
            )
        );
    }

    private static String sha256(String value) throws Exception {
        return HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(
                value.getBytes(StandardCharsets.US_ASCII)
            )
        );
    }

    private static Set<PosixFilePermission> readOnlyPermissions() {
        return Set.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.GROUP_READ,
            PosixFilePermission.OTHERS_READ
        );
    }

    private static BimLwV2WorkerProperties.NodeIdentityFileAccess
        nodeIdentityProbe(
            Path identity,
            BimLwV2WorkerProperties.NodeIdentitySnapshot snapshot,
            String content
        ) {
        return new BimLwV2WorkerProperties.NodeIdentityFileAccess() {
            @Override
            public Path canonicalPath(Path path) {
                return identity;
            }

            @Override
            public void requireTrustedAncestors(Path path) {}

            @Override
            public BimLwV2WorkerProperties.NodeIdentityRead readOnce(
                Path path,
                int maximumBytes
            ) {
                return new BimLwV2WorkerProperties.NodeIdentityRead(
                    snapshot,
                    content.getBytes(StandardCharsets.US_ASCII),
                    snapshot
                );
            }
        };
    }

    private static BimLwV2WorkerProperties.NodeIdentitySnapshot
        secureNodeIdentitySnapshot(String fileKey) {
        return new BimLwV2WorkerProperties.NodeIdentitySnapshot(
            true,
            false,
            fileKey,
            64L,
            0L,
            1L,
            readOnlyPermissions()
        );
    }
}
