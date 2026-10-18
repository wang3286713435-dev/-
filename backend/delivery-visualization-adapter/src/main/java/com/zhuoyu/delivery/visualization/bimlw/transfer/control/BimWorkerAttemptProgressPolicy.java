package com.zhuoyu.delivery.visualization.bimlw.transfer.control;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerControlContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerErrorCode;
import java.time.Instant;
import java.util.Objects;

/** Monotonic acceptance policy for durable, worker-observed attempt progress. */
final class BimWorkerAttemptProgressPolicy {

    private BimWorkerAttemptProgressPolicy() {
    }

    enum Decision {
        ACCEPT,
        IDEMPOTENT
    }

    record Progress(
        BimWorkerControlContracts.AttemptDetailPhase detailPhase,
        Integer progressBasisPoints,
        Long completedUnits,
        Long totalUnits,
        Long loadedBytes,
        Long totalBytes,
        Instant observedAt
    ) {
        Progress {
            Objects.requireNonNull(detailPhase, "detailPhase");
            observedAt = mysqlTimestamp6(
                Objects.requireNonNull(observedAt, "observedAt")
            );
        }
    }

    static Decision decide(Progress current, Progress next) {
        Objects.requireNonNull(next, "next");
        if (Integer.valueOf(10_000).equals(next.progressBasisPoints())) {
            throw invalid(
                "worker progress completion is reserved for publication"
            );
        }
        if (current == null) return Decision.ACCEPT;
        if (current.equals(next)) return Decision.IDEMPOTENT;
        if (!next.observedAt().isAfter(current.observedAt())) {
            throw invalid("late worker progress is not accepted");
        }
        int phaseComparison = Integer.compare(
            next.detailPhase().ordinal(),
            current.detailPhase().ordinal()
        );
        if (phaseComparison < 0) {
            throw invalid("worker progress phase cannot regress");
        }
        requireMonotonic(
            "progress basis points",
            current.progressBasisPoints(),
            next.progressBasisPoints(),
            false
        );
        if (phaseComparison == 0) {
            requirePairMonotonic(
                "units",
                current.completedUnits(),
                current.totalUnits(),
                next.completedUnits(),
                next.totalUnits()
            );
            requirePairMonotonic(
                "bytes",
                current.loadedBytes(),
                current.totalBytes(),
                next.loadedBytes(),
                next.totalBytes()
            );
        }
        return Decision.ACCEPT;
    }

    private static Instant mysqlTimestamp6(Instant value) {
        long roundedMicros = (value.getNano() + 500L) / 1_000L;
        if (roundedMicros == 1_000_000L) {
            return Instant.ofEpochSecond(value.getEpochSecond() + 1L);
        }
        return Instant.ofEpochSecond(
            value.getEpochSecond(),
            roundedMicros * 1_000L
        );
    }

    private static void requirePairMonotonic(
        String label,
        Long currentCompleted,
        Long currentTotal,
        Long nextCompleted,
        Long nextTotal
    ) {
        if (currentCompleted == null) return;
        if (nextCompleted == null) {
            throw invalid("worker " + label + " progress cannot disappear");
        }
        if (!currentTotal.equals(nextTotal)) {
            throw invalid("worker " + label + " total cannot change");
        }
        requireMonotonic(
            label,
            currentCompleted,
            nextCompleted,
            true
        );
    }

    private static void requireMonotonic(
        String label,
        Number current,
        Number next,
        boolean plainRegressionMessage
    ) {
        if (current == null) return;
        if (next == null) {
            throw invalid("worker " + label + " cannot disappear");
        }
        if (next.longValue() < current.longValue()) {
            throw invalid(
                plainRegressionMessage
                    ? "worker " + label + " progress cannot regress"
                    : "worker progress cannot regress"
            );
        }
    }

    private static BimWorkerRemoteControlException invalid(String message) {
        return new BimWorkerRemoteControlException(
            BimWorkerErrorCode.PROTOCOL_MESSAGE_INVALID,
            message
        );
    }
}
