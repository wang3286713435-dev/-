package com.zhuoyu.delivery.visualization.bimlw.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;

class BimLwV2PublicationLockRetryTest {

    @Test
    void retriesTheWholeTransactionAfterTransientLockContention() {
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger backoffs = new AtomicInteger();

        String result = BimLwV2PublicationRepository.executeWithLockRetry(
            () -> {
                if (calls.incrementAndGet() < 3) {
                    throw new CannotAcquireLockException("deadlock");
                }
                return "created-once";
            },
            4,
            attempt -> backoffs.incrementAndGet()
        );

        assertThat(result).isEqualTo("created-once");
        assertThat(calls).hasValue(3);
        assertThat(backoffs).hasValue(2);
    }

    @Test
    void neverRetriesBusinessOrProgrammingFailures() {
        AtomicInteger calls = new AtomicInteger();

        assertThatThrownBy(() -> BimLwV2PublicationRepository.executeWithLockRetry(
            () -> {
                calls.incrementAndGet();
                throw new IllegalStateException("binding drift");
            },
            4,
            attempt -> { }
        )).isInstanceOf(IllegalStateException.class)
            .hasMessage("binding drift");

        assertThat(calls).hasValue(1);
    }

    @Test
    void failsClosedAfterTheBoundedLockRetryBudget() {
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger backoffs = new AtomicInteger();

        assertThatThrownBy(() -> BimLwV2PublicationRepository.executeWithLockRetry(
            () -> {
                calls.incrementAndGet();
                throw new CannotAcquireLockException("still locked");
            },
            3,
            attempt -> backoffs.incrementAndGet()
        )).isInstanceOf(CannotAcquireLockException.class)
            .hasMessage("still locked");

        assertThat(calls).hasValue(3);
        assertThat(backoffs).hasValue(2);
    }
}
