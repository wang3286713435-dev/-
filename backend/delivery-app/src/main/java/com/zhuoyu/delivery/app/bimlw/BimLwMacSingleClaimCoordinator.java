package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptExecutionService;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptOwnershipProbe;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort.AdmissionFence;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository.ExactPendingIdentity;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository.StartAttemptCommand;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository.StartedAttempt;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;

/** Runs one selected queue entry while retaining the same exclusive Mac slot through cleanup. */
public final class BimLwMacSingleClaimCoordinator {

    private final BimLwV2PublicationRepository jobs;
    private final BimLwV2AttemptOwnershipProbe isolation;
    private final Slots slots;
    private final ExecutionFactory execution;
    private final TerminalCleanup cleanup;

    public BimLwMacSingleClaimCoordinator(
        BimLwV2PublicationRepository jobs,
        BimLwV2AttemptOwnershipProbe isolation,
        Slots slots,
        ExecutionFactory execution,
        TerminalCleanup cleanup
    ) {
        this.jobs = Objects.requireNonNull(jobs, "jobs");
        this.isolation = Objects.requireNonNull(isolation, "isolation");
        this.slots = Objects.requireNonNull(slots, "slots");
        this.execution = Objects.requireNonNull(execution, "execution");
        this.cleanup = Objects.requireNonNull(cleanup, "cleanup");
    }

    public Optional<StartedAttempt> run(
        ExactPendingIdentity identity, StartAttemptCommand command, AdmissionFence admission, Path attemptsRoot
    ) {
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(admission, "admission");
        if (command.jobId() != identity.jobId() || attemptsRoot == null || !attemptsRoot.isAbsolute()
            || !attemptsRoot.equals(attemptsRoot.normalize())) {
            throw new IllegalArgumentException("BIM-LW Mac execution scope is invalid");
        }
        isolation.assertOwned();
        Optional<Slot> opened = slots.tryAcquire(identity);
        if (opened.isEmpty()) return Optional.empty();
        try (Slot slot = opened.orElseThrow()) {
            BimLwV2AttemptOwnershipProbe guard = () -> {
                isolation.assertOwned();
                slot.assertOwned();
            };
            guard.assertOwned();
            slot.markClaimUncertain(identity, command);
            Optional<StartedAttempt> claimed = jobs.startExactPendingAttempt(command, admission, identity, guard);
            guard.assertOwned();
            if (claimed.isEmpty()) {
                slot.confirmNoClaim(identity);
                return Optional.empty();
            }
            StartedAttempt started = claimed.orElseThrow();
            BimLwV2AttemptClaim claim = new BimLwV2AttemptClaim(
                started.attemptId(), identity.jobId(), started.leaseEpoch(), command.fencingToken()
            );
            slot.recordClaimed(claim);
            Path root = attemptsRoot.resolve("attempt-" + claim.jobId() + "-" + claim.attemptId());
            try {
                execution.execute(new BimLwV2AttemptExecutionService.Command(
                    claim, command.leaseOwner(), command.leaseSeconds(), root
                ), guard);
            } catch (RuntimeException failure) {
                try {
                    settle(slot, guard, claim, root);
                } catch (RuntimeException unproven) {
                    if (failure != unproven) failure.addSuppressed(unproven);
                }
                throw failure;
            }
            settle(slot, guard, claim, root);
            return claimed;
        }
    }

    private void settle(Slot slot, BimLwV2AttemptOwnershipProbe guard, BimLwV2AttemptClaim claim, Path root) {
        guard.assertOwned();
        cleanup.requireTerminalAndClean(claim, root, guard);
        guard.assertOwned();
        slot.confirmClean(claim);
    }

    @FunctionalInterface
    public interface Slots {
        Optional<Slot> tryAcquire(ExactPendingIdentity identity);
    }

    public interface Slot extends BimLwV2AttemptOwnershipProbe, AutoCloseable {
        // Persist before entering SQL. A failed/ambiguous claim must survive close and host restart.
        void markClaimUncertain(ExactPendingIdentity identity);
        default void markClaimUncertain(ExactPendingIdentity identity, StartAttemptCommand command) {
            markClaimUncertain(identity);
        }
        default void recordClaimed(BimLwV2AttemptClaim claim) { }
        void confirmNoClaim(ExactPendingIdentity identity);
        void confirmClean(BimLwV2AttemptClaim claim);

        @Override
        void close();
    }

    @FunctionalInterface
    public interface ExecutionFactory {
        /** The isolated standard service must use the guard for context, lease renewal, runtime, and publication. */
        void execute(BimLwV2AttemptExecutionService.Command command, BimLwV2AttemptOwnershipProbe guard);
    }

    @FunctionalInterface
    public interface TerminalCleanup {
        /** Requires a terminal attempt and proof that owned host processes, VM containers and scratch are closed. */
        void requireTerminalAndClean(BimLwV2AttemptClaim claim, Path attemptRoot, BimLwV2AttemptOwnershipProbe guard);
    }
}
