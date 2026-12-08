package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptOwnershipProbe;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort.AdmissionFence;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository.ExactPendingIdentity;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository.StartAttemptCommand;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository.StartedAttempt;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

class BimLwMacSingleClaimCoordinatorTest {

    private static final long JOB = 27;
    private static final ExactPendingIdentity SOURCE = new ExactPendingIdentity(
        JOB, 2, 3, 4, 5, 6, 7, 8, "private-version", "c".repeat(64), 1244, 1
    );
    private static final StartAttemptCommand COMMAND = new StartAttemptCommand(
        JOB, "IFC_OPEN_SOURCE", "worker", "converter", "provider", "b".repeat(64), "a".repeat(64), "mac", 120
    );
    private static final AdmissionFence ADMISSION = new AdmissionFence(1, 1, 1, 1, 1, 1);
    private static final Path PRIVATE_ROOT = Path.of("/private/tmp/bim-lw-isolated-claim");

    @Test
    void busySlotDoesNotReachClaimOrExecution() {
        var events = new ArrayList<String>();
        var coordinator = coordinator(events, ignored -> Optional.empty(), () -> {
            throw new AssertionError("busy slot must not reach SQL");
        });
        assertThat(coordinator.run(SOURCE, COMMAND, ADMISSION, PRIVATE_ROOT)).isEmpty();
        assertThat(events).isEmpty();
    }

    @Test
    void zeroClaimClearsIntentOnlyAfterTheTransactionReturns() {
        var events = new ArrayList<String>();
        var slot = new RecordingSlot(events);
        var coordinator = coordinator(events, ignored -> Optional.of(slot), Optional::empty);
        assertThat(coordinator.run(SOURCE, COMMAND, ADMISSION, PRIVATE_ROOT)).isEmpty();
        assertThat(events).containsExactly("intent", "claim", "no-claim", "close");
        assertThat(slot.blocked).isFalse();
    }

    @Test
    void ambiguousClaimDoesNotClearIntentWhenTheHandleCloses() {
        var events = new ArrayList<String>();
        var slot = new RecordingSlot(events);
        var uncertain = new IllegalStateException("claim result unknown");
        var coordinator = coordinator(events, ignored -> Optional.of(slot), () -> { throw uncertain; });
        assertThatThrownBy(() -> coordinator.run(SOURCE, COMMAND, ADMISSION, PRIVATE_ROOT)).isSameAs(uncertain);
        assertThat(events).containsExactly("intent", "claim", "close");
        assertThat(slot.blocked).isTrue();
    }

    @Test
    void cleanupUnknownKeepsTheNextClaimBlockedEvenWhenTheChildHandleCloses() {
        var events = new ArrayList<String>();
        var slot = new RecordingSlot(events);
        var executionFailed = new IllegalStateException("execution failed");
        var cleanupUnknown = new IllegalStateException("cleanup unknown");
        var coordinator = new BimLwMacSingleClaimCoordinator(
            repository(events, () -> Optional.of(new StartedAttempt(42, 1, 1))), () -> {}, ignored -> Optional.of(slot),
            (attempt, guard) -> { guard.assertOwned(); events.add("execute"); throw executionFailed; },
            (claim, root, guard) -> {
                guard.assertOwned();
                assertThat(claim.attemptId()).isEqualTo(42);
                assertThat(root).isEqualTo(PRIVATE_ROOT.resolve("attempt-27-42"));
                events.add("cleanup");
                throw cleanupUnknown;
            }
        );
        assertThatThrownBy(() -> coordinator.run(SOURCE, COMMAND, ADMISSION, PRIVATE_ROOT)).isSameAs(executionFailed);
        assertThat(executionFailed.getSuppressed()).containsExactly(cleanupUnknown);
        assertThat(events).containsExactly("intent", "claim", "execute", "cleanup", "close");
        assertThat(slot.blocked).isTrue();
    }

    private static BimLwMacSingleClaimCoordinator coordinator(
        List<String> events, BimLwMacSingleClaimCoordinator.Slots slots, Supplier<Optional<StartedAttempt>> claim
    ) {
        return new BimLwMacSingleClaimCoordinator(repository(events, claim), () -> {}, slots,
            (attempt, guard) -> { throw new AssertionError("unexpected execution"); },
            (attempt, root, guard) -> { throw new AssertionError("unexpected cleanup"); });
    }

    private static BimLwV2PublicationRepository repository(
        List<String> events, Supplier<Optional<StartedAttempt>> result
    ) {
        return new BimLwV2PublicationRepository(new NamedParameterJdbcTemplate(new JdbcTemplate()),
            new DataSourceTransactionManager()) {
            @Override
            public Optional<StartedAttempt> startExactPendingAttempt(
                StartAttemptCommand command, AdmissionFence admission, ExactPendingIdentity identity,
                BimLwV2AttemptOwnershipProbe slot
            ) {
                slot.assertOwned();
                assertThat(command).isSameAs(COMMAND);
                assertThat(admission).isSameAs(ADMISSION);
                assertThat(identity).isSameAs(SOURCE);
                events.add("claim");
                return result.get();
            }
        };
    }

    private static final class RecordingSlot implements BimLwMacSingleClaimCoordinator.Slot {
        private final List<String> events;
        private boolean closed;
        private boolean blocked;

        private RecordingSlot(List<String> events) { this.events = events; }
        @Override public void assertOwned() { assertThat(closed).isFalse(); }
        @Override public void markClaimUncertain(ExactPendingIdentity identity) { blocked = true; events.add("intent"); }
        @Override public void confirmNoClaim(ExactPendingIdentity identity) { blocked = false; events.add("no-claim"); }
        @Override public void confirmClean(BimLwV2AttemptClaim claim) { blocked = false; events.add("clean"); }
        @Override public void close() { closed = true; events.add("close"); }
    }
}
