package com.zhuoyu.delivery.visualization.bimlw.preview;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class BimLwLiveProgressTrackerTest {

    @Test
    void tracksBoundJobMaterializingAndAsymptoticStageProgress() {
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-24T04:00:00Z"));
        Clock clock = new Clock() {
            @Override
            public ZoneOffset getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        };
        BimLwLiveProgressTracker tracker = new BimLwLiveProgressTracker(clock);

        try (var ignored = BimLwLiveProgressTracker.bindCurrentJob(12L, tracker)) {
            BimLwLiveProgressTracker.reportCurrentJobMaterializing(50L * 1024 * 1024, 100L * 1024 * 1024);
            var mat = tracker.getJobProgress(12L).orElseThrow();
            assertThat(mat.phase()).isEqualTo("MATERIALIZING");
            assertThat(mat.percent()).isEqualTo(10);
            assertThat(mat.message()).contains("50.0 / 100.0 MB");

            BimLwLiveProgressTracker.reportCurrentJobTimedStage("EVIDENCE", 15, 44, 120L, "正在解析模型构件与属性");
            now.set(Instant.parse("2026-12-24T04:02:00Z"));
            var mid = tracker.getJobProgress(12L).orElseThrow();
            assertThat(mid.percent()).isBetween(25, 35);
            assertThat(mid.message()).contains("已耗时 2 分");

            now.set(Instant.parse("2026-12-24T04:20:00Z"));
            var late = tracker.getJobProgress(12L).orElseThrow();
            assertThat(late.percent()).isLessThanOrEqualTo(43);
        }

        // After closing scope, thread-local reporting is a safe no-op.
        BimLwLiveProgressTracker.reportCurrentJobFixed("PROBE", 64, "noop");
        assertThat(tracker.getJobProgress(12L).orElseThrow().phase()).isEqualTo("EVIDENCE");
    }

    @Test
    void tracksAndClearsPublicationCosUploadProgress() {
        BimLwLiveProgressTracker tracker = new BimLwLiveProgressTracker();
        tracker.recordPublicationProgress("tmppub_1", "UPLOADING_COS", 83, "正在压缩并上传产物到 COS（已完成 4 / 7 项，52%）…");
        var snap = tracker.getPublicationProgress("tmppub_1").orElseThrow();
        assertThat(snap.percent()).isEqualTo(83);
        assertThat(snap.message()).contains("4 / 7");

        tracker.clearPublication("tmppub_1");
        assertThat(tracker.getPublicationProgress("tmppub_1")).isEmpty();
    }
}
