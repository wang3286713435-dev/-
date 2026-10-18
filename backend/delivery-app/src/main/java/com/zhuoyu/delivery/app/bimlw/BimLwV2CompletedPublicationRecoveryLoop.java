package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.visualization.bimlw.application.recovery.BimLwV2CompletedPublicationRecoveryService;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Bounded driver for authoritative recovery of interrupted publication.
 *
 * <p>This loop never changes attempt state itself. Every candidate is handed
 * to {@link BimLwV2CompletedPublicationRecoveryService}, which owns the
 * fenced transition and artifact-store reconciliation.</p>
 */
public final class BimLwV2CompletedPublicationRecoveryLoop {

    private static final Logger log = LoggerFactory.getLogger(
        BimLwV2CompletedPublicationRecoveryLoop.class
    );

    private final CandidateSource candidates;
    private final RecoveryAction recovery;
    private final LeaseOwnerGenerator leaseOwners;
    private final int maxAttempts;
    private final long leaseSeconds;

    BimLwV2CompletedPublicationRecoveryLoop(
        CandidateSource candidates,
        RecoveryAction recovery,
        LeaseOwnerGenerator leaseOwners,
        int maxAttempts,
        long leaseSeconds
    ) {
        this.candidates = Objects.requireNonNull(candidates, "candidates");
        this.recovery = Objects.requireNonNull(recovery, "recovery");
        this.leaseOwners = Objects.requireNonNull(
            leaseOwners,
            "leaseOwners"
        );
        if (maxAttempts < 1 || maxAttempts > 128) {
            throw new IllegalArgumentException(
                "BIM-LW recovery batch size is invalid"
            );
        }
        if (leaseSeconds < 1L || leaseSeconds > 3600L) {
            throw new IllegalArgumentException(
                "BIM-LW recovery lease duration is invalid"
            );
        }
        this.maxAttempts = maxAttempts;
        this.leaseSeconds = leaseSeconds;
    }

    public TickResult tick() {
        List<Candidate> selected = Objects.requireNonNull(
            candidates.find(maxAttempts),
            "recovery candidates"
        );
        int attempted = 0;
        int succeeded = 0;
        int failed = 0;
        for (Candidate candidate : selected) {
            if (attempted >= maxAttempts) {
                break;
            }
            Candidate safe = Objects.requireNonNull(
                candidate,
                "recovery candidate"
            );
            attempted++;
            try {
                recovery.recover(
                    new BimLwV2CompletedPublicationRecoveryService.Command(
                        safe.jobId(),
                        safe.attemptId(),
                        requireOwner(leaseOwners.nextOwner()),
                        leaseSeconds
                    )
                );
                succeeded++;
            } catch (RuntimeException failure) {
                failed++;
                log.warn(
                    "BIM-LW publication recovery failed safely for job {} attempt {} ({})",
                    safe.jobId(),
                    safe.attemptId(),
                    failure.getClass().getSimpleName()
                );
            }
        }
        return new TickResult(attempted, succeeded, failed);
    }

    private static String requireOwner(String value) {
        if (value == null || value.isBlank() || value.length() > 128) {
            throw new IllegalStateException(
                "BIM-LW recovery lease owner is invalid"
            );
        }
        return value;
    }

    @FunctionalInterface
    interface CandidateSource {
        List<Candidate> find(int maxAttempts);
    }

    @FunctionalInterface
    interface RecoveryAction {
        void recover(BimLwV2CompletedPublicationRecoveryService.Command command);
    }

    @FunctionalInterface
    interface LeaseOwnerGenerator {
        String nextOwner();
    }

    record Candidate(long jobId, long attemptId) {
        Candidate {
            if (jobId <= 0L || attemptId <= 0L) {
                throw new IllegalArgumentException(
                    "BIM-LW recovery identity is invalid"
                );
            }
        }
    }

    public record TickResult(int attempted, int succeeded, int failed) {}
}
