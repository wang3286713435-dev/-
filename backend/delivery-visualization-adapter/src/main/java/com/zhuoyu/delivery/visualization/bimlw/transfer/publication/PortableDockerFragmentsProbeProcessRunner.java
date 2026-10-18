package com.zhuoyu.delivery.visualization.bimlw.transfer.publication;

import com.zhuoyu.delivery.visualization.bimlw.runtime.BimFragmentsProbeRuntimeException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/** Runs a fixed Docker argv without a shell and discards bounded process logs. */
final class PortableDockerFragmentsProbeProcessRunner
    implements PortableDockerFragmentsProbeCommandExecutor {

    private static final long POLL_MILLIS = 50L;
    private static final long CLEANUP_TIMEOUT_MILLIS = 5_000L;
    private final ProcessFactory processFactory;

    PortableDockerFragmentsProbeProcessRunner() {
        this(new JvmProcessFactory());
    }

    PortableDockerFragmentsProbeProcessRunner(ProcessFactory processFactory) {
        this.processFactory = Objects.requireNonNull(
            processFactory,
            "processFactory"
        );
    }

    @Override
    public void execute(PortableDockerFragmentsProbeCommand command) {
        PortableDockerFragmentsProbeCommand safe = Objects.requireNonNull(
            command,
            "command"
        );
        ManagedProcess process = null;
        ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        CompletableFuture<Void> stdout = null;
        CompletableFuture<Void> stderr = null;
        AtomicLong combinedBytes = new AtomicLong();
        AtomicBoolean overflow = new AtomicBoolean();
        RuntimeException primary = null;
        boolean succeeded = false;
        try {
            safe.ownershipProbe().assertOwned();
            process = processFactory.start(safe.arguments());
            process.closeStdin();
            ManagedProcess started = process;
            stdout = CompletableFuture.runAsync(
                () -> drain(
                    started.stdout(),
                    combinedBytes,
                    safe.maximumCombinedLogBytes(),
                    overflow
                ),
                executor
            );
            stderr = CompletableFuture.runAsync(
                () -> drain(
                    started.stderr(),
                    combinedBytes,
                    safe.maximumCombinedLogBytes(),
                    overflow
                ),
                executor
            );
            long deadline = System.nanoTime() + safe.timeout().toNanos();
            while (!process.waitFor(POLL_MILLIS, TimeUnit.MILLISECONDS)) {
                if (overflow.get()) {
                    throw failure("BIM_LW_FRAGMENTS_PROBE_LOG_LIMIT");
                }
                if (System.nanoTime() >= deadline) {
                    throw failure("BIM_LW_FRAGMENTS_PROBE_TIMEOUT");
                }
                safe.ownershipProbe().assertOwned();
            }
            safe.ownershipProbe().assertOwned();
            awaitDrain(stdout, deadline);
            awaitDrain(stderr, deadline);
            if (overflow.get()) {
                throw failure("BIM_LW_FRAGMENTS_PROBE_LOG_LIMIT");
            }
            if (process.exitValue() != 0) {
                throw failure("BIM_LW_FRAGMENTS_PROBE_PROCESS_FAILED");
            }
            succeeded = true;
        } catch (BimFragmentsProbeRuntimeException known) {
            primary = known;
        } catch (RuntimeException ownershipOrProcessFailure) {
            primary = ownershipOrProcessFailure;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            primary = failure("BIM_LW_FRAGMENTS_PROBE_INTERRUPTED");
        } catch (Exception ignored) {
            primary = failure("BIM_LW_FRAGMENTS_PROBE_PROCESS_FAILED");
        } finally {
            if (!succeeded) {
                stop(process);
                cleanupContainer(safe.cleanupArguments());
            }
            cancel(stdout);
            cancel(stderr);
            executor.shutdownNow();
        }
        if (primary != null) throw primary;
    }

    private void cleanupContainer(List<String> cleanupArguments) {
        ManagedProcess cleanup = null;
        try {
            cleanup = processFactory.start(cleanupArguments);
            cleanup.closeStdin();
            ManagedProcess started = cleanup;
            CompletableFuture<Void> stdout = CompletableFuture.runAsync(() ->
                discard(started.stdout())
            );
            CompletableFuture<Void> stderr = CompletableFuture.runAsync(() ->
                discard(started.stderr())
            );
            if (!cleanup.waitFor(
                CLEANUP_TIMEOUT_MILLIS,
                TimeUnit.MILLISECONDS
            )) {
                stop(cleanup);
            }
            stdout.cancel(true);
            stderr.cancel(true);
        } catch (Exception ignored) {
            stop(cleanup);
        }
    }

    private static void awaitDrain(
        CompletableFuture<Void> task,
        long deadline
    ) {
        if (task == null) throw failure("BIM_LW_FRAGMENTS_PROBE_PROCESS_FAILED");
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0L) {
            throw failure("BIM_LW_FRAGMENTS_PROBE_TIMEOUT");
        }
        try {
            task.get(remaining, TimeUnit.NANOSECONDS);
        } catch (java.util.concurrent.TimeoutException timeout) {
            throw failure("BIM_LW_FRAGMENTS_PROBE_TIMEOUT");
        } catch (java.util.concurrent.ExecutionException failed) {
            throw failure("BIM_LW_FRAGMENTS_PROBE_PROCESS_FAILED");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw failure("BIM_LW_FRAGMENTS_PROBE_INTERRUPTED");
        }
    }

    private static void drain(
        InputStream input,
        AtomicLong combinedBytes,
        long maximumBytes,
        AtomicBoolean overflow
    ) {
        try (InputStream stream = input) {
            byte[] buffer = new byte[8 * 1024];
            int read;
            while ((read = stream.read(buffer)) != -1) {
                if (read == 0) continue;
                long total = combinedBytes.addAndGet(read);
                if (total > maximumBytes) overflow.set(true);
            }
        } catch (IOException ignored) {
            if (!overflow.get()) {
                throw failure("BIM_LW_FRAGMENTS_PROBE_PROCESS_FAILED");
            }
        }
    }

    private static void discard(InputStream input) {
        try (InputStream stream = input) {
            stream.transferTo(OutputStream.nullOutputStream());
        } catch (IOException ignored) {
            // Cleanup is best effort and never replaces the primary failure.
        }
    }

    private static void cancel(CompletableFuture<Void> task) {
        if (task != null) task.cancel(true);
    }

    private static void stop(ManagedProcess process) {
        if (process == null) return;
        try {
            if (process.isAlive()) process.destroy();
            if (process.isAlive()
                && !process.waitFor(250L, TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
            }
        } catch (Exception ignored) {
            try {
                process.destroyForcibly();
            } catch (Exception ignoredAgain) {
                // Primary failure remains authoritative.
            }
        }
    }

    private static BimFragmentsProbeRuntimeException failure(String code) {
        return new BimFragmentsProbeRuntimeException(code);
    }

    interface ProcessFactory {
        ManagedProcess start(List<String> arguments) throws Exception;
    }

    interface ManagedProcess {
        InputStream stdout();

        InputStream stderr();

        void closeStdin() throws IOException;

        boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException;

        int exitValue();

        boolean isAlive();

        void destroy();

        void destroyForcibly();
    }

    private static final class JvmProcessFactory implements ProcessFactory {
        @Override
        public ManagedProcess start(List<String> arguments) throws IOException {
            ProcessBuilder builder = new ProcessBuilder(List.copyOf(arguments));
            builder.redirectInput(ProcessBuilder.Redirect.PIPE);
            return new JvmManagedProcess(builder.start());
        }
    }

    private static final class JvmManagedProcess implements ManagedProcess {
        private final Process process;

        private JvmManagedProcess(Process process) {
            this.process = process;
        }

        @Override
        public InputStream stdout() {
            return process.getInputStream();
        }

        @Override
        public InputStream stderr() {
            return process.getErrorStream();
        }

        @Override
        public void closeStdin() throws IOException {
            process.getOutputStream().close();
        }

        @Override
        public boolean waitFor(long timeout, TimeUnit unit)
            throws InterruptedException {
            return process.waitFor(timeout, unit);
        }

        @Override
        public int exitValue() {
            return process.exitValue();
        }

        @Override
        public boolean isAlive() {
            return process.isAlive();
        }

        @Override
        public void destroy() {
            process.destroy();
        }

        @Override
        public void destroyForcibly() {
            process.destroyForcibly();
        }
    }
}
