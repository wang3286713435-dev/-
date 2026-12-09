package com.zhuoyu.delivery.integration.collaboration.modelevents;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class CollaborationModelActivityTest {
    private static final Instant NOW = Instant.parse("2026-11-26T06:00:00Z");

    @Test
    void activityUsesGenericTextAndNeverInventsProgressForNonReadyStates() {
        String key = "fixture/internal-filename.ifc";
        var date = Timestamp.from(NOW);
        var running = CollaborationModelActivity.item(81, 842, key, "RUNNING", date, 1525);
        var failed = CollaborationModelActivity.item(81, 842, key, "FINAL_FAILED", date, 10000);
        assertThat(running.progressPercent()).isEqualTo(15);
        assertThat(failed.progressPercent()).isNull();
        assertThat(failed.id()).isEqualTo(running.id()).startsWith("bimact_").doesNotContain(key);
        assertThat(failed.title()).doesNotContain("ifc");
        assertThat(failed.message()).doesNotContain("ifc");
        assertThat(CollaborationModelActivity.item(82, 842, key, "RUNNING", date, null).id()).isNotEqualTo(running.id());
        assertThat(CollaborationModelActivity.item(81, 844, key, "RUNNING", date, null).id()).isNotEqualTo(running.id());
        assertThat(CollaborationModelActivity.item(81, 842, key, "READY", date, 10000).progressPercent()).isEqualTo(100);
    }
}
