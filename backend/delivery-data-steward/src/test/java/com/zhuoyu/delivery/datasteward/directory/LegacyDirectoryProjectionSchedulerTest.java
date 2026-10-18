package com.zhuoyu.delivery.datasteward.directory;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;

class LegacyDirectoryProjectionSchedulerTest {

    @Test
    void schedulerIsExplicitlyOptInAndDefaultsToDisabled() throws Exception {
        ConditionalOnProperty gate = LegacyDirectoryProjectionScheduler.class
            .getAnnotation(ConditionalOnProperty.class);
        assertThat(gate).isNotNull();
        assertThat(gate.prefix()).isEqualTo("delivery.directory.projection");
        assertThat(gate.name()).containsExactly("enabled");
        assertThat(gate.havingValue()).isEqualTo("true");
        assertThat(gate.matchIfMissing()).isFalse();

        Method scheduledMethod = LegacyDirectoryProjectionScheduler.class
            .getDeclaredMethod("runScheduledBatch");
        assertThat(scheduledMethod.getAnnotation(Scheduled.class)).isNotNull();
    }
}
