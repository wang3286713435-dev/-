package com.zhuoyu.delivery.visualization.bimlw.runtime;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ContainerExecutionScope;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2IfcWorkerRuntimeException;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2IfcWorkerRuntimePort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2SourceMaterializationPort.LocalSourceIdentity;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2DesiredTarget;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Single-JVM offline test; no host runner, DB, network, files, or SDK invoked. */
public final class MacPinnedIfcRuntimeAdapterTest {
    private static final Instant NOW = Instant.parse("2026-01-01T00:03:00Z");
    private static final String SUM = "a".repeat(64);
    private static final String RUNNER = "b".repeat(64);
    private static final long BACKEND_PID = 123L;
    private static final BimLwV2IfcWorkerRuntimePort.ModelIdentity SOURCE = source(4L);
    private static final BimLwV2DesiredTarget TARGET =
        new BimLwV2DesiredTarget("build", "converter", "c".repeat(64), "provider");

    @org.junit.jupiter.api.Test
    void rejectsLostIdentityOrHostSlot() throws Exception {
        main(new String[0]);
    }

    public static void main(String[] args) throws Exception {
        var f = new Fixture();
        var expected = f.command(SOURCE, TARGET, f.scope, SUM);
        var result = f.adapter.execute(expected);
        require(f.ran.get() == 1, "exact eligible attempt launches once");
        result.fragmentsProbe().inspect(null);
        require(f.probed.get() == 1, "the probe stays behind the live fence");

        for (var altered : new BimLwV2IfcWorkerRuntimePort.Command[] {
            f.command(source(5L), TARGET, f.scope, SUM),
            f.command(SOURCE, new BimLwV2DesiredTarget("other", "converter", TARGET.configDigest(), "provider"), f.scope, SUM),
            f.command(SOURCE, TARGET, BimLwV2ContainerExecutionScope.forPersistentAttempt(8, 2, "different", "worker", SOURCE), SUM),
            f.command(SOURCE, TARGET, f.scope, "d".repeat(64))
        }) {
            rejects("BIM_LW_MAC_RUNTIME_PIN_MISMATCH", () -> f.adapter.execute(altered));
        }
        require(f.ran.get() == 1, "mismatched pins never invoke native runtime");

        for (var invalid : new MacPinnedIfcRuntimeAdapter.HostEvidence[] {
            null,
            f.evidence(NOW.minusSeconds(119), NOW, BACKEND_PID, RUNNER),
            f.evidence(NOW.minusSeconds(126), NOW.minusSeconds(6), BACKEND_PID, RUNNER),
            f.evidence(NOW.minusSeconds(121), NOW.plusSeconds(1), BACKEND_PID, RUNNER),
            f.evidence(NOW.minusSeconds(120), NOW, BACKEND_PID + 1, RUNNER),
            f.evidence(NOW.minusSeconds(120), NOW, BACKEND_PID, "e".repeat(64))
        }) {
            f.receipt = invalid;
            rejects("BIM_LW_MAC_HOST_NOT_ELIGIBLE", () -> f.adapter.execute(expected));
        }
        require(f.ran.get() == 1, "unknown or ineligible host cannot execute");

        f.receipt = f.evidence(NOW.minusSeconds(120), NOW, BACKEND_PID, RUNNER);
        f.slotHeld.set(false);
        rejects("BIM_LW_MAC_OWNERSHIP_LOST", () -> f.adapter.execute(expected));
        rejects("BIM_LW_MAC_OWNERSHIP_LOST", () -> result.fragmentsProbe().inspect(null));
        require(f.probed.get() == 1, "probe did not run without slot");
        f.slotHeld.set(true);
        f.attemptHeld.set(false);
        rejects("BIM_LW_MAC_OWNERSHIP_LOST", () -> f.adapter.execute(expected));
        f.attemptHeld.set(true);
        f.loseSlotDuringRun = true;
        rejects("BIM_LW_MAC_OWNERSHIP_LOST", () -> f.adapter.execute(expected));
        require(f.ran.get() == 2, "no candidate returned after mid-execution slot loss");
        System.out.println("PASS: eligible; pin drift (4); invalid host proof (6); slot/attempt/probe/post-run fences (4)");
    }

    private static final class Fixture implements MacPinnedIfcRuntimeAdapter.HostAuthority {
        private final BimLwV2ContainerExecutionScope scope =
            BimLwV2ContainerExecutionScope.forPersistentAttempt(7, 2, "fence", "worker", SOURCE);
        private final AtomicBoolean slotHeld = new AtomicBoolean(true);
        private final AtomicBoolean attemptHeld = new AtomicBoolean(true);
        private final AtomicInteger ran = new AtomicInteger();
        private final AtomicInteger probed = new AtomicInteger();
        private boolean loseSlotDuringRun;
        private MacPinnedIfcRuntimeAdapter.HostEvidence receipt =
            evidence(NOW.minusSeconds(120), NOW, BACKEND_PID, RUNNER);
        private final MacPinnedIfcRuntimeAdapter adapter = new MacPinnedIfcRuntimeAdapter(
            SOURCE, TARGET, scope, RUNNER, BACKEND_PID, Clock.fixed(NOW, ZoneOffset.UTC), this,
            command -> {
                ran.incrementAndGet();
                if (loseSlotDuringRun) slotHeld.set(false);
                return new BimLwV2IfcWorkerRuntimePort.CandidateResult(Path.of("package"), snapshot -> {
                    probed.incrementAndGet();
                    return null;
                });
            });

        @Override
        public MacPinnedIfcRuntimeAdapter.HostEvidence latestFor(BimLwV2ContainerExecutionScope expected) {
            require(scope.equals(expected), "host received exact scope");
            return receipt;
        }

        @Override
        public void assertSlotHeld(BimLwV2ContainerExecutionScope expected) {
            require(scope.equals(expected) && slotHeld.get(), "slot lost");
        }

        private MacPinnedIfcRuntimeAdapter.HostEvidence evidence(Instant since, Instant observed, long pid, String runner) {
            return new MacPinnedIfcRuntimeAdapter.HostEvidence(since, observed, pid, runner);
        }

        private BimLwV2IfcWorkerRuntimePort.Command command(
            BimLwV2IfcWorkerRuntimePort.ModelIdentity model, BimLwV2DesiredTarget target,
            BimLwV2ContainerExecutionScope execution, String checksum
        ) {
            return new BimLwV2IfcWorkerRuntimePort.Command(Path.of("source.ifc"), Path.of("output"), model, target,
                () -> require(attemptHeld.get(), "attempt lost"), new LocalSourceIdentity("filekey", 1024L, checksum), execution);
        }
    }

    private static BimLwV2IfcWorkerRuntimePort.ModelIdentity source(long revision) {
        return new BimLwV2IfcWorkerRuntimePort.ModelIdentity(1, 2, 3, "synthetic-file", revision,
            6, 7, SUM, 1024L, "application/ifc");
    }

    private static void rejects(String code, Checked action) throws Exception {
        try {
            action.run();
            throw new AssertionError("missing expected failure " + code);
        } catch (BimLwV2IfcWorkerRuntimeException failure) {
            require(Objects.equals(code, failure.code()), "wrong failure: " + failure.code());
        }
    }

    private static void require(boolean condition, String description) {
        if (!condition) throw new IllegalStateException(description);
    }

    @FunctionalInterface
    private interface Checked { void run() throws Exception; }
}
