package com.zhuoyu.delivery.visualization.bimlw.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class BimLwV2FilePreviewJobReaderTest {

    @Test
    void requeuedPendingJobDoesNotRemainFailedBecauseOfItsPreviousAttempt() {
        assertThat(BimLwV2FilePreviewJobReader.effectiveStatus(
            "PENDING", "RETRYABLE_FAILED"
        )).isEqualTo("PENDING");
    }

    @Test
    void activeAttemptStatusStillDescribesRunningJobs() {
        assertThat(BimLwV2FilePreviewJobReader.effectiveStatus(
            "RUNNING", "PUBLISHING"
        )).isEqualTo("PUBLISHING");
    }

    @Test
    void readerSelectsPersistedAttemptAndJobUpdateTimesForProgressFreshness() {
        String source = readSource(BimLwV2FilePreviewJobReader.class);

        assertThat(source)
            .contains("latest.updated_at AS latest_attempt_updated_at")
            .contains("job.updated_at AS job_updated_at")
            .doesNotContain("progressBasisPoints");
    }

    private static String readSource(Class<?> type) {
        try {
            return java.nio.file.Files.readString(java.nio.file.Path.of(
                "src/main/java/",
                type.getName().replace('.', '/') + ".java"
            ));
        } catch (java.io.IOException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
