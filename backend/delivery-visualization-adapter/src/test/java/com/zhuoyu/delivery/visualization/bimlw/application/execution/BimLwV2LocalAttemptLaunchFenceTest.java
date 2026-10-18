package com.zhuoyu.delivery.visualization.bimlw.application.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BimLwV2LocalAttemptLaunchFenceTest {

    private static final String MARKER = "sha256:" + "a".repeat(64);
    private static final Set<PosixFilePermission> PRIVATE_DIRECTORY = Set.of(
        PosixFilePermission.OWNER_READ,
        PosixFilePermission.OWNER_WRITE,
        PosixFilePermission.OWNER_EXECUTE
    );
    private static final Set<PosixFilePermission> PRIVATE_FILE = Set.of(
        PosixFilePermission.OWNER_READ,
        PosixFilePermission.OWNER_WRITE
    );

    @TempDir
    Path temporaryDirectory;

    @Test
    void persistsTheStableFenceOutsideTheAttemptRoot() throws Exception {
        Fixture fixture = new Fixture(Duration.ofSeconds(1));

        fixture.fence.initialize(fixture.attemptRoot, MARKER);

        Path fencePath = fixture.fence.fencePathFor(
            fixture.attemptRoot,
            MARKER
        );
        assertThat(fencePath.getParent()).isEqualTo(
            fixture.attemptRoot.getParent().resolve(
                BimLwV2LocalAttemptLaunchFence.FENCE_DIRECTORY_NAME
            )
        );
        assertThat(fencePath).isRegularFile();
        assertThat(Files.getPosixFilePermissions(fencePath)).isEqualTo(
            PRIVATE_FILE
        );
        assertThat(Files.getPosixFilePermissions(fencePath.getParent()))
            .isEqualTo(PRIVATE_DIRECTORY);

        Files.delete(fixture.attemptRoot);
        assertThat(fencePath).exists();

        try (BimLwV2LocalAttemptLaunchFence.Lease lease =
                 fixture.fence.acquireForRecovery(
                     fixture.attemptRoot,
                     MARKER
                 )) {
            assertThat(lease.state()).isEqualTo(
                BimLwV2LocalAttemptLaunchFence.State.PRELAUNCH
            );
            assertThat(lease.rootPresent()).isFalse();
            lease.markQuiescent();
        }

        try (BimLwV2LocalAttemptLaunchFence.Lease lease =
                 fixture.fence.acquireForRecovery(
                     fixture.attemptRoot,
                     MARKER
                 )) {
            assertThat(lease.state()).isEqualTo(
                BimLwV2LocalAttemptLaunchFence.State.QUIESCENT
            );
        }
    }

    @Test
    void persistsOnlyLegalLaunchStateTransitions() throws Exception {
        Fixture fixture = new Fixture(Duration.ofSeconds(1));
        fixture.fence.initialize(fixture.attemptRoot, MARKER);

        try (BimLwV2LocalAttemptLaunchFence.Lease lease =
                 fixture.fence.acquireForLaunch(
                     fixture.attemptRoot,
                     MARKER
                 )) {
            assertThat(lease.state()).isEqualTo(
                BimLwV2LocalAttemptLaunchFence.State.PRELAUNCH
            );
            lease.revalidateRoot();
            lease.markLaunching();
            assertThat(lease.state()).isEqualTo(
                BimLwV2LocalAttemptLaunchFence.State.LAUNCHING
            );
            lease.markVisible();
            assertThat(lease.state()).isEqualTo(
                BimLwV2LocalAttemptLaunchFence.State.VISIBLE
            );
            lease.markQuiescent();
        }

        try (BimLwV2LocalAttemptLaunchFence.Lease lease =
                 fixture.fence.acquireForLaunch(
                     fixture.attemptRoot,
                     MARKER
                 )) {
            assertThat(lease.state()).isEqualTo(
                BimLwV2LocalAttemptLaunchFence.State.QUIESCENT
            );
            assertThatThrownBy(lease::markVisible)
                .isInstanceOf(java.io.IOException.class)
                .hasMessageContaining("STATE_TRANSITION_INVALID");
        }
    }

    @Test
    void serializesContendersInThisJvmAndTimesOutBoundedly()
        throws Exception {
        Fixture fixture = new Fixture(Duration.ofMillis(80));
        fixture.fence.initialize(fixture.attemptRoot, MARKER);
        CountDownLatch started = new CountDownLatch(1);

        try (BimLwV2LocalAttemptLaunchFence.Lease ignored =
                 fixture.fence.acquireForLaunch(
                     fixture.attemptRoot,
                     MARKER
                 )) {
            CompletableFuture<Throwable> contender =
                CompletableFuture.supplyAsync(() -> {
                    started.countDown();
                    try (BimLwV2LocalAttemptLaunchFence.Lease unused =
                             fixture.fence.acquireForRecovery(
                                 fixture.attemptRoot,
                                 MARKER
                             )) {
                        return null;
                    } catch (Throwable failure) {
                        return failure;
                    }
                });

            assertThat(started.await(1, TimeUnit.SECONDS)).isTrue();
            Throwable failure = contender.get(2, TimeUnit.SECONDS);
            assertThat(failure)
                .isInstanceOf(java.io.IOException.class)
                .hasMessageContaining("ACQUIRE_TIMEOUT");
        }
    }

    @Test
    void timesOutBoundedlyWhileAChildJvmHoldsTheStableFileLock()
        throws Exception {
        Fixture fixture = new Fixture(Duration.ofMillis(120));
        fixture.fence.initialize(fixture.attemptRoot, MARKER);
        Path fencePath = fixture.fence.fencePathFor(
            fixture.attemptRoot,
            MARKER
        );
        Path readyPath = temporaryDirectory.resolve("child-lock-ready");
        Path childLog = temporaryDirectory.resolve("child-lock.log");
        Process child = new ProcessBuilder(
            Path.of(
                System.getProperty("java.home"),
                "bin",
                "java"
            ).toString(),
            "-cp",
            childJvmClassPath(),
            ChildJvmFileLockHolder.class.getName(),
            fencePath.toString(),
            readyPath.toString()
        )
            .redirectErrorStream(true)
            .redirectOutput(childLog.toFile())
            .start();

        try {
            awaitChildLock(child, readyPath, childLog);

            long startedAt = System.nanoTime();
            assertThatThrownBy(() -> {
                try (BimLwV2LocalAttemptLaunchFence.Lease ignored =
                         fixture.fence.acquireForRecovery(
                             fixture.attemptRoot,
                             MARKER
                         )) {
                    // A live child JVM owns the operating-system file lock.
                }
            }).isInstanceOf(IOException.class)
                .hasMessageContaining("ACQUIRE_TIMEOUT");
            Duration elapsed = Duration.ofNanos(
                System.nanoTime() - startedAt
            );

            assertThat(child.isAlive()).isTrue();
            assertThat(elapsed).isLessThan(Duration.ofSeconds(2));
        } finally {
            if (child.isAlive()) {
                try {
                    child.getOutputStream().write('\n');
                    child.getOutputStream().flush();
                } catch (IOException ignored) {
                    // The child may exit between isAlive() and the write.
                }
            }
            if (!child.waitFor(2L, TimeUnit.SECONDS)) {
                child.destroyForcibly();
                assertThat(child.waitFor(2L, TimeUnit.SECONDS)).isTrue();
            }
        }
    }

    @Test
    void rejectsATruncatedStableFenceFailClosed() throws Exception {
        Fixture fixture = new Fixture(Duration.ofSeconds(1));
        fixture.fence.initialize(fixture.attemptRoot, MARKER);
        Path fencePath = fixture.fence.fencePathFor(
            fixture.attemptRoot,
            MARKER
        );
        Files.writeString(
            fencePath,
            "bim-lw-launch-fence-v1\ncleanup-marker-hash=sha256:"
        );

        assertThatThrownBy(() -> fixture.fence.acquireForRecovery(
            fixture.attemptRoot,
            MARKER
        )).isInstanceOf(IOException.class)
            .hasMessageContaining("CONTENT_INVALID");
    }

    @Test
    void rejectsAReplacedAttemptRootUnderTheSameName() throws Exception {
        Fixture fixture = new Fixture(Duration.ofSeconds(1));
        fixture.fence.initialize(fixture.attemptRoot, MARKER);
        Files.delete(fixture.attemptRoot);
        fixture.attemptRoot = fixture.privateDirectory("attempt-701");

        assertThatThrownBy(() -> fixture.fence.acquireForLaunch(
            fixture.attemptRoot,
            MARKER
        )).isInstanceOf(java.io.IOException.class)
            .hasMessageContaining("ROOT_IDENTITY_MISMATCH");
    }

    @Test
    void rejectsAHardLinkedStableFence()
        throws Exception {
        Fixture fixture = new Fixture(Duration.ofSeconds(1));
        fixture.fence.initialize(fixture.attemptRoot, MARKER);
        Path fencePath = fixture.fence.fencePathFor(
            fixture.attemptRoot,
            MARKER
        );
        Files.createLink(
            fencePath.resolveSibling("copy.lock"),
            fencePath
        );

        assertThatThrownBy(() -> fixture.fence.acquireForRecovery(
            fixture.attemptRoot,
            MARKER
        )).isInstanceOf(java.io.IOException.class)
            .hasMessageContaining("FILE_INVALID");
    }

    @Test
    void rejectsAStableFenceWithBroaderPermissions() throws Exception {
        Fixture fixture = new Fixture(Duration.ofSeconds(1));
        fixture.fence.initialize(fixture.attemptRoot, MARKER);
        Path fencePath = fixture.fence.fencePathFor(
            fixture.attemptRoot,
            MARKER
        );
        Files.setPosixFilePermissions(
            fencePath,
            Set.of(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.GROUP_READ
            )
        );

        assertThatThrownBy(() -> fixture.fence.acquireForRecovery(
            fixture.attemptRoot,
            MARKER
        )).isInstanceOf(java.io.IOException.class)
            .hasMessageContaining("FILE_INVALID");
    }

    @Test
    void rejectsAStableFenceReplacedByASymbolicLink() throws Exception {
        Fixture fixture = new Fixture(Duration.ofSeconds(1));
        fixture.fence.initialize(fixture.attemptRoot, MARKER);
        Path fencePath = fixture.fence.fencePathFor(
            fixture.attemptRoot,
            MARKER
        );
        Path replacement = fencePath.resolveSibling("replacement.lock");
        Files.writeString(replacement, "replacement");
        Files.setPosixFilePermissions(replacement, PRIVATE_FILE);
        Files.delete(fencePath);
        Files.createSymbolicLink(fencePath, replacement.getFileName());

        assertThatThrownBy(() -> fixture.fence.acquireForRecovery(
            fixture.attemptRoot,
            MARKER
        )).isInstanceOf(java.io.IOException.class)
            .hasMessageContaining("FILE_INVALID");
    }

    @Test
    void rejectsAConfiguredOwnerThatDoesNotOwnTheAttemptRoot()
        throws Exception {
        Fixture fixture = new Fixture(Duration.ofSeconds(1));
        BimLwV2LocalAttemptLaunchFence foreignOwner =
            new BimLwV2LocalAttemptLaunchFence(
                fixture.uid + 1L,
                Duration.ofSeconds(1)
            );

        assertThatThrownBy(() -> foreignOwner.initialize(
            fixture.attemptRoot,
            MARKER
        )).isInstanceOf(java.io.IOException.class)
            .hasMessageContaining("ROOT_INVALID");
    }

    @Test
    void retainsLaunchingEvidenceAfterTheLeaseCloses() throws Exception {
        Fixture fixture = new Fixture(Duration.ofSeconds(1));
        fixture.fence.initialize(fixture.attemptRoot, MARKER);
        try (BimLwV2LocalAttemptLaunchFence.Lease lease =
                 fixture.fence.acquireForLaunch(
                     fixture.attemptRoot,
                     MARKER
                 )) {
            lease.markLaunching();
        }

        try (BimLwV2LocalAttemptLaunchFence.Lease lease =
                 fixture.fence.acquireForRecovery(
                     fixture.attemptRoot,
                     MARKER
                 )) {
            assertThat(lease.state()).isEqualTo(
                BimLwV2LocalAttemptLaunchFence.State.LAUNCHING
            );
        }
    }

    @Test
    void deletingStateIsIrreversibleAndNeverLaunchableAgain()
        throws Exception {
        Fixture fixture = new Fixture(Duration.ofSeconds(1));
        fixture.fence.initialize(fixture.attemptRoot, MARKER);

        try (BimLwV2LocalAttemptLaunchFence.Lease lease =
                 fixture.fence.acquireForRecovery(
                     fixture.attemptRoot,
                     MARKER
                 )) {
            lease.markDeleting();
            assertThat(lease.state()).isEqualTo(
                BimLwV2LocalAttemptLaunchFence.State.DELETING
            );
            assertThatThrownBy(lease::markQuiescent)
                .isInstanceOf(IOException.class)
                .hasMessageContaining("STATE_TRANSITION_INVALID");
        }

        assertThatThrownBy(() -> fixture.fence.acquireForLaunch(
            fixture.attemptRoot,
            MARKER
        )).isInstanceOf(IOException.class)
            .hasMessageContaining("LAUNCH_STATE_INVALID");

        try (BimLwV2LocalAttemptLaunchFence.Lease lease =
                 fixture.fence.acquireForRecovery(
                     fixture.attemptRoot,
                     MARKER
                 )) {
            assertThat(lease.state()).isEqualTo(
                BimLwV2LocalAttemptLaunchFence.State.DELETING
            );
        }
    }

    private static void awaitChildLock(
        Process child,
        Path readyPath,
        Path childLog
    ) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (System.nanoTime() < deadline) {
            if (Files.isRegularFile(readyPath)) return;
            if (!child.isAlive()) {
                throw new AssertionError(
                    "child JVM exited before taking the file lock: "
                        + Files.readString(childLog)
                );
            }
            TimeUnit.MILLISECONDS.sleep(10L);
        }
        throw new AssertionError(
            "child JVM did not take the file lock before the deadline"
        );
    }

    private static String childJvmClassPath() {
        return System.getProperty(
            "surefire.test.class.path",
            System.getProperty("java.class.path")
        );
    }

    public static final class ChildJvmFileLockHolder {

        private ChildJvmFileLockHolder() {}

        public static void main(String[] arguments) throws Exception {
            if (arguments.length != 2) {
                throw new IllegalArgumentException(
                    "expected fence path and ready path"
                );
            }
            Path fencePath = Path.of(arguments[0]);
            Path readyPath = Path.of(arguments[1]);
            try (FileChannel channel = FileChannel.open(
                fencePath,
                StandardOpenOption.READ,
                StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS
            ); FileLock ignored = channel.lock()) {
                Files.writeString(
                    readyPath,
                    "LOCKED",
                    StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE
                );
                System.in.read();
            }
        }
    }

    private final class Fixture {
        private final long uid;
        private final BimLwV2LocalAttemptLaunchFence fence;
        private Path attemptRoot;

        private Fixture(Duration timeout) throws Exception {
            uid = ((Number) Files.getAttribute(
                temporaryDirectory,
                "unix:uid",
                LinkOption.NOFOLLOW_LINKS
            )).longValue();
            Files.setPosixFilePermissions(
                temporaryDirectory,
                PRIVATE_DIRECTORY
            );
            attemptRoot = privateDirectory("attempt-701");
            fence = new BimLwV2LocalAttemptLaunchFence(uid, timeout);
        }

        private Path privateDirectory(String name) throws Exception {
            Path result = Files.createDirectory(
                temporaryDirectory.resolve(name)
            );
            Files.setPosixFilePermissions(result, PRIVATE_DIRECTORY);
            return result.toRealPath(LinkOption.NOFOLLOW_LINKS);
        }
    }
}
