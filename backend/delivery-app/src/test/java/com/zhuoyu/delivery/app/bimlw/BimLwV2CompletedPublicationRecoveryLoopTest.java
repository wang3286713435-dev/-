package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.visualization.bimlw.application.recovery.BimLwV2CompletedPublicationRecoveryService;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class BimLwV2CompletedPublicationRecoveryLoopTest {

    @Test
    void boundsEachTickAndRecoversOnlyTheReturnedPublicationIdentities() {
        List<BimLwV2CompletedPublicationRecoveryService.Command> commands =
            new ArrayList<>();
        AtomicInteger owners = new AtomicInteger();
        BimLwV2CompletedPublicationRecoveryLoop loop =
            new BimLwV2CompletedPublicationRecoveryLoop(
                maxAttempts -> List.of(
                    new BimLwV2CompletedPublicationRecoveryLoop.Candidate(11L, 101L),
                    new BimLwV2CompletedPublicationRecoveryLoop.Candidate(22L, 202L),
                    new BimLwV2CompletedPublicationRecoveryLoop.Candidate(33L, 303L)
                ),
                commands::add,
                () -> "recovery-owner-" + owners.incrementAndGet(),
                2,
                90L
            );

        BimLwV2CompletedPublicationRecoveryLoop.TickResult result = loop.tick();

        assertThat(commands).containsExactly(
            new BimLwV2CompletedPublicationRecoveryService.Command(
                11L,
                101L,
                "recovery-owner-1",
                90L
            ),
            new BimLwV2CompletedPublicationRecoveryService.Command(
                22L,
                202L,
                "recovery-owner-2",
                90L
            )
        );
        assertThat(result).isEqualTo(
            new BimLwV2CompletedPublicationRecoveryLoop.TickResult(2, 2, 0)
        );
    }

    @Test
    void oneLostRecoveryRaceDoesNotStarveTheRemainingBoundedCandidates() {
        List<Long> attempted = new ArrayList<>();
        BimLwV2CompletedPublicationRecoveryLoop loop =
            new BimLwV2CompletedPublicationRecoveryLoop(
                maxAttempts -> List.of(
                    new BimLwV2CompletedPublicationRecoveryLoop.Candidate(1L, 10L),
                    new BimLwV2CompletedPublicationRecoveryLoop.Candidate(2L, 20L)
                ),
                command -> {
                    attempted.add(command.attemptId());
                    if (command.attemptId() == 10L) {
                        throw new IllegalStateException("lost recovery race");
                    }
                },
                () -> "recovery-owner",
                2,
                90L
            );

        BimLwV2CompletedPublicationRecoveryLoop.TickResult result = loop.tick();

        assertThat(attempted).containsExactly(10L, 20L);
        assertThat(result).isEqualTo(
            new BimLwV2CompletedPublicationRecoveryLoop.TickResult(2, 1, 1)
        );
    }
}
