package com.zhuoyu.delivery.visualization.bimlw.transfer.control;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerControlContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerErrorCode;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class BimWorkerAttemptProgressPolicyTest {

    private static final Instant FIRST = Instant.parse(
        "2026-08-29T01:00:00Z"
    );

    @Test
    void acceptsForwardProgressAndExactIdempotentReplay() {
        var previous = progress(
            BimWorkerControlContracts.AttemptDetailPhase.IFCOPENSHELL,
            2_000, 20L, 100L, 1_000L, 5_000L, FIRST
        );
        var forward = progress(
            BimWorkerControlContracts.AttemptDetailPhase.FRAGMENTS,
            4_000, 40L, 100L, 2_000L, 5_000L, FIRST.plusSeconds(1)
        );

        assertThat(BimWorkerAttemptProgressPolicy.decide(previous, forward))
            .isEqualTo(BimWorkerAttemptProgressPolicy.Decision.ACCEPT);
        assertThat(BimWorkerAttemptProgressPolicy.decide(previous, previous))
            .isEqualTo(BimWorkerAttemptProgressPolicy.Decision.IDEMPOTENT);
    }

    @Test
    void treatsSameMysqlMicrosecondProgressReplayAsIdempotent() {
        var persisted = progress(
            BimWorkerControlContracts.AttemptDetailPhase.DOWNLOADING,
            0, null, null, 0L, 1_000L,
            Instant.parse("2026-08-29T01:00:00.123457Z")
        );
        var windowsReplay = progress(
            BimWorkerControlContracts.AttemptDetailPhase.DOWNLOADING,
            0, null, null, 0L, 1_000L,
            Instant.parse("2026-08-29T01:00:00.123456700Z")
        );

        assertThat(BimWorkerAttemptProgressPolicy.decide(
            persisted,
            windowsReplay
        )).isEqualTo(BimWorkerAttemptProgressPolicy.Decision.IDEMPOTENT);
    }

    @Test
    void phaseAdvanceMayReplaceStageSpecificCountersWithoutRegressingOverallProgress() {
        var previous = progress(
            BimWorkerControlContracts.AttemptDetailPhase.DOWNLOADING,
            2_000, null, null, 10_000L, 10_000L, FIRST
        );
        var next = progress(
            BimWorkerControlContracts.AttemptDetailPhase.IFCOPENSHELL,
            2_500, 1L, 5_000L, null, null, FIRST.plusSeconds(1)
        );

        assertThat(BimWorkerAttemptProgressPolicy.decide(previous, next))
            .isEqualTo(BimWorkerAttemptProgressPolicy.Decision.ACCEPT);
    }

    @Test
    void rejectsWorkerReportedCompletionBeforePublication() {
        var completion = progress(
            BimWorkerControlContracts.AttemptDetailPhase.PUBLISHING,
            10_000, null, null, null, null, FIRST
        );

        assertRejected(completion, "completion");
    }

    @Test
    void rejectsPhaseTimePercentageUnitAndByteRegression() {
        var current = progress(
            BimWorkerControlContracts.AttemptDetailPhase.FRAGMENTS,
            5_000, 50L, 100L, 5_000L, 10_000L, FIRST.plusSeconds(5)
        );

        assertRejected(current, progress(
            BimWorkerControlContracts.AttemptDetailPhase.IFCOPENSHELL,
            6_000, 60L, 100L, 6_000L, 10_000L, FIRST.plusSeconds(6)
        ), "phase");
        assertRejected(current, progress(
            BimWorkerControlContracts.AttemptDetailPhase.FRAGMENTS,
            6_000, 60L, 100L, 6_000L, 10_000L, FIRST.plusSeconds(4)
        ), "late");
        assertRejected(current, progress(
            BimWorkerControlContracts.AttemptDetailPhase.FRAGMENTS,
            4_999, 60L, 100L, 6_000L, 10_000L, FIRST.plusSeconds(6)
        ), "regress");
        assertRejected(current, progress(
            BimWorkerControlContracts.AttemptDetailPhase.FRAGMENTS,
            6_000, 49L, 100L, 6_000L, 10_000L, FIRST.plusSeconds(6)
        ), "units");
        assertRejected(current, progress(
            BimWorkerControlContracts.AttemptDetailPhase.FRAGMENTS,
            6_000, 60L, 100L, 4_999L, 10_000L, FIRST.plusSeconds(6)
        ), "bytes");
    }

    @Test
    void rejectsChangingKnownTotalsOrRemovingRealCounters() {
        var current = progress(
            BimWorkerControlContracts.AttemptDetailPhase.FRAGMENTS,
            5_000, 50L, 100L, 5_000L, 10_000L, FIRST
        );

        assertRejected(current, progress(
            BimWorkerControlContracts.AttemptDetailPhase.FRAGMENTS,
            6_000, 60L, 101L, 6_000L, 10_000L, FIRST.plusSeconds(1)
        ), "total");
        assertRejected(current, progress(
            BimWorkerControlContracts.AttemptDetailPhase.FRAGMENTS,
            6_000, null, null, 6_000L, 10_000L, FIRST.plusSeconds(1)
        ), "units");
    }

    private static BimWorkerAttemptProgressPolicy.Progress progress(
        BimWorkerControlContracts.AttemptDetailPhase phase,
        int basisPoints,
        Long completed,
        Long total,
        Long loaded,
        Long totalBytes,
        Instant observedAt
    ) {
        return new BimWorkerAttemptProgressPolicy.Progress(
            phase, basisPoints, completed, total, loaded, totalBytes,
            observedAt
        );
    }

    private static void assertRejected(
        BimWorkerAttemptProgressPolicy.Progress next,
        String message
    ) {
        assertThatThrownBy(() ->
            BimWorkerAttemptProgressPolicy.decide(null, next)
        ).isInstanceOf(BimWorkerRemoteControlException.class)
            .hasMessageContaining(message)
            .extracting(error ->
                ((BimWorkerRemoteControlException) error).code()
            )
            .isEqualTo(BimWorkerErrorCode.PROTOCOL_MESSAGE_INVALID);
    }

    private static void assertRejected(
        BimWorkerAttemptProgressPolicy.Progress current,
        BimWorkerAttemptProgressPolicy.Progress next,
        String message
    ) {
        assertThatThrownBy(() ->
            BimWorkerAttemptProgressPolicy.decide(current, next)
        ).isInstanceOf(BimWorkerRemoteControlException.class)
            .hasMessageContaining(message)
            .extracting(error ->
                ((BimWorkerRemoteControlException) error).code()
            )
            .isEqualTo(BimWorkerErrorCode.PROTOCOL_MESSAGE_INVALID);
    }
}
