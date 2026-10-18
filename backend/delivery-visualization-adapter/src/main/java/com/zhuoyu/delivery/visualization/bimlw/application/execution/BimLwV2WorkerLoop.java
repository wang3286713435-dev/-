package com.zhuoyu.delivery.visualization.bimlw.application.execution;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptClaimPort.ClaimRequest;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptClaimPort.ClaimedAttempt;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Runs one bounded, non-overlapping tick of new BIM-LW V2 work. */
public final class BimLwV2WorkerLoop {

    private static final Logger log = LoggerFactory.getLogger(
        BimLwV2WorkerLoop.class
    );

    private final BimLwV2ExpiredAttemptRecoveryPort recovery;
    private final BimLwV2AttemptClaimPort claims;
    private final BimLwV2AttemptExecutionService executions;
    private final ClaimRequest request;
    private final Path attemptsRoot;
    private final AtomicBoolean running = new AtomicBoolean(false);

    BimLwV2WorkerLoop(
        BimLwV2AttemptClaimPort claims,
        BimLwV2AttemptExecutionService executions,
        ClaimRequest request,
        Path attemptsRoot
    ) {
        this(
            BimLwV2ExpiredAttemptRecoveryPort.disabled(),
            claims,
            executions,
            request,
            attemptsRoot
        );
    }

    public BimLwV2WorkerLoop(
        BimLwV2ExpiredAttemptRecoveryPort recovery,
        BimLwV2AttemptClaimPort claims,
        BimLwV2AttemptExecutionService executions,
        ClaimRequest request,
        Path attemptsRoot
    ) {
        this.recovery = Objects.requireNonNull(recovery, "recovery");
        this.claims = Objects.requireNonNull(claims, "claims");
        this.executions = Objects.requireNonNull(executions, "executions");
        this.request = Objects.requireNonNull(request, "request");
        this.attemptsRoot = Objects.requireNonNull(attemptsRoot, "attemptsRoot")
            .toAbsolutePath()
            .normalize();
    }

    public TickResult tick() {
        if (!running.compareAndSet(false, true)) {
            return TickResult.skippedOverlap();
        }
        try {
            recovery.recoverExpiredAttempts(request.maxJobs());
            ClaimRequest oneAtATime = singleClaimRequest();
            int claimedCount = 0;
            int succeeded = 0;
            int failed = 0;
            for (int index = 0; index < request.maxJobs(); index++) {
                List<ClaimedAttempt> claimed = List.copyOf(
                    claims.claimPending(oneAtATime)
                );
                if (claimed.size() > 1) {
                    throw new IllegalStateException(
                        "BIM-LW claim port exceeded the single-attempt lease boundary"
                    );
                }
                if (claimed.isEmpty()) {
                    break;
                }
                ClaimedAttempt attempt = claimed.getFirst();
                claimedCount++;
                try {
                    executions.execute(executionCommand(attempt));
                    succeeded++;
                } catch (RuntimeException failure) {
                    failed++;
                    log.warn(
                        "BIM-LW attempt execution ended safely; jobId={}, attemptId={}, failureType={}",
                        attempt.claim().jobId(),
                        attempt.claim().attemptId(),
                        failure.getClass().getSimpleName()
                    );
                }
            }
            return new TickResult(claimedCount, succeeded, failed, false);
        } finally {
            running.set(false);
        }
    }

    private ClaimRequest singleClaimRequest() {
        return new ClaimRequest(
            1,
            request.providerId(),
            request.workerBuildId(),
            request.converterVersion(),
            request.providerVersion(),
            request.configDigest(),
            request.leaseOwnerPrefix(),
            request.leaseSeconds()
        );
    }

    private BimLwV2AttemptExecutionService.Command executionCommand(
        ClaimedAttempt attempt
    ) {
        long jobId = attempt.claim().jobId();
        long attemptId = attempt.claim().attemptId();
        Path attemptRoot = attemptsRoot
            .resolve("attempt-" + jobId + "-" + attemptId);
        return new BimLwV2AttemptExecutionService.Command(
            attempt.claim(),
            attempt.leaseOwner(),
            attempt.leaseSeconds(),
            attemptRoot
        );
    }

    public record TickResult(
        int claimed,
        int succeeded,
        int failed,
        boolean overlapSkipped
    ) {

        public TickResult {
            if (claimed < 0 || succeeded < 0 || failed < 0) {
                throw new IllegalArgumentException("BIM-LW tick counts are invalid");
            }
            if (succeeded + failed != claimed && !overlapSkipped) {
                throw new IllegalArgumentException(
                    "BIM-LW tick counts do not balance"
                );
            }
            if (overlapSkipped && (claimed != 0 || succeeded != 0 || failed != 0)) {
                throw new IllegalArgumentException(
                    "BIM-LW skipped tick must not report work"
                );
            }
        }

        public static TickResult skippedOverlap() {
            return new TickResult(0, 0, 0, true);
        }
    }
}
