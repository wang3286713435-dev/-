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
    void readerSelectsOnlyPersistedDetailedAttemptProgress() {
        String source = readSource(BimLwV2FilePreviewJobReader.class);

        assertThat(source)
            .contains(
                "latest.detail_phase",
                "latest.progress_basis_points",
                "latest.progress_completed_units",
                "latest.progress_total_units",
                "latest.progress_loaded_bytes",
                "latest.progress_total_bytes",
                "latest.progress_updated_at"
            )
            .doesNotContain("latest.updated_at AS latest_attempt_updated_at")
            .doesNotContain("job.updated_at AS job_updated_at");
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
