package com.zhuoyu.delivery.visualization.bimlw.transfer.publication;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptOwnershipProbe;
import com.zhuoyu.delivery.visualization.bimlw.runtime.BimFragmentsProbeRuntimeException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PortableDockerFragmentsProbeProcessRunnerTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void killsAndRemovesTheContainerWhenCombinedLogsExceedTheLimit() {
        AtomicInteger starts = new AtomicInteger();
        FakeProcess probe = new FakeProcess(
            new byte[PortableDockerBimWorkerPublicationFragmentsProbeFactory
                .MAX_COMBINED_LOG_BYTES > Integer.MAX_VALUE
                    ? 1
                    : (int) PortableDockerBimWorkerPublicationFragmentsProbeFactory
                        .MAX_COMBINED_LOG_BYTES + 1],
            new byte[0],
            false,
            0
        );
        FakeProcess cleanup = new FakeProcess(
            new byte[0],
            new byte[0],
            true,
            0
        );
        PortableDockerFragmentsProbeProcessRunner.ProcessFactory factory =
            arguments -> starts.getAndIncrement() == 0 ? probe : cleanup;
        PortableDockerFragmentsProbeProcessRunner runner =
            new PortableDockerFragmentsProbeProcessRunner(factory);

        assertThatThrownBy(() -> runner.execute(command()))
            .isInstanceOf(BimFragmentsProbeRuntimeException.class)
            .hasMessage("BIM_LW_FRAGMENTS_PROBE_LOG_LIMIT");

        assertThat(starts).hasValue(2);
        assertThat(probe.destroyed).isTrue();
    }

    @Test
    void enforcesTheWallClockAndRemovesTheTimedOutContainer() {
        AtomicInteger starts = new AtomicInteger();
        FakeProcess probe = new FakeProcess(
            new byte[0],
            new byte[0],
            false,
            0
        );
        FakeProcess cleanup = new FakeProcess(
            new byte[0],
            new byte[0],
            true,
            0
        );
        PortableDockerFragmentsProbeProcessRunner runner =
            new PortableDockerFragmentsProbeProcessRunner(arguments ->
                starts.getAndIncrement() == 0 ? probe : cleanup
            );

        assertThatThrownBy(() -> runner.execute(command(
            Duration.ofMillis(20)
        )))
            .isInstanceOf(BimFragmentsProbeRuntimeException.class)
            .hasMessage("BIM_LW_FRAGMENTS_PROBE_TIMEOUT");

        assertThat(starts).hasValue(2);
        assertThat(probe.destroyed).isTrue();
    }

    @Test
    void removesTheContainerAfterANonZeroProbeExit() {
        AtomicInteger starts = new AtomicInteger();
        FakeProcess probe = new FakeProcess(
            new byte[0],
            new byte[0],
            true,
            23
        );
        FakeProcess cleanup = new FakeProcess(
            new byte[0],
            new byte[0],
            true,
            0
        );
        PortableDockerFragmentsProbeProcessRunner runner =
            new PortableDockerFragmentsProbeProcessRunner(arguments ->
                starts.getAndIncrement() == 0 ? probe : cleanup
            );

        assertThatThrownBy(() -> runner.execute(command()))
            .isInstanceOf(BimFragmentsProbeRuntimeException.class)
            .hasMessage("BIM_LW_FRAGMENTS_PROBE_PROCESS_FAILED");

        assertThat(starts).hasValue(2);
    }

    @Test
    void rechecksOwnershipWhileDockerIsRunningAndRemovesItAfterRevocation() {
        AtomicInteger starts = new AtomicInteger();
        AtomicInteger ownershipChecks = new AtomicInteger();
        AtomicBoolean revoked = new AtomicBoolean();
        FakeProcess probe = new FakeProcess(
            new byte[0],
            new byte[0],
            false,
            0
        );
        FakeProcess cleanup = new FakeProcess(
            new byte[0],
            new byte[0],
            true,
            0
        );
        PortableDockerFragmentsProbeProcessRunner runner =
            new PortableDockerFragmentsProbeProcessRunner(arguments ->
                starts.getAndIncrement() == 0 ? probe : cleanup
            );

        assertThatThrownBy(() -> runner.execute(command(
            Duration.ofSeconds(1),
            () -> {
                if (ownershipChecks.incrementAndGet() >= 2) {
                    revoked.set(true);
                    throw new IllegalStateException("attempt ownership lost");
                }
            }
        )))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("attempt ownership lost");

        assertThat(revoked).isTrue();
        assertThat(starts).hasValue(2);
        assertThat(probe.destroyed).isTrue();
    }

    private PortableDockerFragmentsProbeCommand command() {
        return command(Duration.ofSeconds(1));
    }

    private PortableDockerFragmentsProbeCommand command(Duration timeout) {
        return command(timeout, () -> { });
    }

    private PortableDockerFragmentsProbeCommand command(
        Duration timeout,
        BimLwV2AttemptOwnershipProbe ownershipProbe
    ) {
        Path outputRoot = temporaryDirectory.resolve("output");
        return new PortableDockerFragmentsProbeCommand(
            List.of("/usr/bin/docker", "run"),
            List.of("/usr/bin/docker", "rm", "--force", "probe"),
            outputRoot,
            outputRoot.resolve("probe-result/result.json"),
            "zy-bim-frag-" + "a".repeat(24) + "-" + "b".repeat(12),
            "c".repeat(64),
            "d".repeat(64),
            3L,
            "sha256:" + "e".repeat(64),
            timeout,
            PortableDockerBimWorkerPublicationFragmentsProbeFactory
                .MAX_COMBINED_LOG_BYTES,
            ownershipProbe
        );
    }

    private static final class FakeProcess
        implements PortableDockerFragmentsProbeProcessRunner.ManagedProcess {

        private final InputStream stdout;
        private final InputStream stderr;
        private final boolean completes;
        private final int exitCode;
        private boolean alive = true;
        private boolean destroyed;

        private FakeProcess(
            byte[] stdout,
            byte[] stderr,
            boolean completes,
            int exitCode
        ) {
            this.stdout = new ByteArrayInputStream(stdout);
            this.stderr = new ByteArrayInputStream(stderr);
            this.completes = completes;
            this.exitCode = exitCode;
        }

        @Override
        public InputStream stdout() {
            return stdout;
        }

        @Override
        public InputStream stderr() {
            return stderr;
        }

        @Override
        public void closeStdin() throws IOException {
        }

        @Override
        public boolean waitFor(long timeout, TimeUnit unit) {
            if (completes) alive = false;
            return completes;
        }

        @Override
        public int exitValue() {
            return exitCode;
        }

        @Override
        public boolean isAlive() {
            return alive;
        }

        @Override
        public void destroy() {
            destroyed = true;
            alive = false;
        }

        @Override
        public void destroyForcibly() {
            destroyed = true;
            alive = false;
        }
    }
}
