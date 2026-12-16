package com.zhuoyu.delivery.visualization.bimlw.preview;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.visualization.bimlw.preview.TemporaryModelPublicationStore.NewPublication;
import com.zhuoyu.delivery.visualization.bimlw.preview.TemporaryModelPublicationStore.PublicationRecord;
import com.zhuoyu.delivery.visualization.bimlw.preview.TemporaryModelPublicationStore.PublicationStage;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class JdbcTemporaryModelPublicationStoreTest {

    private static final Instant NOW = Instant.parse("2026-12-16T00:00:00Z");
    private static final String DIGEST = "a".repeat(64);

    private JdbcTemporaryModelPublicationStore store;

    @BeforeEach
    void setUp() {
        var ds = new DriverManagerDataSource(
            "jdbc:h2:mem:temp_pub_store_" + System.nanoTime() + ";MODE=MySQL;DB_CLOSE_DELAY=-1",
            "sa", ""
        );
        var jdbc = new NamedParameterJdbcTemplate(ds);
        jdbc.getJdbcTemplate().execute("""
            CREATE TABLE visualization_temp_model_publications (
                id BIGINT PRIMARY KEY AUTO_INCREMENT,
                publication_handle VARCHAR(72) NOT NULL,
                project_id BIGINT NOT NULL,
                file_id BIGINT NOT NULL,
                revision_id BIGINT NOT NULL,
                source_object_version_id BIGINT NOT NULL,
                model_id BIGINT NULL,
                model_name VARCHAR(512) NOT NULL,
                version_label VARCHAR(128) NOT NULL,
                bim_lw_job_id BIGINT NULL,
                artifact_set_id BIGINT NULL,
                artifact_set_digest VARCHAR(64) NULL,
                share_handle VARCHAR(72) NULL,
                expiry_days INT NOT NULL,
                generate_qr TINYINT(1) NOT NULL DEFAULT 1,
                stage VARCHAR(32) NOT NULL,
                stage_message VARCHAR(512) NOT NULL DEFAULT '',
                failure_code VARCHAR(96) NULL,
                cos_object_prefix VARCHAR(255) NULL,
                cos_manifest_json TEXT NULL,
                cos_uploaded_at TIMESTAMP NULL,
                cos_cleanup_after TIMESTAMP NULL,
                cos_cleaned_at TIMESTAMP NULL,
                expected_viewer_build_id VARCHAR(128) NULL,
                verified_viewer_build_id VARCHAR(128) NULL,
                viewer_verified_at TIMESTAMP NULL,
                viewer_url VARCHAR(512) NULL,
                expires_at TIMESTAMP NULL,
                created_by BIGINT NOT NULL,
                row_version BIGINT NOT NULL DEFAULT 0,
                created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
            )
            """);
        store = new JdbcTemporaryModelPublicationStore(jdbc, new ObjectMapper());
    }

    @Test
    void lifecycleTransitionsCasGuardCosRefAndCleanupWorkAsExpected() {
        PublicationRecord inserted = store.insert(new NewPublication(
            "tpub_1", 505L, 1001L, 2001L, 3001L, 74L, "bridge.ifc", "v1",
            11L, null, null, 7, true, PublicationStage.QUEUED, "queued",
            "viewer-0.4.0-d54dde42b949209d", 81L
        ));
        assertThat(inserted.rowVersion()).isZero();
        assertThat(inserted.stage()).isEqualTo(PublicationStage.QUEUED);

        assertThat(store.updateConversionStage(
            inserted.id(), 99L, PublicationStage.UPLOADING_COS, "converting", 74L, 11L, 91L, DIGEST
        )).isFalse();

        assertThat(store.updateConversionStage(
            inserted.id(), inserted.rowVersion(), PublicationStage.UPLOADING_COS, "ready", 74L, 11L, 91L, DIGEST
        )).isTrue();
        PublicationRecord uploading = store.findByHandle(505L, "tpub_1").orElseThrow();
        assertThat(uploading.rowVersion()).isEqualTo(1L);

        String manifest = "[{\"artifactCode\":\"FRAGMENTS_MODEL\",\"objectRef\":\"collab/v1/temp-bim/505/"
            + DIGEST + "/FRAGMENTS_MODEL\",\"contentType\":\"application/octet-stream\",\"sizeBytes\":100,\"checksum\":\""
            + "1".repeat(64) + "\"}]";
        assertThat(store.markCosUploaded(
            uploading.id(), uploading.rowVersion(),
            "collab/v1/temp-bim/505/" + DIGEST, manifest, NOW, "uploaded"
        )).isTrue();
        PublicationRecord verifying = store.findByHandle(505L, "tpub_1").orElseThrow();
        assertThat(verifying.stage()).isEqualTo(PublicationStage.VERIFYING_VIEWER);

        Instant expiresAt = NOW.plusSeconds(7 * 86400L);
        Instant cleanupAfter = expiresAt.plusSeconds(7 * 86400L);
        assertThat(store.markPublished(
            verifying.id(), verifying.rowVersion(), "bmshare_1",
            "viewer-0.4.0-d54dde42b949209d", "viewer-0.4.0-d54dde42b949209d",
            NOW, "https://viewer.zhuoyusmart.top/public/model-preview#tok",
            expiresAt, cleanupAfter, true, 7, "published"
        )).isTrue();

        assertThat(store.findActiveCosObjectRef(505L, DIGEST, "FRAGMENTS_MODEL"))
            .contains("collab/v1/temp-bim/505/" + DIGEST + "/FRAGMENTS_MODEL");

        List<PublicationRecord> pastExpiry = store.listPublishedPastExpiry(expiresAt.plusSeconds(1), 10);
        assertThat(pastExpiry).hasSize(1);
        assertThat(store.markExpired(pastExpiry.getFirst().id(), pastExpiry.getFirst().rowVersion(), "expired")).isTrue();

        assertThat(store.listExpiredReadyForCosCleanup(expiresAt.plusSeconds(60), 10)).isEmpty();
        List<PublicationRecord> cleanupDue = store.listExpiredReadyForCosCleanup(cleanupAfter.plusSeconds(1), 10);
        assertThat(cleanupDue).hasSize(1);
        assertThat(store.markCosCleaned(cleanupDue.getFirst().id(), cleanupDue.getFirst().rowVersion(), cleanupAfter.plusSeconds(2))).isTrue();
        assertThat(store.findActiveCosObjectRef(505L, DIGEST, "FRAGMENTS_MODEL")).isEmpty();

        PublicationRecord cleaned = store.findByHandle(505L, "tpub_1").orElseThrow();
        assertThat(store.restartForRenewOrRepublish(
            cleaned.id(), cleaned.rowVersion(), PublicationStage.UPLOADING_COS,
            "republish", 30, false, 11L, 91L, DIGEST, true
        )).isTrue();
        PublicationRecord restarted = store.findByHandle(505L, "tpub_1").orElseThrow();
        assertThat(restarted.stage()).isEqualTo(PublicationStage.UPLOADING_COS);
        assertThat(restarted.expiryDays()).isEqualTo(30);
        assertThat(restarted.generateQr()).isFalse();
        assertThat(restarted.cosCleanedAt()).isNull();
    }
}
