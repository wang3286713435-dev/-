package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class BimLwV2CompletedPublicationRecoverySchedulerTest {

    @Test
    void containsATickFailureAndAllowsTheIndependentLoopToRunAgain() {
        AtomicInteger reads = new AtomicInteger();
        BimLwV2CompletedPublicationRecoveryLoop loop =
            new BimLwV2CompletedPublicationRecoveryLoop(
                maxAttempts -> {
                    if (reads.incrementAndGet() == 1) {
                        throw new IllegalStateException("database unavailable");
                    }
                    return List.of();
                },
                command -> {},
                () -> "unused-owner",
                2,
                90L
            );
        BimLwV2CompletedPublicationRecoveryScheduler scheduler =
            new BimLwV2CompletedPublicationRecoveryScheduler(loop);

        scheduler.tick();
        scheduler.tick();

        assertThat(reads).hasValue(2);
    }
}
