package com.zhuoyu.delivery.datasteward.stagedupload;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;

class ResumableUploadCleanupSchedulerTest {

    @Test
    void schedulerIsExplicitlyConfigurableAndRunsTheBoundedCleanupService() throws Exception {
        ConditionalOnProperty gate = ResumableUploadCleanupScheduler.class
            .getAnnotation(ConditionalOnProperty.class);

        assertThat(gate).isNotNull();
        assertThat(gate.prefix()).isEqualTo("delivery.file-upload.cleanup");
        assertThat(gate.name()).containsExactly("enabled");
        assertThat(gate.havingValue()).isEqualTo("true");
        assertThat(gate.matchIfMissing()).isTrue();

        Method scheduledMethod = ResumableUploadCleanupScheduler.class
            .getDeclaredMethod("runScheduledCleanup");
        Scheduled scheduled = scheduledMethod.getAnnotation(Scheduled.class);
        assertThat(scheduled).isNotNull();
        assertThat(scheduled.fixedDelayString())
            .isEqualTo("${delivery.file-upload.cleanup.fixed-delay-ms:60000}");
        assertThat(scheduled.initialDelayString())
            .isEqualTo("${delivery.file-upload.cleanup.initial-delay-ms:120000}");
    }
}
