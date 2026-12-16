package com.zhuoyu.delivery.integration.collaboration.modelevents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.visualization.bimlw.preview.TemporaryModelPublicationStore;
import com.zhuoyu.delivery.visualization.bimlw.preview.TemporaryModelPublicationStore.PublicationRecord;
import com.zhuoyu.delivery.visualization.bimlw.preview.TemporaryModelPublicationStore.PublicationStage;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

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

    @Test
    void temporaryPublicationProjectionMapsStagesAndFiltersOutExpiredRecords() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var store = mock(TemporaryModelPublicationStore.class);
        var activity = new CollaborationModelActivity(jdbc, "invalid-non-hex-skips-base-query");
        activity.setPublicationStore(store);

        when(store.listByProject(505L, 20)).thenReturn(List.of(
            pub("tpub_pub", "done.ifc", PublicationStage.PUBLISHED, "已发布", NOW.plusSeconds(10), 81L),
            pub("tpub_cos", "cos.ifc", PublicationStage.UPLOADING_COS, "正在上传 COS", NOW, 81L),
            pub("tpub_exp", "old.ifc", PublicationStage.EXPIRED, "已过期", NOW.plusSeconds(30), 81L),
            pub("tpub_other", "other.ifc", PublicationStage.QUEUED, "别人发起", NOW.plusSeconds(40), 99L)
        ));

        var page = activity.list(81L, 505L, 20);

        assertThat(page.items()).hasSize(2);
        // Active UPLOADING_COS (RUNNING) sorts ahead of terminal PUBLISHED (READY)
        assertThat(page.items().get(0).id()).isEqualTo("tpub_cos");
        assertThat(page.items().get(0).status()).isEqualTo("RUNNING");
        assertThat(page.items().get(0).progressPercent()).isEqualTo(70);
        assertThat(page.items().get(1).id()).isEqualTo("tpub_pub");
        assertThat(page.items().get(1).status()).isEqualTo("READY");
        assertThat(page.items().get(1).progressPercent()).isEqualTo(100);
    }

    private static PublicationRecord pub(
        String handle,
        String name,
        PublicationStage stage,
        String msg,
        Instant updatedAt,
        long createdBy
    ) {
        return new PublicationRecord(
            1L, handle, 505L, 1001L, 2001L, 3001L, 74L,
            name, "v1", 11L, 91L, "a".repeat(64), null,
            7, true, stage, msg, null, null, null, null, null, null,
            "viewer-0.4.0", null, null, null, null, createdBy, 1L, NOW, updatedAt
        );
    }
}
